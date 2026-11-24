"""N12 stage 4: fake Git/process/metrics, synthetic JARs, no real commands."""
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

from test_n12_audit import graph, jar, archive, node, audit

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location('n12_bootjar_runner', ROOT/'infra/scripts/n12_bootjar_runner.py')
runner = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runner)
SOURCE, TOOL = 'a'*40, 'b'*40


def good_metrics():
    return dict(host_available=8*runner.GIB, cgroup_available=6*runner.GIB,
                memory_available=6*runner.GIB, disk_free=20*runner.GIB,
                scratch_bytes=0, cgroup_version='v2')


class Repo:
    def __init__(self):
        self.source = {
            'build.gradle': b"plugins { id 'java' }\n",
            'settings.gradle': b"rootProject.name='synthetic'\n",
            'gradlew': b'# synthetic; never executed\n',
            'gradle/wrapper/gradle-wrapper.jar': b'synthetic-wrapper-not-a-real-jar',
            'gradle/wrapper/gradle-wrapper.properties':
                b'distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.1-bin.zip\n',
            'src/main/java/Synthetic.java': b'class Synthetic {}\n'}
        self.tools = {n:(ROOT/n).read_bytes() for n in runner.TOOLS}

    def files(self, sha, prefix):
        if prefix == 'apps/api/':
            runner.require(sha == SOURCE, 'COMMIT_OBJECT_MISMATCH')
            return self.source.copy()
        runner.require(sha == TOOL, 'COMMIT_OBJECT_MISMATCH')
        return self.tools.copy()


class Finished:
    pid = 999999
    def poll(self): return 0
    def wait(self, **kwargs): return 0


class FakeBackend:
    def __init__(self, root, java_home, mode=None):
        self.root, self.mode, self.calls, self.stopped = Path(root), mode, [], 0

    def start(self, argv, output):
        stage = 'java' if argv[-1] == '-version' else next(k for k,v in runner.TASKS.items() if v == argv[-1])
        self.calls.append(stage)
        output.write(b'private test log; not exported\n')
        if self.mode == 'large_log':
            output.seek(16*2**20); output.write(b'x'); output.flush()
        if stage == 'java':
            output.write(b'openjdk version "21.0.13"\n')
            return Finished()
        plan = dict(stage=stage, tasks=sorted(runner.STAGES[stage]))
        if self.mode == 'forbidden_task':
            plan['tasks'].append(':developmentSeed')
        (self.root/'private'/(stage+'-plan.json')).write_text(json.dumps(plan), encoding='utf-8')
        if stage == 'graphs':
            folder = self.root/'graphs'; folder.mkdir()
            for c in audit.CONFIGS:
                (folder/(c+'.json')).write_text(json.dumps(graph(c), indent=4), encoding='utf-8')
            if self.mode == 'source_changed':
                (self.root/'source/src/main/java/Synthetic.java').write_text('changed', encoding='utf-8')
            if self.mode == 'missing_graph':
                (folder/'runtimeClasspath.json').unlink()
        if stage == 'artifacts':
            folder = self.root/'artifacts'; folder.mkdir()
            if self.mode == 'missing_map':
                return Finished()
            a = dict(component=node(), sha256=audit.sha(jar()), artifact_id='1'*64, filename='one.jar',
                     size=len(jar()), type='jar', classifier=None,
                     variant=dict(id='2'*64, attributes={'org.gradle.category':'library'}))
            rows = [a]
            if self.mode == 'empty_map': rows = []
            if self.mode == 'duplicate':
                rows.append(dict(a, artifact_id='3'*64, filename='duplicate.jar'))
            value = dict(schema=2, artifacts=rows, provenance=dict(commit=SOURCE,
                         runtime_graph_sha256=runner.file_digest(self.root/'graphs/runtimeClasspath.json'),
                         gradle_version='9.9.1'))
            if self.mode == 'mixed_commit': value['provenance']['commit'] = 'c'*40
            (folder/'runtime-artifacts.json').write_text(json.dumps(value, indent=4), encoding='utf-8')
            if self.mode == 'missing_scope': (self.root/'private/graph-scope.json').unlink()
        if stage == 'bootjar':
            folder = self.root/'source/build/libs'; folder.mkdir(parents=True)
            data = jar(notice=False) if self.mode == 'hash_mismatch' else jar()
            (folder/'app.jar').write_bytes(archive([('BOOT-INF/lib/one.jar',data)]))
            if self.mode == 'changed_map':
                (self.root/'artifacts/runtime-artifacts.json').write_text('{}',encoding='utf-8')
        return Finished()

    def stop(self, process):
        self.stopped += 1


class Fixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='n12-controller-unit-')
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.scratch, self.evidence = self.base/'scratch', self.base/'evidence'
        self.scratch.mkdir(); self.evidence.mkdir()
        self.repo = Repo()
        self.request = dict(source_commit=SOURCE,tool_commit=TOOL,run_id='12',run_attempt='1')
        self.policy = dict(schema=1,source_commit=SOURCE,tool_commit=TOOL,
            tool_sha256={k:runner.digest(v) for k,v in self.repo.tools.items()},
            build_review_sha256=runner.build_review(self.repo.source),
            controller_sha256=runner.file_digest(runner.__file__))
        self.backends = []

    def execute(self, mode=None, probe=None, **kwargs):
        def backend(root, java):
            result = FakeBackend(root,java,mode)
            self.backends.append(result)
            return result
        # Schema interface is stubbed here; the existing schema is separately
        # checked against real synthetic graphs where jsonschema is installed.
        return runner.execute(self.request,self.policy,self.repo,self.scratch,self.evidence,'synthetic-jdk',
            backend_factory=backend, probe=probe or (lambda root:good_metrics()),
            validator=kwargs.pop('validator',lambda schema,graphs:None), **kwargs)


class PipelineTests(Fixture):
    def test_success_and_eight_contracts(self):
        state, directory = self.execute()
        self.assertTrue(state['passed'])
        self.assertEqual(state['cleanup'],'completed')
        self.assertFalse(state['license_review_complete'])
        self.assertEqual(set(p.name for p in directory.iterdir()),set(runner.TOP_FIELDS)|{'.owner'})
        values={n:json.loads((directory/n).read_text(encoding='utf-8')) for n in runner.TOP_FIELDS}
        scope=values['scope.json']
        self.assertEqual((scope['source_commit'],scope['tool_commit']),(SOURCE,TOOL))
        self.assertEqual(self.backends[0].calls,['java','graphs','artifacts','bootjar'])
        self.assertEqual(values['bootjar-comparison.json']['bootjar_jar_count'],1)
        self.assertFalse(values['bootjar-comparison.json']['license_review_complete'])
        self.assertEqual(runner.file_digest(directory/'runtimeClasspath.json'),values['graph-scope.json']['runtime_graph_sha256'])
        self.assertEqual(runner.file_digest(directory/'runtime-artifacts.json'),values['bootjar-scope.json']['artifact_map_sha256'])
        self.assertEqual(list(self.scratch.iterdir()),[])
        for n in runner.TOP_FIELDS:
            text=(directory/n).read_text(encoding='utf-8')
            self.assertNotIn(str(self.base),text)
            self.assertNotIn('private test log',text)
        boot=next(s for s in state['stages'] if s['stage']=='bootjar')
        self.assertIn(':compileJava',boot['tasks'])

    def test_bad_source_sha(self):
        for bad in ('main','a'*39,'A'*40,None,'a'*40+';echo'):
            with self.subTest(bad=bad),self.assertRaisesRegex(runner.Rejected,'INVALID_SOURCE_COMMIT'):
                self.request['source_commit']=bad
                self.execute()
        self.assertFalse(self.backends)

    def test_unapproved_source(self):
        self.request['source_commit']='c'*40
        with self.assertRaisesRegex(runner.Rejected,'UNAPPROVED_SOURCE_COMMIT'): self.execute()
        self.assertFalse(self.backends)

    def test_unapproved_tool(self):
        self.request['tool_commit']='c'*40
        with self.assertRaisesRegex(runner.Rejected,'UNAPPROVED_TOOL_COMMIT'): self.execute()

    def test_controller_hash(self):
        self.policy['controller_sha256']='0'*64
        with self.assertRaisesRegex(runner.Rejected,'CONTROLLER_HASH_MISMATCH'): self.execute()

    def test_tool_content_mismatch(self):
        self.repo.tools[runner.TOOLS[0]]+=b'\nchanged'
        state,_=self.execute()
        self.assertEqual(state['error_code'],'TOOL_HASH_MISMATCH')
        self.assertFalse(self.backends)

    def test_reviewed_build_hash(self):
        self.repo.source['build.gradle']+=b'// change\n'
        state,_=self.execute()
        self.assertEqual(state['error_code'],'BUILD_REVIEW_MISMATCH')

    def test_configuration_side_effect_refused(self):
        for text in (b'exec { commandLine "psql" }',b'new ProcessBuilder("sh")',
                     b'bootJar.dependsOn developmentSeed',b'apply from: "remote"'):
            with self.subTest(text=text):
                self.repo.source['build.gradle']=text
                state,_=self.execute()
                self.assertEqual(state['error_code'],'SUSPICIOUS_BUILD_LOGIC')
        self.assertFalse(self.backends)

    def test_required_failures_no_retries(self):
        expected={'source_changed':'SOURCE_CHANGED','missing_graph':'GRAPH_FILES_MISSING',
                  'missing_map':'RUNTIME_ARTIFACT_MAP_MISSING','empty_map':'RUNTIME_ARTIFACTS_MISSING',
                  'missing_scope':'GRAPH_SCOPE_MISSING','mixed_commit':'MAP_SOURCE_MISMATCH',
                  'hash_mismatch':'COMPARISON_UNVERIFIED','duplicate':'COMPARISON_UNVERIFIED',
                  'changed_map':'EVIDENCE_CHANGED','forbidden_task':'TASK_NOT_ALLOWED',
                  'large_log':'PRIVATE_LOG_LIMIT'}
        for mode,code in expected.items():
            with self.subTest(mode=mode):
                state,_=self.execute(mode)
                self.assertFalse(state['passed'])
                self.assertEqual(state['error_code'],code)
                calls=self.backends[-1].calls
                self.assertEqual(len(calls),len(set(calls)))
                self.assertEqual(list(self.scratch.iterdir()),[])

    def test_start_resource_failures_no_process(self):
        for key,code,value in (('host_available','HOST_MEMORY_LOW',3*runner.GIB),
                               ('cgroup_available','CGROUP_MEMORY_LOW',3*runner.GIB),
                               ('disk_free','DISK_LOW',9*runner.GIB)):
            with self.subTest(key=key):
                metrics=good_metrics(); metrics[key]=value
                state,_=self.execute(probe=lambda root:metrics)
                self.assertEqual(state['error_code'],code)
                self.assertEqual(state['resources']['initial_'+key],value)
        self.assertFalse(self.backends)

    def test_schema_failure_prevents_artifact_download(self):
        def bad(schema,graphs): raise ValueError('private diagnostic not exported')
        state,directory=self.execute(validator=bad)
        self.assertFalse(state['passed'])
        self.assertEqual(self.backends[-1].calls,['java','graphs'])
        self.assertNotIn('private diagnostic',(directory/'validation-result.json').read_text(encoding='utf-8'))

    def test_real_git_commit_resolution_mismatch(self):
        repo=runner.GitInputs(self.base)
        with patch.object(repo,'git',return_value=('c'*40+'\n').encode()):
            with self.assertRaisesRegex(runner.Rejected,'COMMIT_OBJECT_MISMATCH'):
                repo.files(SOURCE,'apps/api/')

    def test_git_symlink_refused(self):
        repo=runner.GitInputs(self.base)
        with patch.object(repo,'git',side_effect=[(SOURCE+'\n').encode(),b'120000 blob '+b'c'*40+b' 3\tapps/api/link\0']):
            with self.assertRaisesRegex(runner.Rejected,'SOURCE_LINK_OR_SUBMODULE'):
                repo.files(SOURCE,'apps/api/')


class MemoryTests(unittest.TestCase):
    def read_map(self, values):
        def read(name):
            if name not in values: raise FileNotFoundError
            return str(values[name])
        return read

    def v2(self, values):
        return runner.available_memory('MemAvailable: 8388608 kB\n','0::/tenant/team/job\n',
            '1 0 0:1 /tenant /cg rw - cgroup2 cgroup rw\n',self.read_map(values))

    def test_v2_parent_effective_limit(self):
        value=self.v2({'/cg/team/job/memory.max':8*runner.GIB,'/cg/team/job/memory.current':runner.GIB,
                       '/cg/team/memory.max':4*runner.GIB,'/cg/team/memory.current':3*runner.GIB})
        self.assertEqual(value['memory_available'],runner.GIB)
        self.assertEqual(value['cgroup_available'],runner.GIB)

    def test_hybrid_uses_explicit_v1_memory_controller(self):
        value=runner.available_memory('MemAvailable: 8388608 kB\n','0::/\n3:memory:/job\n',
            '1 0 0:1 / /unified rw - cgroup2 cgroup rw\n'
            '2 0 0:2 / /mem rw - cgroup cgroup rw,memory\n',
            self.read_map({'/mem/job/memory.limit_in_bytes':2*runner.GIB,
                           '/mem/job/memory.usage_in_bytes':runner.GIB,
                           '/mem/memory.limit_in_bytes':2**63-4096,
                           '/mem/memory.usage_in_bytes':0}))
        self.assertEqual(value['cgroup_version'],'v1')
        self.assertEqual(value['memory_available'],runner.GIB)

    def test_subtree_mount_does_not_hide_visible_ancestor(self):
        value=runner.available_memory('MemAvailable: 8388608 kB\n','0::/tenant/job\n',
            '1 0 0:1 /tenant /short rw - cgroup2 cgroup rw\n'
            '2 0 0:1 / /full rw - cgroup2 cgroup rw\n',
            self.read_map({'/full/tenant/job/memory.max':8*runner.GIB,
                '/full/tenant/job/memory.current':0,'/full/tenant/memory.max':8*runner.GIB,
                '/full/tenant/memory.current':0,'/full/memory.max':2*runner.GIB,
                '/full/memory.current':runner.GIB}))
        self.assertEqual(value['memory_available'],runner.GIB)

    def test_v2_root_limit_cannot_be_ignored(self):
        values={'/cg/team/job/memory.max':'max','/cg/team/job/memory.current':0,
                '/cg/team/memory.max':'max','/cg/team/memory.current':0,
                '/cg/memory.max':2*runner.GIB}
        with self.assertRaisesRegex(runner.Rejected,'CGROUP_METRICS_UNAVAILABLE'): self.v2(values)

    def test_missing_child_metrics(self):
        with self.assertRaisesRegex(runner.Rejected,'CGROUP_METRICS_UNAVAILABLE'): self.v2({})

    def test_v1_parent_and_unlimited_sentinel(self):
        value=runner.available_memory('MemAvailable: 8388608 kB\n','3:cpu,memory:/job\n',
            '1 0 0:1 / /mem rw - cgroup cgroup rw,memory\n',
            self.read_map({'/mem/job/memory.limit_in_bytes':4*runner.GIB,
                           '/mem/job/memory.usage_in_bytes':runner.GIB,
                           '/mem/memory.limit_in_bytes':2**63-4096,'/mem/memory.usage_in_bytes':0}))
        self.assertEqual(value['memory_available'],3*runner.GIB)
        self.assertEqual(value['cgroup_version'],'v1')

    def test_original_scratch_cap_is_not_relaxed(self):
        self.assertEqual(runner.SCRATCH_LIMIT,3*runner.GIB)
        metrics=good_metrics(); metrics['scratch_bytes']=runner.SCRATCH_LIMIT+1
        with self.assertRaisesRegex(runner.Rejected,'SCRATCH_LIMIT'): runner.resource_check(metrics)

    def test_host_less_than_cgroup(self):
        value=runner.available_memory('MemAvailable: 1048576 kB\n','0::/\n',
            '1 0 0:1 / /cg rw - cgroup2 cgroup rw\n',
            self.read_map({'/cg/memory.max':8*runner.GIB,'/cg/memory.current':0}))
        self.assertEqual(value['memory_available'],runner.GIB)

    def test_unresolved_or_traversing_membership(self):
        for membership,mount in [('0::/job\n',''),('0::/../escape\n','1 0 0:1 / /cg rw - cgroup2 cgroup rw\n')]:
            with self.assertRaises(runner.Rejected):
                runner.available_memory('MemAvailable: 8388608 kB\n',membership,mount,self.read_map({}))


class Pending:
    pid=999998
    def __init__(self): self.done=False
    def poll(self): return 1 if self.done else None
    def wait(self,**kwargs): return 1


class MonitorTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory(prefix='n12-monitor-unit-'); self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name); (self.root/'private').mkdir()
        self.commands=runner.Commands(self.root,'synthetic-jdk',SOURCE)
        self.state=dict(stage='preparation',resources={},stages=[])
        self.process=Pending()
        self.backend=Mock()
        self.backend.start.return_value=self.process
        self.backend.stop.side_effect=lambda process:setattr(process,'done',True)
        self.now=0
    def clock(self): return self.now
    def sleep(self,seconds): self.now+=seconds

    def test_resource_drop_stops_only_owned_process(self):
        low=good_metrics(); low['host_available']=runner.GIB
        samples=iter([good_metrics(),low])
        m=runner.Monitor(self.commands,self.backend,lambda root:next(samples),self.state,self.clock,self.sleep)
        with self.assertRaisesRegex(runner.Rejected,'HOST_MEMORY_LOW'): m.run('java',self.commands.argv('java'))
        self.backend.stop.assert_called_once_with(self.process)
        self.assertEqual(self.backend.start.call_count,1)
        with self.assertRaisesRegex(runner.Rejected,'AUTOMATIC_RETRY_REFUSED'): m.run('java',self.commands.argv('java'))

    def test_timeout(self):
        m=runner.Monitor(self.commands,self.backend,lambda root:good_metrics(),self.state,self.clock,self.sleep)
        with patch.dict(runner.TIMEOUTS,{'java':1}):
            with self.assertRaisesRegex(runner.Rejected,'TIMEOUT'): m.run('java',self.commands.argv('java'))
        self.backend.stop.assert_called_once_with(self.process)

    def test_arbitrary_command_never_started(self):
        m=runner.Monitor(self.commands,self.backend,lambda root:good_metrics(),self.state,self.clock,self.sleep)
        for stage,args in [('java',['sh','-c','anything']),('build',['bash','./gradlew','build']),
                           ('bootjar',self.commands.argv('bootjar')+['test'])]:
            with self.assertRaisesRegex(runner.Rejected,'COMMAND_NOT_ALLOWED'): m.run(stage,args)
        self.backend.start.assert_not_called()

    def test_forbidden_task_graph(self):
        for task in (':build',':test',':bootRun',':developmentSeed',':docker',':db'):
            with self.assertRaisesRegex(runner.Rejected,'TASK_NOT_ALLOWED'):
                runner.validate_plan('bootjar',dict(stage='bootjar',tasks=[':bootJar',task]))

    def test_process_backend_refuses_foreign_object(self):
        backend=runner.ProcessBackend(self.root,'synthetic-jdk')
        with patch.object(runner.os,'killpg',create=True) as kill:
            with self.assertRaisesRegex(runner.Rejected,'PROCESS_NOT_OWNED'): backend.stop(Finished())
        kill.assert_not_called()


    def test_descendants_excludes_unrelated_services(self):
        backend=runner.ProcessBackend(self.root,'synthetic-jdk')
        table={10:dict(parent=1,start=1),11:dict(parent=10,start=2),
               12:dict(parent=11,start=3),90:dict(parent=1,start=4)}
        with patch.object(runner.os,'getpid',return_value=10),patch.object(backend,'process_table',return_value=table):
            self.assertEqual(set(backend.descendants()),{11,12})

    def test_pidfd_reuse_never_signals_unrelated_process(self):
        backend=runner.ProcessBackend(self.root,'synthetic-jdk')
        before={11:dict(parent=10,start=2),12:dict(parent=10,start=3)}
        after={11:dict(parent=10,start=2),12:dict(parent=99,start=9)}
        with patch.object(runner.os,'pidfd_open',side_effect=[101,102],create=True), \
             patch.object(runner.signal,'pidfd_send_signal',create=True) as send, \
             patch.object(runner.os,'close') as close, \
             patch.object(backend,'descendants',return_value=after):
            backend.signal_owned(before,runner.signal.SIGTERM)
        send.assert_called_once_with(101,runner.signal.SIGTERM)
        self.assertEqual(close.call_count,2)



class OutputAndCleanupTests(Fixture):
    def test_cleanup_preserves_sibling_and_refuses_owner_change(self):
        sibling=self.scratch/'existing'; sibling.mkdir(); (sibling/'keep').write_bytes(b'preserve')
        owned=runner.OwnedDirectory(self.scratch,'n12-unit-')
        owned.cleanup()
        self.assertEqual((sibling/'keep').read_bytes(),b'preserve')
        owned=runner.OwnedDirectory(self.scratch,'n12-unit-')
        (owned.path/'.owner').write_text('foreign',encoding='ascii')
        with self.assertRaisesRegex(runner.Rejected,'CLEANUP_OWNER_REFUSED'): owned.cleanup()
        self.assertTrue(owned.path.exists())

    def test_json_fields_and_sensitive_values_refused(self):
        for value in ({'raw_log':'private'}, {'resources':{'unexpected':1}}, {'stage':'/home/example/private'},
                      {'stage':'https://example.invalid/webhook'}, {'stage':'C:\\private'},
                      {'resources':{'password':'not-a-real-password'}}, {'license_review_complete':True}):
            with self.subTest(value=value),self.assertRaises(runner.Rejected):
                runner.safe_json('validation-result.json',value)
        with self.assertRaises(runner.Rejected): runner.safe_json('app.jar',{})
        self.assertEqual(json.loads(runner.safe_json('validation-result.json',{'stage':'complete'})),{'stage':'complete'})

    def test_graph_scope_and_bootjar_hash_failures(self):
        data=jar(); jp=self.base/'app.jar'; jp.write_bytes(archive([('BOOT-INF/lib/a.jar',data)]))
        gs=self.base/'graph-scope.json'; mp=self.base/'map.json'; mp.write_text('{}',encoding='utf-8')
        bs=dict(bootjar_sha256=runner.file_digest(jp))
        with self.assertRaisesRegex(runner.Rejected,'GRAPH_SCOPE_MISSING'):
            runner.compare(audit,jp,graph(),{},gs,mp,bs,'0'*64)
        gs.write_text(json.dumps(dict(runtime_graph_sha256='1'*64)),encoding='utf-8')
        with self.assertRaisesRegex(runner.Rejected,'GRAPH_HASH_MISMATCH'):
            runner.compare(audit,jp,graph(),{},gs,mp,bs,'0'*64)
        gs.write_text(json.dumps(dict(runtime_graph_sha256='0'*64)),encoding='utf-8')
        bs['bootjar_sha256']='2'*64
        with self.assertRaisesRegex(runner.Rejected,'BOOTJAR_HASH_MISMATCH'):
            runner.compare(audit,jp,graph(),{},gs,mp,bs,'0'*64)

    def test_cli_disabled_without_any_repository_or_process_access(self):
        args=[]
        for name in ('repository','approval-file','approval-sha256','source-commit','tool-commit',
                     'scratch-parent','evidence-parent','java-home','run-id','run-attempt'):
            args+=['--'+name,'synthetic']
        output=io.StringIO()
        with patch.object(runner.GitInputs,'files') as git,patch.object(runner.subprocess,'Popen') as popen,contextlib.redirect_stdout(output):
            self.assertEqual(runner.main(args),1)
        git.assert_not_called(); popen.assert_not_called()
        self.assertEqual(json.loads(output.getvalue())['error_code'],'EXECUTION_DISABLED')


    def test_failed_process_cleanup_preserves_owned_scratch(self):
        class CleanupFailure(FakeBackend):
            def stop(self, process):
                raise OSError('private detail not for reports')
        state,directory=runner.execute(self.request,self.policy,self.repo,self.scratch,self.evidence,'synthetic-jdk',
            backend_factory=CleanupFailure,probe=lambda root:good_metrics(),validator=lambda schema,graphs:None)
        self.assertEqual(state['error_code'],'PROCESS_CLEANUP_UNVERIFIED')
        self.assertEqual(state['cleanup'],'refused')
        self.assertFalse(state['passed'])
        self.assertEqual(len(list(self.scratch.iterdir())),1)
        self.assertNotIn('private detail',(directory/'validation-result.json').read_text(encoding='utf-8'))



class ArgumentSafetyTests(unittest.TestCase):
    def test_unknown_arguments_do_not_echo_values(self):
        out=io.StringIO()
        with contextlib.redirect_stdout(out),contextlib.redirect_stderr(out):
            self.assertEqual(runner.main(['--unexpected','private-value-do-not-echo']),1)
        self.assertNotIn('private-value',out.getvalue())
        self.assertEqual(json.loads(out.getvalue())['error_code'],'INVALID_ARGUMENTS')

    def test_duplicate_wrapper_url_refused(self):
        files=Repo().source
        files['gradle/wrapper/gradle-wrapper.properties'] += b'distributionUrl=unapproved\\n'
        with self.assertRaisesRegex(runner.Rejected,'WRAPPER_VERSION_MISMATCH'):
            runner.build_review(files)


class WatchdogTests(unittest.TestCase):
    def test_low_resource_disables_alarm_before_failure(self):
        monitor=Mock()
        sample=good_metrics(); sample['host_available']=runner.GIB
        monitor.sample.return_value=sample
        watchdog=runner.PythonWatchdog(monitor)
        with patch.object(runner.signal,'ITIMER_REAL',0,create=True), patch.object(runner.signal,'setitimer',create=True) as timer:
            with self.assertRaisesRegex(runner.Rejected,'HOST_MEMORY_LOW'): watchdog.tick(None,None)
        timer.assert_called_once()
        self.assertFalse(watchdog.busy)

    def test_unknown_existing_timer_is_not_overwritten(self):
        watchdog=runner.PythonWatchdog(Mock())
        with patch.object(runner.signal,'ITIMER_REAL',0,create=True), \
             patch.object(runner.signal,'getitimer',return_value=(1.0,1.0),create=True), \
             patch.object(runner.signal,'setitimer',create=True) as timer:
            with self.assertRaisesRegex(runner.Rejected,'CONTROLLER_TIMER_IN_USE'): watchdog.start()
        timer.assert_not_called()


class ResourceContractTests(unittest.TestCase):
    def assert_resource_contract(self, text):
        rows = {}
        keys = {'시작 가용 RAM / 디스크', 'scratch 파일 합계 상한'}
        for line in text.splitlines():
            cells = [cell.strip() for cell in line.split('|')]
            if len(cells) == 4 and not cells[0] and not cells[-1] and cells[1] in keys:
                self.assertNotIn(cells[1], rows)
                rows[cells[1]] = cells[2]
        self.assertEqual(runner.START_MEMORY, 4*runner.GIB)
        self.assertEqual(runner.START_DISK, 10*runner.GIB)
        self.assertEqual(runner.SCRATCH_LIMIT, 3*runner.GIB)
        start = rows['시작 가용 RAM / 디스크'].split(' / ')
        self.assertEqual(start, [str(runner.START_MEMORY//runner.GIB)+'GiB',
                                 str(runner.START_DISK//runner.GIB)+'GiB'])
        self.assertEqual(rows['scratch 파일 합계 상한'],
                         str(runner.SCRATCH_LIMIT//runner.GIB)+'GiB')

    def test_document_matches_distinct_start_and_scratch_limits(self):
        text = (ROOT/'docs/licenses/n12-bootjar-controller.md').read_text(encoding='utf-8')
        self.assert_resource_contract(text)

    def test_incorrect_document_scratch_limit_is_rejected(self):
        text = (ROOT/'docs/licenses/n12-bootjar-controller.md').read_text(encoding='utf-8')
        key = '| scratch 파일 합계 상한 | 3GiB |'
        self.assertEqual(text.count(key), 1)
        for wrong in ('5GiB', '10GiB'):
            with self.subTest(wrong=wrong), self.assertRaises(AssertionError):
                self.assert_resource_contract(text.replace(key, key.replace('3GiB', wrong)))

    def test_start_disk_cannot_be_replaced_with_scratch_limit(self):
        text = (ROOT/'docs/licenses/n12-bootjar-controller.md').read_text(encoding='utf-8')
        key = '| 시작 가용 RAM / 디스크 | 4GiB / 10GiB |'
        self.assertEqual(text.count(key), 1)
        with self.assertRaises(AssertionError):
            self.assert_resource_contract(text.replace(key, key.replace('10GiB', '3GiB')))


if __name__=='__main__':
    unittest.main()
