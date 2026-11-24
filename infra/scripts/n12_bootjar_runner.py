"""N12 controller. CLI execution is opt-in; tests inject all process backends."""
import argparse
import ctypes
import hashlib
import importlib.util
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import uuid

GIB = 2**30
TOOLS = ('infra/scripts/n12-resolution.init.gradle', 'infra/scripts/n12_audit.py',
         'infra/scripts/n12-graph.schema.json')
STAGES = {'graphs': {':n12ExportGraphs'}, 'artifacts': {':n12RuntimeArtifacts'},
          'bootjar': {':compileJava', ':processResources', ':classes', ':resolveMainClassName', ':bootJar'}}
TASKS = {'graphs': 'n12ExportGraphs', 'artifacts': 'n12RuntimeArtifacts', 'bootjar': 'bootJar'}
TIMEOUTS = {'java': 30, 'graphs': 360, 'artifacts': 600, 'bootjar': 900}
# Design candidates, not measured guarantees; there are no lowering CLI options.
START_MEMORY, START_DISK = 4*GIB, 10*GIB
RUN_MEMORY, RUN_DISK, SCRATCH_LIMIT, JOB_SECONDS = 2*GIB, 4*GIB, 3*GIB, 1800
SHA, DIGEST = re.compile(r'[0-9a-f]{40}'), re.compile(r'[0-9a-f]{64}')
TASK_GUARD = r"""
import groovy.json.JsonOutput
gradle.taskGraph.whenReady { graph ->
    def p = gradle.rootProject
    def allowed = [
        graphs: [':n12ExportGraphs'],
        artifacts: [':n12RuntimeArtifacts'],
        bootjar: [':compileJava', ':processResources', ':classes', ':resolveMainClassName', ':bootJar']
    ]
    String stage = p.findProperty('n12ControlledStage')
    if (!allowed.containsKey(stage)) throw new GradleException('N12 unknown task stage')
    def tasks = graph.allTasks.collect { it.path }
    if (!tasks || tasks.any { !(it in allowed[stage]) })
        throw new GradleException('N12 forbidden task graph')
    String target = p.findProperty('n12TaskPlan')
    if (!target || !new File(target).isAbsolute()) throw new GradleException('N12 missing task plan')
    File output = new File(target)
    if (output.exists()) throw new GradleException('N12 task plan already exists')
    output.setText(JsonOutput.toJson([stage: stage, tasks: tasks]) + '\n', 'UTF-8')
}
"""
TOP_FIELDS = {
 'scope.json': {'schema','source_commit','tool_commit','tool_sha256','controller_sha256','source_tree_sha256',
                'build_review_sha256','java_version','gradle_version','python_version','schema_validator_version','run_id','run_attempt','limits','license_review_complete'},
 'runtimeClasspath.json': {'schema','configuration','root','components','edges'},
 'graph-scope.json': {'commit','source_commit','tool_commit','runtime_graph_sha256'},
 'runtime-artifacts.json': {'schema','artifacts','provenance'},
 'bootjar-metadata.json': {'source_commit','tool_commit','filename','size','sha256'},
 'bootjar-scope.json': {'commit','source_commit','tool_commit','runtime_graph_sha256','artifact_map_sha256','bootjar_sha256'},
 'bootjar-comparison.json': {'source_commit','tool_commit','verification_status','provenance_status',
    'runtime_artifact_count','runtime_artifact_component_count','runtime_graph_module_count','bootjar_jar_count',
    'libraries','duplicates','runtime_only_artifact_indexes','bootjar_only_jars','unknown_jars',
    'components_without_artifacts','license_review_complete'},
 'validation-result.json': {'schema','source_commit','tool_commit','passed','stage','error_code','stages',
                            'resources','cleanup','license_review_complete'},
}


NESTED_FIELDS = {
 'resources': {prefix+key for prefix in ('initial_','minimum_') for key in
    ('host_available','cgroup_available','memory_available','disk_free','scratch_bytes','cgroup_version')}
    | {'maximum_scratch_bytes','samples','cgroup_version'},
 'stages': {'stage','exit_code','error_code','seconds','tasks'},
 'limits': {'start_memory','start_disk','run_memory','run_disk','scratch_bytes','heap_mib','metaspace_mib',
            'wrapper_heap_mib','workers','job_seconds'},
 'tool_sha256': set(TOOLS),
 'components': {'id','kind','group','name','version'},
 'component': {'id','kind','group','name','version'},
 'edges': {'from','requested','direct','constraint','selected','failure'},
 'artifacts': {'component','sha256','artifact_id','filename','size','type','classifier','variant'},
 'provenance': {'commit','runtime_graph_sha256','gradle_version'},
 'variant': {'id','attributes'},
 'attributes': {'org.gradle.usage','org.gradle.category','org.gradle.libraryelements',
                'org.gradle.dependency.bundling','org.gradle.jvm.version','artifactType'},
 'libraries': {'entry','sha256','size','coordinate','coordinate_status','hash_status',
               'comparison_status','runtime_artifact_indexes'},
 'duplicates': {'runtime_coordinates','runtime_filenames','runtime_hashes',
                'bootjar_coordinates','bootjar_filenames','bootjar_hashes'},
 'components_without_artifacts': {'id','status','category'},
}
for _name in NESTED_FIELDS['duplicates']:
    NESTED_FIELDS[_name] = {'value','indexes'}


class Rejected(ValueError):
    def __init__(self, code):
        self.code = code
        super().__init__(code)


def require(value, code):
    if not value:
        raise Rejected(code)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def file_digest(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode('utf-8')


def check_sha(value, code):
    require(type(value) is str and SHA.fullmatch(value) is not None, code)


def approved(request, policy, controller_hash):
    for key in ('source_commit', 'tool_commit'):
        check_sha(request.get(key), 'INVALID_' + key.upper())
    require(type(policy) is dict and set(policy) == {'schema','source_commit','tool_commit','tool_sha256',
            'build_review_sha256','controller_sha256'}, 'INVALID_APPROVAL')
    require(type(policy['schema']) is int and policy['schema'] == 1, 'INVALID_APPROVAL')
    for key in ('source_commit', 'tool_commit'):
        check_sha(policy[key], 'INVALID_APPROVAL')
        require(request[key] == policy[key], 'UNAPPROVED_' + key.upper())
    require(type(policy['tool_sha256']) is dict and set(policy['tool_sha256']) == set(TOOLS), 'INVALID_TOOL_HASHES')
    values = [*policy['tool_sha256'].values(), policy['controller_sha256'], policy['build_review_sha256']]
    require(all(type(v) is str and DIGEST.fullmatch(v) for v in values), 'INVALID_APPROVAL_HASH')
    require(controller_hash == policy['controller_sha256'], 'CONTROLLER_HASH_MISMATCH')
    require(all(type(request.get(k)) is str and re.fullmatch(r'[0-9]{1,20}', request[k])
                for k in ('run_id','run_attempt')), 'INVALID_RUN_ID')


def tree_hash(files):
    return digest(canonical({k:digest(v) for k,v in sorted(files.items())}))


def build_review(files):
    controls = {k:v for k,v in files.items() if k.endswith(('.gradle','.gradle.kts')) or
                k in ('gradlew','gradlew.bat') or k.startswith('gradle/')}
    require({'build.gradle','settings.gradle','gradlew','gradle/wrapper/gradle-wrapper.properties',
             'gradle/wrapper/gradle-wrapper.jar'} <= set(controls), 'MISSING_BUILD_INPUTS')
    require(not any(k.startswith(('buildSrc/','build-logic/')) for k in files), 'UNREVIEWED_BUILD_LOGIC')
    for name,data in controls.items():
        if name.endswith(('.gradle','.gradle.kts')):
            require(not re.search(r'\b(?:exec|javaexec)\s*[\({]|\.\s*execute\s*\(|ProcessBuilder|'
                                  r'DriverManager|groovy\.sql|\b(?:afterEvaluate|beforeEvaluate)\b|'
                                  r'apply\s+from|includeBuild|\bbootJar\b|taskGraph',data.decode('utf-8-sig')),
                    'SUSPICIOUS_BUILD_LOGIC')
    urls = re.findall(r'^distributionUrl=(.*)$',
                      controls['gradle/wrapper/gradle-wrapper.properties'].decode('utf-8'), re.M)
    require(urls == ['distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.1-bin.zip'.split('=',1)[1]],
            'WRAPPER_VERSION_MISMATCH')
    return tree_hash(controls)


def copy_inputs(files, destination):
    destination = Path(destination)
    require(not destination.exists(), 'INPUT_DESTINATION_EXISTS')
    destination.mkdir()
    for name,data in files.items():
        parts = PurePosixPath(name).parts
        require(name and not name.startswith('/') and '\\' not in name and ':' not in name and
                '..' not in parts and '.' not in name.split('/'), 'UNSAFE_INPUT_PATH')
        require(parts[0] not in ('build','.gradle','.git') and not any(
            p == '.env' or p.startswith('.env.') for p in parts), 'FORBIDDEN_INPUT_FILE')
        target = destination.joinpath(*parts)
        target.parent.mkdir(parents=True,exist_ok=True)
        with target.open('xb') as stream:
            stream.write(data)


def fence(directory, expected):
    directory, observed = Path(directory), {}
    for path in directory.rglob('*'):
        require(not path.is_symlink(), 'SOURCE_SYMLINK')
        if path.is_file():
            name = path.relative_to(directory).as_posix()
            if name.split('/')[0] not in ('build','.gradle'):
                observed[name] = file_digest(path)
    require(observed == {k:digest(v) for k,v in expected.items()}, 'SOURCE_CHANGED')


class GitInputs:
    """Immutable blobs only: no checkout, fetch, worktree copy, or index refresh."""
    def __init__(self, repository, tool_repository=None):
        self.repository = Path(repository).resolve()
        self.tool_repository = Path(tool_repository or repository).resolve()

    def git(self, *args):
        env = {k:os.environ[k] for k in ('PATH','SYSTEMROOT') if k in os.environ}
        env.update(GIT_OPTIONAL_LOCKS='0',GIT_NO_REPLACE_OBJECTS='1',
                   GIT_CONFIG_NOSYSTEM='1',GIT_CONFIG_GLOBAL=os.devnull)
        try:
            result = subprocess.run(['git','-C',str(self.repository),*args],env=env,
                stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=30,check=False)
        except (OSError,subprocess.SubprocessError):
            raise Rejected('GIT_INPUT_UNAVAILABLE') from None
        require(result.returncode == 0, 'GIT_INPUT_UNAVAILABLE')
        return result.stdout

    def files(self, commit, prefix):
        if prefix == 'infra/scripts/' and self.tool_repository != self.repository:
            return GitInputs(self.tool_repository).files(commit,prefix)
        check_sha(commit, 'INVALID_COMMIT')
        require(self.git('rev-parse','--verify',commit+'^{commit}').decode().strip() == commit,
                'COMMIT_OBJECT_MISMATCH')
        result, total, deadline = {}, 0, time.monotonic()+120
        for record in filter(None,self.git('ls-tree','-r','-l','-z',commit,'--',prefix).split(b'\0')):
            require(time.monotonic() <= deadline, 'INPUT_TIMEOUT')
            header,raw_name = record.split(b'\t',1)
            mode,kind,oid,size = header.decode().split()
            require(kind == 'blob' and mode in ('100644','100755'), 'SOURCE_LINK_OR_SUBMODULE')
            require(size.isdecimal() and int(size) <= 64*2**20, 'SOURCE_SIZE_LIMIT')
            total += int(size)
            require(total <= 128*2**20 and len(result) < 20000, 'SOURCE_SIZE_LIMIT')
            name = raw_name.decode('utf-8')
            if prefix == 'apps/api/':
                require(name.startswith(prefix), 'SOURCE_PREFIX_MISMATCH')
                name = name[len(prefix):]
            data = self.git('cat-file','blob',oid)
            require(len(data) == int(size), 'BLOB_SIZE_MISMATCH')
            result[name] = data
        require(bool(result), 'MISSING_SOURCE_TREE')
        return result


class OwnedDirectory:
    def __init__(self, parent, prefix):
        self.parent = Path(parent).resolve(strict=True)
        self.path = Path(tempfile.mkdtemp(prefix=prefix,dir=self.parent))
        self.path.chmod(0o700)
        self.owner = uuid.uuid4().hex
        (self.path/'.owner').write_text(self.owner,encoding='ascii')
        st = self.path.stat()
        self.identity = (st.st_dev,st.st_ino)

    def check(self):
        require(not self.path.is_symlink() and self.path.resolve().parent == self.parent, 'CLEANUP_PATH_REFUSED')
        st = self.path.stat()
        require((st.st_dev,st.st_ino) == self.identity, 'CLEANUP_IDENTITY_REFUSED')
        marker = self.path/'.owner'
        require(not marker.is_symlink() and marker.read_text(encoding='ascii') == self.owner, 'CLEANUP_OWNER_REFUSED')

    def cleanup(self):
        self.check()
        shutil.rmtree(self.path)  # No shared paths and no following child symlinks.


def available_memory(meminfo, membership, mountinfo, read):
    match = re.search(r'^MemAvailable:\s+([0-9]+)\s+kB$',meminfo,re.M)
    require(match is not None, 'HOST_MEMORY_UNAVAILABLE')
    host, groups = int(match[1])*1024, []
    for line in membership.splitlines():
        fields = line.split(':',2)
        require(len(fields) == 3, 'CGROUP_MEMBERSHIP_INVALID')
        if fields[0] == '0' and fields[1] == '':
            groups.append(('v2',fields[2]))
        elif 'memory' in fields[1].split(','):
            groups.append(('v1',fields[2]))
    if any(version == 'v1' for version, _ in groups):
        groups = [(version, path) for version, path in groups if version == 'v1']
    candidates = []
    unescape = lambda s:re.sub(r'\\([0-7]{3})',lambda m:chr(int(m[1],8)),s)
    for line in mountinfo.splitlines():
        left,sep,right = line.partition(' - ')
        if not sep:
            continue
        cols,fs = left.split(),right.split()
        if len(cols)<5 or len(fs)<3:
            continue
        for version,group in groups:
            if not (fs[0]=='cgroup2' if version=='v2' else fs[0]=='cgroup' and 'memory' in fs[2].split(',')):
                continue
            group,mount_root,mountpoint = map(PurePosixPath,(group,unescape(cols[3]),unescape(cols[4])))
            require(all(p.is_absolute() and '..' not in p.parts for p in (group,mount_root,mountpoint)),
                    'CGROUP_PATH_INVALID')
            if group.is_relative_to(mount_root):
                candidates.append((len(mount_root.parts),version,group,mount_root,mountpoint))
    require(bool(candidates), 'CGROUP_METRICS_UNAVAILABLE')
    _,version,group,mount_root,mountpoint = min(candidates,key=lambda row:row[0])
    current,remaining = mountpoint/group.relative_to(mount_root),[]
    def optional(path):
        try:
            return read(str(path)).strip()
        except FileNotFoundError:
            return None
        except OSError:
            raise Rejected('CGROUP_METRICS_UNAVAILABLE') from None
    while True:
        ln,un = ('memory.max','memory.current') if version=='v2' else ('memory.limit_in_bytes','memory.usage_in_bytes')
        limit,usage = optional(current/ln),optional(current/un)
        if limit is None or usage is None:
            require(current==mountpoint and version=='v2' and limit is None and usage is None,
                    'CGROUP_METRICS_UNAVAILABLE')
        else:
            require(usage.isdecimal(), 'CGROUP_METRICS_INVALID')
            if limit!='max':
                require(limit.isdecimal(), 'CGROUP_METRICS_INVALID')
                if int(limit)<2**60:
                    remaining.append(max(0,int(limit)-int(usage)))
        if current==mountpoint:
            break
        current=current.parent
    return dict(host_available=host,cgroup_available=min(remaining) if remaining else None,
                memory_available=min([host,*remaining]),cgroup_version=version)


class ResourceProbe:
    def __init__(self, scratch_parent, evidence_parent):
        self.parents = (Path(scratch_parent),Path(evidence_parent))

    def __call__(self, scratch):
        read = lambda p:Path(p).read_text(encoding='ascii')
        result = available_memory(read('/proc/meminfo'),read('/proc/self/cgroup'),read('/proc/self/mountinfo'),read)
        result['disk_free'] = min(shutil.disk_usage(p).free for p in self.parents)
        size = 0
        for p in (Path(scratch).rglob('*') if scratch is not None else ()):
            try:
                if p.is_file() and not p.is_symlink():
                    size += p.stat().st_size
            except FileNotFoundError:
                pass
        result['scratch_bytes'] = size
        return result


def resource_check(snapshot, start=False):
    floor = START_MEMORY if start else RUN_MEMORY
    require(snapshot['host_available']>=floor, 'HOST_MEMORY_LOW')
    require(snapshot['cgroup_available'] is None or snapshot['cgroup_available']>=floor, 'CGROUP_MEMORY_LOW')
    require(snapshot['memory_available']>=floor, 'MEMORY_LOW')
    require(snapshot['disk_free']>=(START_DISK if start else RUN_DISK), 'DISK_LOW')
    require(snapshot['scratch_bytes']<=SCRATCH_LIMIT, 'SCRATCH_LIMIT')


def validate_plan(stage, value):
    require(stage in STAGES and type(value) is dict and set(value)=={'stage','tasks'}, 'TASK_PLAN_INVALID')
    tasks = value['tasks']
    require(value['stage']==stage and type(tasks) is list and bool(tasks) and
            all(type(t) is str for t in tasks), 'TASK_PLAN_INVALID')
    require(len(tasks)==len(set(tasks)) and set(tasks)<=STAGES[stage] and ':'+TASKS[stage] in tasks, 'TASK_NOT_ALLOWED')


class Commands:
    def __init__(self, root, java_home, source_sha):
        self.root,self.java_home,self.source_sha = Path(root),Path(java_home),source_sha

    def argv(self, stage):
        require(stage=='java' or stage in TASKS, 'COMMAND_NOT_ALLOWED')
        if stage=='java':
            return [str(self.java_home/'bin/java'),'-version']
        root = self.root
        args = ['bash','./gradlew','--no-daemon','--max-workers=1','--no-parallel','--no-build-cache',
                '--no-configuration-cache','--console=plain','--project-cache-dir',str(root/'project-cache'),
                '-Dorg.gradle.jvmargs=-Xmx768m -XX:MaxMetaspaceSize=384m -Dfile.encoding=UTF-8',
                '-I',str(root/'task-guard.init.gradle'),'-Pn12ControlledStage='+stage,
                '-Pn12TaskPlan='+str(root/'private'/(stage+'-plan.json'))]
        if stage in ('graphs','artifacts'):
            args += ['-I',str(root/'tools/infra/scripts/n12-resolution.init.gradle'),'-Pn12OutputDir='+str(root/stage)]
        if stage=='artifacts':
            args += ['-Pn12SourceCommit='+self.source_sha,'-Pn12RuntimeGraph='+str(root/'graphs/runtimeClasspath.json'),
                     '-Pn12GraphScope='+str(root/'private/graph-scope.json')]
        return args+[TASKS[stage]]

    def validate(self, stage, argv):
        require(argv==self.argv(stage), 'COMMAND_NOT_ALLOWED')


class ProcessBackend:
    def __init__(self, root, java_home):
        self.root,self.owned = Path(root),set()
        self.env = {'PATH':str(Path(java_home)/'bin')+':/usr/bin:/bin','JAVA_HOME':str(java_home),
                    'HOME':str(self.root/'home'),'GRADLE_USER_HOME':str(self.root/'cache'),
                    'TMPDIR':str(self.root/'tmp'),'JAVA_OPTS':'-Xmx128m','LANG':'C.UTF-8','LC_ALL':'C.UTF-8'}

    @staticmethod
    def process_table():
        rows = {}
        for path in Path('/proc').iterdir():
            if not path.name.isdecimal():
                continue
            try:
                data = (path/'stat').read_text(encoding='utf-8')
                fields = data[data.rindex(')')+2:].split()
                rows[int(path.name)] = dict(parent=int(fields[1]),start=int(fields[19]))
            except (FileNotFoundError,ProcessLookupError):
                continue
        return rows

    def descendants(self):
        table,parents,result = self.process_table(),{os.getpid()},{}
        while True:
            added = {pid:row for pid,row in table.items() if row['parent'] in parents and pid not in parents}
            if not added:
                return result
            result.update(added)
            parents.update(added)

    def enable_ownership(self):
        require(sys.platform.startswith('linux') and hasattr(os,'pidfd_open') and
                hasattr(signal,'pidfd_send_signal'), 'OWNERSHIP_ISOLATION_UNAVAILABLE')
        require(ctypes.CDLL(None,use_errno=True).prctl(36,1,0,0,0)==0, 'OWNERSHIP_ISOLATION_UNAVAILABLE')
        require(not self.descendants(), 'CONTROLLER_NOT_EXCLUSIVE')

    def start(self, argv, output):
        self.enable_ownership()
        process = subprocess.Popen(argv,cwd=self.root/'source',env=self.env,stdin=subprocess.DEVNULL,
                                   stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        self.owned.add(process)
        return process

    def signal_owned(self, rows, signum):
        for pid,row in rows.items():
            fd = None
            try:
                fd = os.pidfd_open(pid,0)
                current = self.descendants().get(pid)
                if current is not None and current['start']==row['start']:
                    signal.pidfd_send_signal(fd,signum)
            except ProcessLookupError:
                pass
            finally:
                if fd is not None:
                    os.close(fd)

    def stop(self, process):
        require(process in self.owned, 'PROCESS_NOT_OWNED')
        # Reap even detached children adopted by this dedicated Python subreaper.
        for signum,seconds in ((signal.SIGTERM,10),(signal.SIGKILL,5)):
            deadline = time.monotonic()+seconds
            while True:
                rows = self.descendants()
                if not rows:
                    process.wait(timeout=1)
                    return
                self.signal_owned(rows,signum)
                process.poll()
                for pid in rows:
                    if pid!=process.pid:
                        try:
                            os.waitpid(pid,os.WNOHANG)
                        except (ChildProcessError,ProcessLookupError):
                            pass
                if time.monotonic()>=deadline:
                    break
                time.sleep(0.1)
        require(not self.descendants(), 'OWNED_PROCESSES_REMAIN')


class Monitor:
    def __init__(self, commands, backend, probe, state, clock=time.monotonic, sleep=time.sleep):
        self.commands,self.backend,self.probe,self.state = commands,backend,probe,state
        self.clock,self.sleep = clock,sleep
        self.started,self.executed = clock(),set()
        self.phase_deadline = self.started + JOB_SECONDS
        self.verify_inputs = lambda:None

    def phase(self, name, seconds):
        self.state['stage'] = name
        self.phase_deadline = self.clock() + seconds

    def sample(self):
        self.verify_inputs()
        value = self.probe(self.commands.root)
        require(set(value)=={'host_available','cgroup_available','memory_available','disk_free',
                             'scratch_bytes','cgroup_version'}, 'RESOURCE_FIELDS_INVALID')
        r = self.state['resources']
        for key in ('host_available','memory_available','disk_free'):
            r['minimum_'+key] = min(r.get('minimum_'+key,value[key]),value[key])
        if value['cgroup_available'] is not None:
            r['minimum_cgroup_available'] = min(r.get('minimum_cgroup_available',value['cgroup_available']),
                                                 value['cgroup_available'])
        r['maximum_scratch_bytes'] = max(r.get('maximum_scratch_bytes',0),value['scratch_bytes'])
        r['samples'],r['cgroup_version'] = r.get('samples',0)+1,value['cgroup_version']
        return value

    def run(self, stage, argv):
        self.commands.validate(stage,argv)
        require(stage not in self.executed, 'AUTOMATIC_RETRY_REFUSED')
        self.executed.add(stage)
        self.phase(stage, TIMEOUTS[stage])
        resource_check(self.sample())
        started,output = self.clock(),self.commands.root/'private'/(stage+'.log')
        process,code,error = None,None,None
        try:
            with output.open('xb') as stream:
                process = self.backend.start(argv,stream)
                while process.poll() is None:
                    resource_check(self.sample())
                    require(self.clock()-started<=TIMEOUTS[stage] and self.clock()-self.started<=JOB_SECONDS,'TIMEOUT')
                    require(output.stat().st_size<=16*2**20,'PRIVATE_LOG_LIMIT')
                    self.sleep(1)
                code = process.wait()
                require(output.stat().st_size<=16*2**20,'PRIVATE_LOG_LIMIT')
                require(code==0,'COMMAND_FAILED')
                resource_check(self.sample())
        except Rejected as exc:
            error = exc.code
            raise
        finally:
            try:
                if process is not None:
                    try:
                        self.backend.stop(process)
                    except Rejected:
                        raise
                    except Exception:
                        raise Rejected('PROCESS_CLEANUP_UNVERIFIED') from None
            finally:
                self.state['stages'].append(dict(stage=stage,exit_code=code,error_code=error,
                                                 seconds=round(self.clock()-started,3)))
        if stage=='java':
            match = re.search(r'version "(21(?:[.0-9+_\-]*)?)"',output.read_text(encoding='utf-8',errors='replace'))
            require(match is not None,'JAVA_VERSION_MISMATCH')
            return match[1]
        plan = json.loads((self.commands.root/'private'/(stage+'-plan.json')).read_text(encoding='utf-8'))
        validate_plan(stage,plan)
        self.state['stages'][-1]['tasks'] = plan['tasks']
        return plan


class PythonWatchdog:
    # Production only: covers Python schema/hash/ZIP phases between subprocesses.
    def __init__(self, monitor):
        self.monitor, self.busy, self.active = monitor, False, False

    def start(self):
        require(hasattr(signal, 'setitimer'), 'WATCHDOG_UNAVAILABLE')
        require(signal.getitimer(signal.ITIMER_REAL) == (0.0, 0.0), 'CONTROLLER_TIMER_IN_USE')
        self.previous = signal.getsignal(signal.SIGALRM)
        signal.signal(signal.SIGALRM, self.tick)
        signal.setitimer(signal.ITIMER_REAL, 1.0, 1.0)
        self.active = True

    def tick(self, signum, frame):
        if self.busy:
            return
        self.busy = True
        try:
            resource_check(self.monitor.sample())
            require(self.monitor.clock()-self.monitor.started <= JOB_SECONDS and
                    self.monitor.clock() <= self.monitor.phase_deadline, 'TIMEOUT')
        except BaseException:
            # Disable repetition before unwinding and stopping owned children.
            signal.setitimer(signal.ITIMER_REAL, 0.0)
            raise
        finally:
            self.busy = False

    def close(self):
        if self.active:
            signal.setitimer(signal.ITIMER_REAL, 0.0)
            signal.signal(signal.SIGALRM, self.previous)
            self.active = False


def safe_json(name, value):
    require(name in TOP_FIELDS and type(value) is dict and set(value)<=TOP_FIELDS[name],'OUTPUT_FIELDS_REFUSED')
    def visit(v, parent=None):
        if isinstance(v,dict):
            if parent in NESTED_FIELDS:
                require(set(v) <= NESTED_FIELDS[parent], "OUTPUT_FIELDS_REFUSED")
            for key,item in v.items():
                require(type(key) is str and not re.search(r'(?i)password|token|secret|environment|raw_log',key),
                        'OUTPUT_FIELD_REFUSED')
                visit(key)
                visit(item,key)
        elif isinstance(v,(list,tuple)):
            for item in v:
                visit(item,parent)
        elif isinstance(v,str):
            require(not (v.startswith('/') or '\\' in v or '://' in v or
                re.search(r'[A-Za-z]:[/\\]|(?:^|/)\.\.(?:/|$)|gh[pousr]_[A-Za-z0-9]{20,}|'
                          r'github_pat_|BEGIN .*PRIVATE KEY',v)), 'OUTPUT_TEXT_REFUSED')
            require('\ufffd' not in v and not any(ord(c)<32 for c in v),'OUTPUT_TEXT_REFUSED')
        else:
            require(v is None or type(v) in (bool,int,float),'OUTPUT_TYPE_REFUSED')
    if 'license_review_complete' in value:
        require(value['license_review_complete'] is False,'LICENSE_COMPLETION_REFUSED')
    visit(value)
    return json.dumps(value,ensure_ascii=False,indent=2,allow_nan=False)+'\n'


def schema_validate(schema, graphs):
    from jsonschema import Draft202012Validator
    Draft202012Validator.check_schema(schema)
    for graph in graphs:
        Draft202012Validator(schema).validate(graph)


def comparison_projection(value, request):
    keys = ('verification_status','provenance_status','runtime_artifact_count','runtime_artifact_component_count',
            'runtime_graph_module_count','bootjar_jar_count','duplicates','bootjar_only_jars','unknown_jars','license_review_complete')
    result = {k:value[k] for k in keys}
    result.update(source_commit=request['source_commit'],tool_commit=request['tool_commit'])
    keys = ('entry','sha256','size','coordinate','coordinate_status','hash_status','comparison_status','runtime_artifact_indexes')
    result['libraries'] = [{k:row[k] for k in keys} for row in value['libraries']]
    result['runtime_only_artifact_indexes'] = [row['index'] for row in value['runtime_only_artifacts']]
    result['components_without_artifacts'] = [dict(id=r['component']['id'],status=r['status'],category=r['category'])
                                              for r in value['components_without_artifacts']]
    return result


def validate_map(audit, mapping, graph, scope):
    try:
        audit.validate_artifact_map(mapping)
        require(mapping['schema']==2,'LEGACY_MAP_REFUSED')
        require(mapping['provenance']['commit']==scope['commit'] and
                mapping['provenance']['runtime_graph_sha256']==scope['runtime_graph_sha256'],'MAP_SOURCE_MISMATCH')
        require(bool(mapping['artifacts']),'RUNTIME_ARTIFACTS_MISSING')
        nodes = audit.validate_graph(graph)
        require(all(nodes.get(a['component']['id'])==a['component'] for a in mapping['artifacts']),'MAP_COMPONENT_MISMATCH')
    except audit.AuditInputError:
        raise Rejected('ARTIFACT_MAP_INVALID') from None


def compare(audit, jar, graph, mapping, graph_scope_path, map_path, boot_scope, graph_digest):
    require(Path(graph_scope_path).is_file(),'GRAPH_SCOPE_MISSING')
    scope = json.loads(Path(graph_scope_path).read_text(encoding='utf-8'))
    require(scope.get('runtime_graph_sha256')==graph_digest,'GRAPH_HASH_MISMATCH')
    require(boot_scope.get('bootjar_sha256')==file_digest(jar),'BOOTJAR_HASH_MISMATCH')
    try:
        return audit.inspect_bootjar(jar,graph,[],mapping,graph_scope=scope,boot_scope=boot_scope,
                                    graph_digest=graph_digest,map_digest=file_digest(map_path))
    except audit.AuditInputError:
        raise Rejected('EVIDENCE_COMPARISON_INVALID') from None


def execute(request, policy, repository, scratch_parent, evidence_parent, java_home, *,
            probe=None, backend_factory=ProcessBackend, validator=schema_validate, controller_hash=None):
    approved(request,policy,controller_hash or file_digest(__file__))
    for parent in (Path(scratch_parent),Path(evidence_parent)):
        require(parent.is_dir() and not parent.is_symlink(),'WORK_PARENT_INVALID')
        if isinstance(repository,GitInputs):
            resolved = parent.resolve()
            require(not any(resolved.is_relative_to(p) for p in
                    (repository.repository,repository.tool_repository)) and not any(
                    (p/'.git').exists() for p in (resolved,*resolved.parents)),
                    'WORK_PARENT_IN_REPOSITORY')
    evidence = OwnedDirectory(evidence_parent,'n12-bootjar-evidence-')
    state = dict(schema=1,source_commit=request['source_commit'],tool_commit=request['tool_commit'],passed=False,
                 stage='preflight',error_code=None,stages=[],resources={},cleanup='not_created',license_review_complete=False)
    scratch, watchdog = None, None
    def write(name,value,raw=None):
        evidence.check()
        text = safe_json(name,value)
        if raw is None:
            (evidence.path/name).write_bytes(text.encode('utf-8'))
        else:
            require(json.loads(raw)==value,'OUTPUT_BYTES_MISMATCH')
            (evidence.path/name).write_bytes(raw)
    try:
        probe = probe or ResourceProbe(scratch_parent,evidence_parent)
        initial = probe(None)
        state['resources'] = {'initial_'+k:v for k,v in initial.items()}
        resource_check(initial,start=True)
        source = repository.files(request['source_commit'],'apps/api/')
        tools = {k:v for k,v in repository.files(request['tool_commit'],'infra/scripts/').items() if k in TOOLS}
        require(set(tools)==set(TOOLS) and {k:digest(v) for k,v in tools.items()}==policy['tool_sha256'],'TOOL_HASH_MISMATCH')
        review = build_review(source)
        require(review==policy['build_review_sha256'],'BUILD_REVIEW_MISMATCH')
        scratch = OwnedDirectory(scratch_parent,'n12-bootjar-')
        root = scratch.path
        copy_inputs(source,root/'source')
        copy_inputs(tools,root/'tools')
        for name in ('home','cache','project-cache','tmp','private'):
            (root/name).mkdir()
        (root/'task-guard.init.gradle').write_bytes(TASK_GUARD.encode('utf-8'))
        commands = Commands(root,java_home,request['source_commit'])
        monitor = Monitor(commands,backend_factory(root,java_home),probe,state)
        def unchanged():
            fence(root/'source',source)
            fence(root/'tools',tools)
            require(file_digest(root/'task-guard.init.gradle')==digest(TASK_GUARD.encode()),'GUARD_CHANGED')
            require(file_digest(__file__)==policy['controller_sha256'],'CONTROLLER_CHANGED')
        monitor.verify_inputs = unchanged
        if backend_factory is ProcessBackend:
            watchdog = PythonWatchdog(monitor)
            watchdog.start()
        def run(stage):
            unchanged()
            try:
                return monitor.run(stage,commands.argv(stage))
            finally:
                unchanged()
        java = run('java')
        scope = dict(schema=1,source_commit=request['source_commit'],tool_commit=request['tool_commit'],
            tool_sha256=policy['tool_sha256'],controller_sha256=policy['controller_sha256'],
            source_tree_sha256=tree_hash(source),build_review_sha256=review,java_version=java,gradle_version='9.9.1',
            run_id=request['run_id'],run_attempt=request['run_attempt'],python_version=sys.version.split()[0],
            schema_validator_version=None,limits=dict(start_memory=START_MEMORY,
            start_disk=START_DISK,run_memory=RUN_MEMORY,run_disk=RUN_DISK,scratch_bytes=SCRATCH_LIMIT,
            heap_mib=768,metaspace_mib=384,wrapper_heap_mib=128,workers=1,job_seconds=JOB_SECONDS),
            license_review_complete=False)
        write('scope.json',scope)
        run('graphs')
        monitor.phase('graph_validation',120)
        spec = importlib.util.spec_from_file_location('n12_owned_audit',root/'tools/infra/scripts/n12_audit.py')
        audit = importlib.util.module_from_spec(spec)
        previous = sys.dont_write_bytecode
        try:
            sys.dont_write_bytecode = True
            spec.loader.exec_module(audit)
        finally:
            sys.dont_write_bytecode = previous
        require(all((root/'graphs'/(c+'.json')).is_file() for c in audit.CONFIGS),'GRAPH_FILES_MISSING')
        try:
            graphs = audit.load_graphs([root/'graphs'/(c+'.json') for c in audit.CONFIGS])
        except Rejected:
            raise
        except Exception:
            raise Rejected('GRAPH_INVALID') from None
        try:
            validator(json.loads((root/'tools/infra/scripts/n12-graph.schema.json').read_text(encoding='utf-8')),graphs)
        except Rejected:
            raise
        except Exception:
            raise Rejected('GRAPH_SCHEMA_INVALID') from None
        if validator is schema_validate:
            from importlib.metadata import version
            scope['schema_validator_version'] = version('jsonschema')
        else:
            scope['schema_validator_version'] = 'synthetic-injected'
        write('scope.json',scope)
        summary = audit.summarize(graphs)
        require(not any(v['unresolved'] for v in summary['configurations'].values()),'GRAPH_UNRESOLVED')
        graph = graphs[audit.CONFIGS.index('runtimeClasspath')]
        gd = file_digest(root/'graphs/runtimeClasspath.json')
        graph_scope = dict(commit=request['source_commit'],source_commit=request['source_commit'],
                           tool_commit=request['tool_commit'],runtime_graph_sha256=gd)
        gs = root/'private/graph-scope.json'
        gs.write_bytes(canonical(graph_scope))
        write('runtimeClasspath.json',graph,(root/'graphs/runtimeClasspath.json').read_bytes())
        write('graph-scope.json',graph_scope)
        run('artifacts')
        monitor.phase('artifact_validation',60)
        require(gs.is_file(),'GRAPH_SCOPE_MISSING')
        require(json.loads(gs.read_text(encoding='utf-8'))==graph_scope,'GRAPH_SCOPE_CHANGED')
        mp = root/'artifacts/runtime-artifacts.json'
        require(mp.is_file(),'RUNTIME_ARTIFACT_MAP_MISSING')
        try:
            mapping = json.loads(mp.read_text(encoding='utf-8'))
        except Rejected:
            raise
        except Exception:
            raise Rejected('ARTIFACT_MAP_INVALID') from None
        validate_map(audit,mapping,graph,graph_scope)
        md = file_digest(mp)
        write('runtime-artifacts.json',mapping,mp.read_bytes())
        run('bootjar')
        require(file_digest(root/'graphs/runtimeClasspath.json')==gd and file_digest(mp)==md and
                json.loads(gs.read_text(encoding='utf-8'))==graph_scope,'EVIDENCE_CHANGED')
        monitor.phase('bootjar_metadata',120)
        jars = list((root/'source/build/libs').glob('*.jar'))
        require(len(jars)==1 and not jars[0].is_symlink(),'BOOTJAR_SELECTION_INVALID')
        jar = jars[0]
        metadata = dict(source_commit=request['source_commit'],tool_commit=request['tool_commit'],
                        filename=jar.name,size=jar.stat().st_size,sha256=file_digest(jar))
        write('bootjar-metadata.json',metadata)
        boot_scope = dict(commit=request['source_commit'],source_commit=request['source_commit'],tool_commit=request['tool_commit'],
                          runtime_graph_sha256=gd,artifact_map_sha256=md,bootjar_sha256=metadata['sha256'])
        write('bootjar-scope.json',boot_scope)
        monitor.phase('comparison',120)
        value = compare(audit,jar,graph,mapping,gs,mp,boot_scope,gd)
        write('bootjar-comparison.json',comparison_projection(value,request))
        require(value['verification_status']=='verified','COMPARISON_UNVERIFIED')
        state.update(passed=True,stage='complete')
    except Rejected as error:
        state['error_code'] = error.code
    except KeyboardInterrupt:
        state['error_code'] = 'INTERRUPTED'
    except Exception:
        state['error_code'] = 'INPUT_OR_EXECUTION_ERROR'
    finally:
        if watchdog is not None:
            watchdog.close()
        if scratch is not None and state['error_code'] not in ('OWNED_PROCESSES_REMAIN','PROCESS_NOT_OWNED','PROCESS_CLEANUP_UNVERIFIED'):
            try:
                scratch.cleanup()
                state['cleanup'] = 'completed'
            except Exception:
                state.update(passed=False,cleanup='refused',error_code='CLEANUP_REFUSED')
        elif scratch is not None:
            state['cleanup'] = 'refused'
        write('validation-result.json',state)
    require(set(p.name for p in evidence.path.iterdir())<=set(TOP_FIELDS)|{'.owner'},'OUTPUT_INVENTORY_REFUSED')
    return state,evidence.path


def main(argv=None):
    class SafeParser(argparse.ArgumentParser):
        def error(self, message):
            raise Rejected('INVALID_ARGUMENTS')
    parser = SafeParser(description=__doc__)
    for name in ('repository','approval-file','approval-sha256','source-commit','tool-commit',
                 'scratch-parent','evidence-parent','java-home','run-id','run-attempt'):
        parser.add_argument('--'+name,required=True)
    parser.add_argument('--tool-repository')
    parser.add_argument('--execute',action='store_true')
    try:
        args = parser.parse_args(argv)
    except Rejected as error:
        print(json.dumps(dict(passed=False,error_code=error.code,license_review_complete=False)))
        return 1
    try:
        require(args.execute,'EXECUTION_DISABLED')
        require(sys.platform.startswith('linux'),'LINUX_EXECUTION_REQUIRED')
        require(DIGEST.fullmatch(args.approval_sha256) is not None,'INVALID_APPROVAL_HASH')
        path = Path(args.approval_file)
        repos = [Path(args.repository).resolve(),Path(args.tool_repository or args.repository).resolve()]
        require(not path.is_symlink() and not any(path.resolve().is_relative_to(p) for p in repos),'APPROVAL_PATH_REFUSED')
        raw = path.read_bytes()
        require(digest(raw)==args.approval_sha256,'APPROVAL_HASH_MISMATCH')
        request = dict(source_commit=args.source_commit,tool_commit=args.tool_commit,run_id=args.run_id,run_attempt=args.run_attempt)
        def interrupted(signum,frame):
            raise Rejected('INTERRUPTED')
        signal.signal(signal.SIGTERM,interrupted)
        state,_ = execute(request,json.loads(raw),GitInputs(args.repository,args.tool_repository),
                          args.scratch_parent,args.evidence_parent,args.java_home)
        print(safe_json('validation-result.json',state),end='')
        return 0 if state['passed'] else 1
    except Rejected as error:
        print(json.dumps(dict(passed=False,error_code=error.code,license_review_complete=False)))
        return 1
    except Exception:
        print(json.dumps(dict(passed=False,error_code='INPUT_OR_EXECUTION_ERROR',license_review_complete=False)))
        return 1


if __name__=='__main__':
    raise SystemExit(main())
