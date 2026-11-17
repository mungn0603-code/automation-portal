-- Synthetic data only. Called after the unchanged V1-V9 fixture.
-- Version switches are supplied by the driver from source-matched Flyway history.
BEGIN;
DO $guard$ BEGIN
  IF current_database() <> 'automation_portal_flyway_test' THEN
    RAISE EXCEPTION 'NLP fixture/probes require the isolated source database';
  END IF;
END $guard$;
\if :nlp_v10
INSERT INTO documents (business_scope,document_type_id,title,effective_date,source_type,storage_key,original_filename,external_url,content_revision,index_status,index_error,created_by,created_at,updated_at,deleted_at) VALUES ('SELECTED',1,'Infra synthetic document','2026-01-01','LINK',NULL,NULL,'https://example.invalid/infra-doc',3,'READY',NULL,1,'2026-01-02T03:04:05+00:00','2026-01-02T03:04:05+00:00',NULL);
INSERT INTO document_businesses (document_id,business_id) VALUES (1,1);
INSERT INTO qa_entries (business_scope,qa_key,question,answer,source_document_id,source_page,is_active,created_at,updated_at) VALUES ('SELECTED','INFRA-QA-V15','Synthetic question','Synthetic answer',1,2,true,'2026-01-02T03:04:05+00:00','2026-01-02T03:04:05+00:00');
INSERT INTO qa_businesses (qa_id,business_id) VALUES (1,1);
\endif
\if :nlp_v11
INSERT INTO question_logs (user_id,business_id,conversation_id,request_type,masked_query,status,intent_key,confidence,context_used,response_snapshot,intents_snapshot,created_at) VALUES (1,1,'00000000-0000-4000-8000-000000000015','QUESTION','Synthetic masked question 1','answered','INFRA-INTENT-QA',0.9,false,'{"status":"answered","fixture":1}'::jsonb,'[{"intent":"INFRA-INTENT-QA","confidence":0.9}]'::jsonb,'2026-01-02T03:04:05+00:00');
INSERT INTO question_logs (user_id,business_id,conversation_id,request_type,masked_query,status,intent_key,confidence,context_used,response_snapshot,intents_snapshot,created_at) VALUES (1,1,'00000000-0000-4000-8000-000000000015','NONE_SELECTED','Synthetic masked question 2','no_answer',NULL,NULL,false,'{"status":"no_answer","fixture":2}'::jsonb,'[]'::jsonb,'2026-01-02T03:04:05+00:00');
INSERT INTO question_logs (user_id,business_id,conversation_id,request_type,masked_query,status,intent_key,confidence,context_used,response_snapshot,intents_snapshot,created_at) VALUES (1,1,'00000000-0000-4000-8000-000000000015','QUESTION','Synthetic masked question 3','no_answer',NULL,NULL,false,'{"status":"no_answer","fixture":3}'::jsonb,'[]'::jsonb,'2026-01-02T03:04:05+00:00');
INSERT INTO question_logs (user_id,business_id,conversation_id,request_type,masked_query,status,intent_key,confidence,context_used,response_snapshot,intents_snapshot,created_at) VALUES (1,1,'00000000-0000-4000-8000-000000000015','QUESTION','Synthetic masked question 4','clarify','INFRA-INTENT-QA',0.5,true,'{"status":"clarify","fixture":4}'::jsonb,'[]'::jsonb,'2026-01-02T03:04:05+00:00');
\endif
\if :nlp_v12
UPDATE question_logs SET handled_by=1, handled_at='2026-01-02T03:04:05+00:00' WHERE id=2;
\endif
\if :nlp_v13
UPDATE question_retention_settings SET retention_days=30, version=7, updated_by=1, updated_at='2026-01-02T03:04:05+00:00' WHERE id=1 AND retention_days IS NULL AND version=0;
\endif
\if :nlp_v14
INSERT INTO nlp_intents (intent_key,name,business_scope,target_type,qa_id,document_id,screen_path,is_active,created_at,updated_at) VALUES ('INFRA-INTENT-QA','Synthetic QA','SELECTED','QA',1,NULL,NULL,true,'2026-01-02T03:04:05+00:00','2026-01-02T03:04:05+00:00');
INSERT INTO nlp_intents (intent_key,name,business_scope,target_type,qa_id,document_id,screen_path,is_active,created_at,updated_at) VALUES ('INFRA-INTENT-DOC','Synthetic DOC','SELECTED','DOC',NULL,1,NULL,true,'2026-01-02T03:04:05+00:00','2026-01-02T03:04:05+00:00');
INSERT INTO nlp_intents (intent_key,name,business_scope,target_type,qa_id,document_id,screen_path,is_active,created_at,updated_at) VALUES ('INFRA-INTENT-SCREEN','Synthetic SCREEN','SELECTED','SCREEN',NULL,NULL,'/infra-fixture',true,'2026-01-02T03:04:05+00:00','2026-01-02T03:04:05+00:00');
INSERT INTO nlp_intent_businesses (intent_id,business_id) VALUES (1,1);
INSERT INTO nlp_intent_businesses (intent_id,business_id) VALUES (2,1);
INSERT INTO nlp_intent_businesses (intent_id,business_id) VALUES (3,1);
INSERT INTO nlp_intent_examples (intent_id,example,created_at) VALUES (1,'Synthetic example 1','2026-01-02T03:04:05+00:00');
INSERT INTO nlp_intent_examples (intent_id,example,created_at) VALUES (1,'Synthetic example 2','2026-01-02T03:04:05+00:00');
\endif
\if :nlp_v15
UPDATE nlp_knowledge_state SET revision=7, updated_at='2026-01-02T03:04:05+00:00' WHERE id=1 AND revision=1;
\endif
\if :nlp_v16
UPDATE nlp_knowledge_state SET sync_status='RETRYING',nlp_revision=6,sync_attempts=2,
 sync_error='RETRYABLE',sync_checked_at='2026-01-02T03:04:05Z',
 sync_next_attempt_at='2026-01-02T03:04:05Z',sync_token='00000000-0000-4000-8000-000000000016',
 sync_lease_until='2026-01-02T03:04:05Z' WHERE id=1;
\endif
\if :nlp_v17
UPDATE documents SET index_generation=3,index_attempts=2,
 index_next_attempt_at='2026-01-02T03:04:05Z',cleanup_completed_at='2026-01-02T03:04:05Z',
 index_token='00000000-0000-4000-8000-000000000017',index_lease_until='2026-01-02T03:04:05Z' WHERE id=1;
\endif
\if :nlp_v19
-- Existing LINK fixtures retain unknown file metadata after V19.
UPDATE documents SET file_size_bytes=NULL,page_count=NULL WHERE id=1;
\endif
\if :nlp_v20
INSERT INTO document_versions (document_id,content_revision,source_type,storage_key,original_filename,external_url,effective_date,file_size_bytes,page_count,created_by,created_at)
 SELECT id,content_revision,source_type,storage_key,original_filename,external_url,effective_date,
 file_size_bytes,page_count,created_by,updated_at FROM documents WHERE id=1;
\endif
COMMIT;
