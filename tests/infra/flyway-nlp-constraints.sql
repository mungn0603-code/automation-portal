-- Synthetic data only. Called after the unchanged V1-V9 fixture.
-- Version switches are supplied by the driver from source-matched Flyway history.
BEGIN;
DO $guard$ BEGIN
  IF current_database() NOT IN ('automation_portal_flyway_test','automation_portal_restore_test') THEN
    RAISE EXCEPTION 'NLP fixture/probes require isolated Flyway source/restore databases';
  END IF;
END $guard$;
-- No identity defaults are used in probes. Failures must be the exact expected
-- SQLSTATE AND constraint, never missing table/column/connection failures.
CREATE FUNCTION pg_temp.expect_nlp_failure(statement text, wanted_state text, wanted_constraint text, wanted_column text DEFAULT NULL)
RETURNS void LANGUAGE plpgsql AS $probe$
DECLARE observed_state text; observed_constraint text; observed_column text;
BEGIN
  BEGIN
    EXECUTE statement;
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME, observed_column = COLUMN_NAME;
  END;
  IF observed_state IS DISTINCT FROM wanted_state
     OR observed_constraint IS DISTINCT FROM wanted_constraint
     OR (wanted_column IS NOT NULL AND observed_column IS DISTINCT FROM wanted_column) THEN
    RAISE EXCEPTION 'NLP constraint probe expected %/%/%, got %/%/%',
      wanted_state,wanted_constraint,coalesce(wanted_column,'any'),
      coalesce(observed_state,'success'),coalesce(observed_constraint,'none'),
      coalesce(observed_column,'none');
  END IF;
END $probe$;
\if :nlp_v10
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET business_scope=''INVALID'' WHERE id=1','23514','chk_document_business_scope');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET title='' '' WHERE id=1','23514','chk_document_title');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET external_url=NULL WHERE id=1','23514','chk_document_source');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET content_revision=0 WHERE id=1','23514','chk_document_revision');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_status=''INVALID'' WHERE id=1','23514','chk_document_index_status');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET document_type_id=999999 WHERE id=1','23503','documents_document_type_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET created_by=999999 WHERE id=1','23503','documents_created_by_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE document_businesses SET document_id=999999 WHERE document_id=1','23503','document_businesses_document_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE document_businesses SET business_id=999999 WHERE document_id=1','23503','document_businesses_business_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_entries SET business_scope=''INVALID'' WHERE id=1','23514','chk_qa_business_scope');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_entries SET question='' '' WHERE id=1','23514','chk_qa_content');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_entries SET source_page=0 WHERE id=1','23514','chk_qa_source');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_entries SET source_document_id=999999 WHERE id=1','23503','qa_entries_source_document_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_businesses SET qa_id=999999 WHERE qa_id=1','23503','qa_businesses_qa_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE qa_businesses SET business_id=999999 WHERE qa_id=1','23503','qa_businesses_business_id_fkey');
SELECT pg_temp.expect_nlp_failure('INSERT INTO document_businesses(document_id,business_id) VALUES (1,1)','23505','document_businesses_pkey');
SELECT pg_temp.expect_nlp_failure('INSERT INTO qa_entries(id,qa_key,question,answer,created_at,updated_at) VALUES (9001,''INFRA-QA-V15'',''probe'',''probe'',now(),now())','23505','qa_entries_qa_key_key');
\endif
\if :nlp_v11
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET request_type=''INVALID'' WHERE id=1','23514','chk_question_request_type');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET masked_query='' '' WHERE id=1','23514','chk_question_masked_query');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET status=''INVALID'' WHERE id=1','23514','chk_question_status');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET confidence=2 WHERE id=1','23514','chk_question_confidence');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET context_used=true WHERE id=1','23514','chk_question_context');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET response_snapshot=''[]''::jsonb WHERE id=1','23514','chk_question_snapshots');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET user_id=999999 WHERE id=1','23503','question_logs_user_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET business_id=999999 WHERE id=1','23503','question_logs_business_id_fkey');
\endif
\if :nlp_v12
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET handled_at=NULL WHERE id=2','23514','chk_question_handling');
SELECT pg_temp.expect_nlp_failure('UPDATE question_logs SET handled_by=999999 WHERE id=2','23503','question_logs_handled_by_fkey');
\endif
\if :nlp_v13
SELECT pg_temp.expect_nlp_failure('UPDATE question_retention_settings SET id=2 WHERE id=1','23514','question_retention_settings_id_check');
SELECT pg_temp.expect_nlp_failure('UPDATE question_retention_settings SET retention_days=0 WHERE id=1','23514','question_retention_settings_retention_days_check');
SELECT pg_temp.expect_nlp_failure('UPDATE question_retention_settings SET version=-1 WHERE id=1','23514','question_retention_settings_version_check');
SELECT pg_temp.expect_nlp_failure('UPDATE question_retention_settings SET updated_by=999999 WHERE id=1','23503','question_retention_settings_updated_by_fkey');
\endif
\if :nlp_v14
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intents SET name='' '' WHERE id=1','23514','chk_nlp_intent_content');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intents SET business_scope=''INVALID'' WHERE id=1','23514','chk_nlp_intent_scope');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intents SET target_type=''INVALID'' WHERE id=1','23514','chk_nlp_intent_target');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intents SET qa_id=999999 WHERE id=1','23503','nlp_intents_qa_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intents SET document_id=999999 WHERE id=2','23503','nlp_intents_document_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intent_businesses SET intent_id=999999 WHERE intent_id=1','23503','nlp_intent_businesses_intent_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intent_businesses SET business_id=999999 WHERE intent_id=1','23503','nlp_intent_businesses_business_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intent_examples SET intent_id=999999 WHERE id=1','23503','nlp_intent_examples_intent_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_intent_examples SET example='' '' WHERE id=1','23514','nlp_intent_examples_example_check');
SELECT pg_temp.expect_nlp_failure('INSERT INTO nlp_intent_businesses(intent_id,business_id) VALUES (1,1)','23505','nlp_intent_businesses_pkey');
SELECT pg_temp.expect_nlp_failure('INSERT INTO nlp_intent_examples(id,intent_id,example,created_at) VALUES (9001,1,''Synthetic example 1'',now())','23505','nlp_intent_examples_intent_id_example_key');
\endif
\if :nlp_v15
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET id=2 WHERE id=1','23514','nlp_knowledge_state_id_check');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET revision=0 WHERE id=1','23514','nlp_knowledge_state_revision_check');
\endif
\if :nlp_v16
-- Exact CHECK names/SQLSTATE; both forbidden lease half-pairs are exercised.
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_status=''INVALID'' WHERE id=1','23514','chk_nlp_sync_status');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET nlp_revision=0 WHERE id=1','23514','chk_nlp_sync_revision');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_attempts=-1 WHERE id=1','23514','chk_nlp_sync_attempts');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_token=NULL WHERE id=1','23514','chk_nlp_sync_lease');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_lease_until=NULL WHERE id=1','23514','chk_nlp_sync_lease');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_status=NULL WHERE id=1','23502','','sync_status');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_attempts=NULL WHERE id=1','23502','','sync_attempts');
SELECT pg_temp.expect_nlp_failure('UPDATE nlp_knowledge_state SET sync_next_attempt_at=NULL WHERE id=1','23502','','sync_next_attempt_at');
-- Defaults must be transaction now(), not the fixed synthetic fixture timestamp.
UPDATE nlp_knowledge_state SET sync_status=DEFAULT,sync_attempts=DEFAULT,sync_next_attempt_at=DEFAULT,
 nlp_revision=NULL,sync_error=NULL,sync_checked_at=NULL,sync_token=NULL,sync_lease_until=NULL WHERE id=1;
DO $defaults$
DECLARE allowed text;
BEGIN
 IF NOT EXISTS (SELECT 1 FROM nlp_knowledge_state WHERE id=1 AND sync_status='PENDING'
  AND sync_attempts=0 AND sync_next_attempt_at=transaction_timestamp()
  AND nlp_revision IS NULL AND sync_error IS NULL AND sync_checked_at IS NULL
  AND sync_token IS NULL AND sync_lease_until IS NULL) THEN
  RAISE EXCEPTION 'V16 default/nullable contract mismatch';
 END IF;
 FOREACH allowed IN ARRAY ARRAY['PENDING','SYNCING','SYNCED','RETRYING','FAILED'] LOOP
  UPDATE nlp_knowledge_state SET sync_status=allowed WHERE id=1;
 END LOOP;
END $defaults$;
\endif
\if :nlp_v17
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_generation=0 WHERE id=1','23514','documents_index_generation_check');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_attempts=-1 WHERE id=1','23514','documents_index_attempts_check');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_token=NULL WHERE id=1','23514','chk_document_index_lease');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_lease_until=NULL WHERE id=1','23514','chk_document_index_lease');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_generation=NULL WHERE id=1','23502','','index_generation');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET index_attempts=NULL WHERE id=1','23502','','index_attempts');
-- Explicit ID: never consume the identity sequence, even on transaction rollback.
INSERT INTO documents(id,document_type_id,title,source_type,external_url,created_by,created_at,updated_at)
 VALUES (9002,1,'Synthetic default probe','LINK','https://example.invalid/default',1,now(),now());
DO $defaults$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM documents WHERE id=9002 AND index_generation=1 AND index_attempts=0
  AND index_next_attempt_at=transaction_timestamp() AND cleanup_completed_at IS NULL
  AND index_token IS NULL AND index_lease_until IS NULL) THEN
  RAISE EXCEPTION 'V17 default contract mismatch';
 END IF;
END $defaults$;
UPDATE documents SET index_next_attempt_at=NULL,cleanup_completed_at=NULL,index_token=NULL,index_lease_until=NULL WHERE id=9002;
DO $nullable$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM documents WHERE id=9002 AND index_next_attempt_at IS NULL
  AND cleanup_completed_at IS NULL AND index_token IS NULL AND index_lease_until IS NULL) THEN
  RAISE EXCEPTION 'V17 nullable contract mismatch';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM pg_index WHERE indexrelid=to_regclass('public.idx_documents_pending_index')
  AND indrelid='public.documents'::regclass AND indisvalid AND indisready AND NOT indisunique
  AND indnkeyatts=2 AND indnatts=2
  AND pg_get_indexdef(indexrelid,1,true)='index_next_attempt_at'
  AND pg_get_indexdef(indexrelid,2,true)='id'
  AND pg_get_expr(indpred,indrelid)='(index_next_attempt_at IS NOT NULL)') THEN
  RAISE EXCEPTION 'V17 partial index contract mismatch';
 END IF;
END $nullable$;
\endif
\if :nlp_v19
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET file_size_bytes=-1 WHERE id=1','23514','documents_file_size_bytes_check');
SELECT pg_temp.expect_nlp_failure('UPDATE documents SET page_count=0 WHERE id=1','23514','documents_page_count_check');
UPDATE documents SET file_size_bytes=0,page_count=1 WHERE id=1;
DO $metadata$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM documents WHERE id=1 AND file_size_bytes=0 AND page_count=1) THEN
  RAISE EXCEPTION 'V19 metadata boundary contract mismatch';
 END IF;
END $metadata$;
UPDATE documents SET file_size_bytes=NULL,page_count=NULL WHERE id=1;
DO $metadata$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM documents WHERE id=1 AND file_size_bytes IS NULL AND page_count IS NULL) THEN
  RAISE EXCEPTION 'V19 nullable metadata contract mismatch';
 END IF;
END $metadata$;
\endif
\if :nlp_v20
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET content_revision=0 WHERE document_id=1','23514','chk_document_version_revision');
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET external_url=NULL WHERE document_id=1','23514','chk_document_version_source');
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET document_id=999999 WHERE document_id=1','23503','document_versions_document_id_fkey');
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET created_by=999999 WHERE document_id=1','23503','document_versions_created_by_fkey');
SELECT pg_temp.expect_nlp_failure('INSERT INTO document_versions SELECT * FROM document_versions WHERE document_id=1','23505','document_versions_pkey');
UPDATE document_versions SET source_type='FILE',storage_key='synthetic-version.pdf',
 original_filename='manual.pdf',external_url=NULL,file_size_bytes=0,page_count=1 WHERE document_id=1;
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET file_size_bytes=-1 WHERE document_id=1','23514','chk_document_version_size');
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET page_count=0 WHERE document_id=1','23514','chk_document_version_pages');
SELECT pg_temp.expect_nlp_failure('UPDATE document_versions SET storage_key=NULL WHERE document_id=1','23514','chk_document_version_source');
UPDATE document_versions SET file_size_bytes=NULL,page_count=NULL WHERE document_id=1;
DO $version_metadata$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM document_versions WHERE document_id=1 AND content_revision=3
  AND file_size_bytes IS NULL AND page_count IS NULL) THEN
  RAISE EXCEPTION 'V20 nullable version metadata contract mismatch';
 END IF;
END $version_metadata$;
\endif
-- All positive/default probes and intentional failures are rolled back together.
ROLLBACK;
