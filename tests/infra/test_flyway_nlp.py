"""Docker-free V10-V20 fixtures/constraint/restore regression checks.

These tests validate orchestration and SQL contracts, not PostgreSQL execution.
Real SQLSTATEs, casts, foreign keys and identity behavior need an isolated DB run.
"""
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("ci_nlp_unit", ROOT / "tests/infra/flyway_backup_restore.py")
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)
nlp = ci.nlp
MANIFEST = [{"version": str(v)} for v in range(1,21)]


class NlpFlywayTests(unittest.TestCase):
    def sequences(self):
        return {name:dict(last_value=last,is_called=True,increment_by=1)
                for name,(_,last) in nlp.IDENTITIES.items()}

    def state(self):
        counts={name:2 if name=='task_action_logs' else 1 for name in ci.TABLES}
        counts.update(seed_records=3,**nlp.fixture_counts(MANIFEST))
        return dict(counts=counts,flyway=copy.deepcopy(MANIFEST),
                    seed_records=[dict(table_name=t,row_id=1) for t in ('courses','tasks','users')],
                    nlp_payload=nlp.expected_payload(MANIFEST))

    def test_v1_to_v9_remain_unchanged_and_never_execute_new_sql(self):
        for last in range(1,10):
            manifest=MANIFEST[:last]
            self.assertEqual(nlp.table_names(manifest),[])
            self.assertEqual(nlp.capture_sequences(manifest,[],{},None,Mock()),{})
            self.assertEqual(nlp.verify_next_ids(manifest,{},[],{},None,Mock()),{})
            execute=Mock()
            self.assertFalse(nlp.execute_file('flyway-nlp-fixture.sql',manifest,[],{},execute))
            execute.assert_not_called()
        self.assertEqual(ci.expected_tables(MANIFEST[:9]),ci.TABLES+['seed_records'])

    def test_partial_versions_only_include_migrated_tables(self):
        expected={10:4,11:5,12:5,13:6,14:9,15:10,16:10,17:10,18:10,19:10,20:11}
        for last,count in expected.items():
            manifest=MANIFEST[:last]
            self.assertEqual(len(nlp.table_names(manifest)),count)
            rows=nlp.expected_payload(manifest)
            if last==11:self.assertNotIn('handled_by',rows['question_logs'][1])
            if last>=12:self.assertEqual(rows['question_logs'][1]['handled_by'],1)

    def test_all_new_tables_and_original_fixture_are_required(self):
        state=self.state();ci.validate_fixture(state)
        self.assertEqual(len(state['counts']),27)
        self.assertEqual(state['counts']['question_logs'],4)
        for name in nlp.table_names(MANIFEST)+ci.TABLES:
            wrong=copy.deepcopy(state);wrong['counts'].pop(name)
            with self.subTest(table=name),self.assertRaises(RuntimeError):ci.validate_fixture(wrong)

    def test_payload_rejects_every_table_missing_extra_or_changed(self):
        for table in nlp.table_names(MANIFEST):
            for mode in ('missing','changed','extra-row'):
                value=nlp.expected_payload(MANIFEST)
                if mode=='missing':value.pop(table)
                elif mode=='changed':value[table][0][next(iter(value[table][0]))]=999999
                else:value[table].append(copy.deepcopy(value[table][0]))
                with self.subTest(table=table,mode=mode),self.assertRaises(RuntimeError):
                    nlp.validate_payload(MANIFEST,value)

    # V19의 전체 행 비교를 유지하고 이전 스키마에는 새 컬럼을 요구하지 않는다.
    def test_v19_document_metadata_matches_nullable_columns_and_rejects_tampering(self):
        legacy = MANIFEST[:18]
        self.assertNotIn('page_count', nlp.expected_payload(legacy)['documents'][0])
        self.assertNotIn('file_size_bytes', nlp.expected_payload(legacy)['documents'][0])
        payload = nlp.expected_payload(MANIFEST)
        self.assertIsNone(payload['documents'][0]['page_count'])
        self.assertIsNone(payload['documents'][0]['file_size_bytes'])
        nlp.validate_payload(MANIFEST, payload)
        for field in ('page_count', 'file_size_bytes'):
            for mode in ('missing', 'changed'):
                wrong = copy.deepcopy(payload)
                if mode == 'missing':
                    wrong['documents'][0].pop(field)
                else:
                    wrong['documents'][0][field] = 1
                with self.subTest(field=field, mode=mode), self.assertRaises(RuntimeError):
                    nlp.validate_payload(MANIFEST, wrong)
        captured = []
        nlp.execute_file('flyway-nlp-constraints.sql', MANIFEST, [], {},
                         lambda compose, env, stream: captured.append(stream.read().decode()))
        self.assertIn('\\set nlp_v19 true\n', captured[0])
        self.assertIn("'23514','documents_file_size_bytes_check'", captured[0])
        self.assertIn("'23514','documents_page_count_check'", captured[0])
        self.assertIn('file_size_bytes=0,page_count=1', captured[0])
        self.assertIn('file_size_bytes IS NULL AND page_count IS NULL', captured[0])
        nlp.execute_file('flyway-nlp-constraints.sql', legacy, [], {},
                         lambda compose, env, stream: captured.append(stream.read().decode()))
        self.assertIn('\\set nlp_v19 false\n', captured[1])

    # 내용 판 원본도 백업·복원 비교에 포함하고 V19 이하에는 새 테이블을 요구하지 않는다.
    def test_v20_version_snapshot_is_included_and_tampering_is_rejected(self):
        self.assertNotIn('document_versions', nlp.table_names(MANIFEST[:19]))
        self.assertIn('document_versions', nlp.table_names(MANIFEST))
        self.assertEqual(nlp.KEYS['document_versions'], 'document_id,content_revision')
        payload = nlp.expected_payload(MANIFEST)
        nlp.validate_payload(MANIFEST, payload)
        for key, value in [('document_id', 2), ('content_revision', 4),
                           ('external_url', 'https://example.invalid/changed'), ('created_by', 2)]:
            wrong = copy.deepcopy(payload)
            wrong['document_versions'][0][key] = value
            with self.subTest(field=key), self.assertRaises(RuntimeError):
                nlp.validate_payload(MANIFEST, wrong)
        ddl = (ROOT / 'apps/api/src/main/resources/db/migration/V20__add_document_versions.sql').read_text(encoding="utf-8")
        self.assertIn('PRIMARY KEY (document_id, content_revision)', ddl)
        self.assertIn('FROM documents\nWHERE deleted_at IS NULL', ddl)
        self.assertIn('file_size_bytes, page_count, created_by, updated_at', ddl)
        captured = []
        nlp.execute_file('flyway-nlp-constraints.sql', MANIFEST, [], {},
                         lambda compose, env, stream: captured.append(stream.read().decode()))
        self.assertIn('\\set nlp_v20 true\n', captured[0])
        for constraint in ['chk_document_version_revision', 'chk_document_version_source',
                           'chk_document_version_size', 'chk_document_version_pages',
                           'document_versions_document_id_fkey', 'document_versions_created_by_fkey',
                           'document_versions_pkey']:
            self.assertIn(constraint, captured[0])

    def test_relationship_handling_revision_and_json_tampering_are_rejected(self):
        changes=[('qa_entries','source_document_id',2),('document_businesses','business_id',2),
                 ('question_logs','response_snapshot',{'corrupt':True}),
                 ('question_logs','intents_snapshot',[]),('question_logs','context_used',True),
                 ('nlp_intents','qa_id',2),('nlp_intent_examples','intent_id',2),
                 ('question_retention_settings','retention_days',None),('nlp_knowledge_state','revision',8)]
        for table,key,value in changes:
            data=nlp.expected_payload(MANIFEST);data[table][0][key]=value
            with self.subTest(table=table,key=key),self.assertRaises(RuntimeError):nlp.validate_payload(MANIFEST,data)
        data=nlp.expected_payload(MANIFEST);data['question_logs'][1]['handled_by']=None
        with self.assertRaises(RuntimeError):nlp.validate_payload(MANIFEST,data)

    def test_timezone_representation_is_normalized_but_timestamp_changes_fail(self):
        data=nlp.expected_payload(MANIFEST)
        data['documents'][0]['created_at']='2026-01-02T12:04:05+09:00'
        nlp.validate_payload(MANIFEST,data)
        data['documents'][0]['created_at']='2026-01-02T12:04:06+09:00'
        with self.assertRaises(RuntimeError):nlp.validate_payload(MANIFEST,data)

    def test_migration_singletons_are_valid_before_junit_not_fixture_rows(self):
        state=self.state();state['counts']={name:0 for name in state['counts']}
        state['counts'].update(question_retention_settings=1,nlp_knowledge_state=1)
        state['nlp_payload']={name:[] for name in nlp.table_names(MANIFEST)}
        state['nlp_payload']['question_retention_settings']=[dict(id=1,retention_days=None,version=0,updated_by=None)]
        state['nlp_payload']['nlp_knowledge_state']=[dict(id=1,revision=1)]
        nlp.validate_pristine(state)
        for table in ('question_logs','documents','question_retention_settings'):
            wrong=copy.deepcopy(state);wrong['counts'][table]+=1
            with self.subTest(table=table),self.assertRaises(RuntimeError):nlp.validate_pristine(wrong)
        wrong=copy.deepcopy(state);wrong['nlp_payload']['nlp_knowledge_state'][0]['revision']=2
        with self.assertRaises(RuntimeError):nlp.validate_pristine(wrong)

    def test_sql_switches_and_failures_propagate_without_live_db(self):
        captured=[]
        def sql(compose,env,stream):
            os.fstat(stream.fileno())  # Real subprocess stdin requires a file descriptor.
            captured.append(stream.read().decode())
        nlp.execute_file('flyway-nlp-fixture.sql',MANIFEST[:10],[],{},sql)
        self.assertTrue(captured[0].startswith('\\set nlp_v10 true\n'))
        self.assertIn('\\set nlp_v11 false\n',captured[0])
        self.assertNotIn('\\\\set',captured[0])
        failed_streams=[]
        def fail(compose,env,stream):
            failed_streams.append(stream)
            raise RuntimeError('SQL failed')
        with self.assertRaisesRegex(RuntimeError,'SQL failed'):
            nlp.execute_file('flyway-nlp-constraints.sql',MANIFEST,[],{},fail)
        self.assertTrue(failed_streams[0].closed)
        execute=Mock()
        with self.assertRaisesRegex(RuntimeError,'outside the repository'):
            nlp.execute_file('flyway-nlp-fixture.sql',MANIFEST,[],{},execute,temp_dir=ROOT)
        execute.assert_not_called()

    def test_snapshot_captures_full_new_rows_not_only_counts(self):
        state=self.state();expected=ci.migration_manifest(ROOT/'apps/api/src/main/resources/db/migration')
        history=[dict(installed_rank=i,version=row['version'],script=row['script'],checksum=row['checksum'],type='SQL',success=True)
                 for i,row in enumerate(expected,1)]
        replies=[json.dumps(history),'t','\n'.join(json.dumps(dict(name=k,rows=v)) for k,v in state['counts'].items()),
                 json.dumps(state['seed_records']),json.dumps(state['nlp_payload'])]
        with patch.object(ci,'query',side_effect=replies) as query:
            observed=ci.snapshot([],{},ROOT/'apps')
        self.assertEqual(observed['nlp_payload'],state['nlp_payload'])
        self.assertIn('jsonb_object_agg',query.call_args.args[2])
        ci.validate_fixture(observed)

    def test_sequence_inventory_values_and_called_flag_are_required(self):
        mapping={name:'public.'+name+'_id_seq' for name in nlp.IDENTITIES}
        states=self.sequences();query=Mock(side_effect=[json.dumps(mapping)]+[json.dumps(v) for v in states.values()])
        captured=nlp.capture_sequences(MANIFEST,[],{},ROOT,query)
        self.assertEqual(captured,states);nlp.validate_sequences(MANIFEST,captured)
        for table in states:
            for key,value in [('last_value',999),('is_called',False),('increment_by',2)]:
                wrong=copy.deepcopy(states);wrong[table][key]=value
                with self.subTest(table=table,key=key),self.assertRaises(RuntimeError):nlp.validate_sequences(MANIFEST,wrong)
        with self.assertRaises(RuntimeError):nlp.validate_sequences(MANIFEST,{})

    def test_unsafe_or_missing_sequence_identifiers_fail_before_querying(self):
        for mapping in ({},dict.fromkeys(nlp.IDENTITIES,"public.bad;DROP TABLE users"),dict.fromkeys(nlp.IDENTITIES,None)):
            query=Mock(return_value=json.dumps(mapping))
            with self.assertRaises(RuntimeError):nlp.capture_sequences(MANIFEST,[],{},ROOT,query)
            self.assertEqual(query.call_count,1)

    def test_sequence_comparison_detects_mutation_during_restart_or_restore(self):
        states=self.sequences()
        for table in states:
            wrong=copy.deepcopy(states);wrong[table]['last_value']+=1
            with patch.object(nlp,'capture_sequences',return_value=wrong),self.assertRaises(RuntimeError):
                nlp.require_sequences(MANIFEST,states,[],{},ROOT,Mock())
        with patch.object(nlp,'capture_sequences',return_value=states):
            nlp.require_sequences(MANIFEST,states,[],{},ROOT,Mock())

    def test_five_restored_inserts_use_default_identity_and_expected_ids(self):
        query=Mock(side_effect=['2','2','5','4','3'])
        result=nlp.verify_next_ids(MANIFEST,self.sequences(),[],{},ROOT,query)
        self.assertEqual(result,dict(documents=2,qa_entries=2,question_logs=5,nlp_intents=4,nlp_intent_examples=3))
        self.assertEqual(query.call_count,5)
        for call in query.call_args_list:
            statement=call.args[2]
            self.assertIn('RETURNING id',statement)
            self.assertNotRegex(statement,r'INSERT INTO \w+\([^)]*\bid\b')
        with self.assertRaises(RuntimeError):nlp.verify_next_ids(MANIFEST,{},[],{},ROOT,Mock())

    def test_wrong_restored_next_id_or_db_error_is_not_ignored(self):
        for index in range(5):
            replies=['2','2','5','4','3'];replies[index]='999'
            query=Mock(side_effect=replies)
            with self.assertRaises(RuntimeError):nlp.verify_next_ids(MANIFEST,self.sequences(),[],{},ROOT,query)
            self.assertEqual(query.call_count,index+1)
        with self.assertRaisesRegex(RuntimeError,'database failed'):
            nlp.verify_next_ids(MANIFEST,self.sequences(),[],{},ROOT,Mock(side_effect=RuntimeError('database failed')))

    def test_sql_fixture_and_probe_have_guards_balanced_switches_and_transactions(self):
        for name,end in [('flyway-nlp-fixture.sql','COMMIT;'),('flyway-nlp-constraints.sql','ROLLBACK;')]:
            text=(ROOT/'tests/infra'/name).read_text()
            if name=='flyway-nlp-fixture.sql':
                self.assertIn("current_database() <> 'automation_portal_flyway_test'",text)
            else:
                self.assertIn("current_database() NOT IN ('automation_portal_flyway_test','automation_portal_restore_test')",text)
            self.assertEqual(text.count('\\if :nlp_v'),10)
            self.assertEqual(text.count('\\endif'),10)
            self.assertTrue(text.rstrip().endswith(end))
        probe=(ROOT/'tests/infra/flyway-nlp-constraints.sql').read_text()
        self.assertNotIn('COMMIT;',probe)
        self.assertIn('observed_state IS DISTINCT FROM wanted_state',probe)
        self.assertIn('observed_constraint IS DISTINCT FROM wanted_constraint',probe)
        self.assertIn('GET STACKED DIAGNOSTICS',probe)
        calls=re.findall(r"SELECT pg_temp\.expect_nlp_failure\('((?:[^']|'')*)','(\d+)','([^']+)'\);",probe.split("\\if :nlp_v16")[0])
        self.assertEqual(len(calls),44)
        self.assertEqual({state for _,state,_ in calls},{'23503','23505','23514'})
        for statement,_,_ in calls:
            self.assertTrue(statement.startswith('UPDATE ') or re.match(r'INSERT INTO \w+\(id,',statement)
                            or statement.startswith(('INSERT INTO document_businesses(', 'INSERT INTO nlp_intent_businesses(')))

    def test_fixture_columns_and_probe_constraints_exist_in_unchanged_migrations(self):
        definitions={};constraints=set()
        for path in (ROOT/'apps/api/src/main/resources/db/migration').glob('V*.sql'):
            text=path.read_text(encoding='utf-8')
            constraints.update(re.findall(r'CONSTRAINT\s+(\w+)',text))
            for table,body in re.findall(r'CREATE TABLE\s+(\w+)\s*\((.*?)\n\);',text,re.S):
                columns=set()
                for line in body.splitlines():
                    m=re.match(r'\s*(\w+)\s+(?:bigint|smallint|int|varchar|text|boolean|date|timestamptz|uuid|double|jsonb)\b',line)
                    if m:
                        column=m.group(1);columns.add(column)
                        if 'REFERENCES' in line:constraints.add(table+'_'+column+'_fkey')
                        if 'CHECK' in line:constraints.add(table+'_'+column+'_check')
                        if 'UNIQUE' in line:constraints.add(table+'_'+column+'_key')
                    unique=re.search(r'UNIQUE \(([^)]+)\)',line)
                    if unique:constraints.add(table+'_'+'_'.join(x.strip() for x in unique.group(1).split(','))+'_key')
                    if 'PRIMARY KEY' in line:constraints.add(table+'_pkey')
                definitions[table]=columns
        constraints.add('question_logs_handled_by_fkey')  # V12 ALTER TABLE.
        fixture=(ROOT/'tests/infra/flyway-nlp-fixture.sql').read_text()
        for table,columns in re.findall(r'INSERT INTO (\w+) \(([^)]+)\)',fixture):
            with self.subTest(table=table):self.assertLessEqual(set(columns.split(',')),definitions[table])
        probe=(ROOT/'tests/infra/flyway-nlp-constraints.sql').read_text()
        for name in re.findall(r",'\d+','([^']+)'\);",probe.split('\\if :nlp_v16')[0]):
            with self.subTest(constraint=name):self.assertIn(name,constraints)

    def test_scheduler_disable_and_original_fixture_remain_wired(self):
        driver=(ROOT/'tests/infra/flyway_backup_restore.py').read_text()
        self.assertIn('--portal.nlp.retention-cleanup.enabled=false',driver)
        for name in ('flyway-backup-fixture.sql','flyway-v2-constraints.sql','flyway-nlp-fixture.sql','flyway-nlp-constraints.sql'):
            self.assertIn(name,driver)
        for marker in ('nlp.capture_sequences(', 'nlp.validate_sequences(', 'nlp.verify_next_ids('):self.assertIn(marker,driver)
        self.assertGreaterEqual(driver.count('nlp.require_sequences('),4)

    def test_v16_v17_full_payload_and_timezone_survive_restart_restore_comparison(self):
        expected=nlp.expected_payload(MANIFEST)
        for table,keys in {
            'nlp_knowledge_state':['sync_status','nlp_revision','sync_attempts','sync_error',
                'sync_checked_at','sync_next_attempt_at','sync_token','sync_lease_until'],
            'documents':['index_generation','index_attempts','index_next_attempt_at',
                'cleanup_completed_at','index_token','index_lease_until']}.items():
            for key in keys:
                data=copy.deepcopy(expected);data[table][0][key]=None
                with self.subTest(column=key),self.assertRaises(RuntimeError):
                    nlp.validate_payload(MANIFEST,data)
            for key in keys:
                if key.endswith('_at') or key.endswith('_lease_until'):
                    data=copy.deepcopy(expected);data[table][0][key]='2026-01-02T12:04:05+09:00'
                    nlp.validate_payload(MANIFEST,data)
                    data[table][0][key]='2026-01-02T03:04:05'
                    with self.assertRaises(RuntimeError):nlp.validate_payload(MANIFEST,data)
        self.assertEqual(len(nlp.table_names(MANIFEST)),11)
        self.assertEqual(len(nlp.IDENTITIES),5)
        self.assertNotIn('sync_status',nlp.expected_payload(MANIFEST[:15])['nlp_knowledge_state'][0])
        self.assertNotIn('index_generation',nlp.expected_payload(MANIFEST[:16])['documents'][0])

    def test_v16_v17_exact_checks_not_null_defaults_and_partial_index(self):
        probe=(ROOT/'tests/infra/flyway-nlp-constraints.sql').read_text()
        new=probe.split('\\if :nlp_v16')[1].split('\\if :nlp_v19')[0]
        checks=re.findall(r"SELECT pg_temp\.expect_nlp_failure\('((?:[^']|'')*)','23514','([^']+)'\);",new)
        self.assertEqual(len(checks),9)  # Seven constraints; each lease has two half-pairs.
        self.assertEqual(len({c for _,c in checks}),7)
        migrations=ROOT/'apps/api/src/main/resources/db/migration'
        ddl='\n'.join(p.read_text(encoding='utf-8') for p in migrations.glob('V1[67]__*.sql'))
        for _,name in checks:
            if name.startswith('documents_'):
                column=name.removeprefix('documents_').removesuffix('_check')
                self.assertRegex(ddl,r'ADD COLUMN '+column+r' .*CHECK')
            else:self.assertIn('CONSTRAINT '+name,ddl)
        for field in ('sync_status','sync_attempts','sync_next_attempt_at','index_generation','index_attempts'):
            self.assertRegex(ddl,r'ADD COLUMN '+field+r' [^,\n]*NOT NULL')
            self.assertIn("'23502','','"+field+"'",new)
        self.assertEqual(new.count("'23502',''"),5)
        for marker in ('transaction_timestamp()', 'sync_status=DEFAULT', 'sync_attempts=DEFAULT',
            'index_generation=1', 'index_attempts=0', 'indisvalid', 'indisready', 'indnkeyatts=2',
            "pg_get_indexdef(indexrelid,1,true)='index_next_attempt_at'",
            "pg_get_indexdef(indexrelid,2,true)='id'", '(index_next_attempt_at IS NOT NULL)',
            'observed_column IS DISTINCT FROM wanted_column'):
            self.assertIn(marker,probe)
        self.assertIn('index_next_attempt_at IS NOT NULL',ddl)
        self.assertIn('INSERT INTO documents(id,',new)
        self.assertTrue(probe.rstrip().endswith('ROLLBACK;'))


if __name__=='__main__':
    unittest.main()
