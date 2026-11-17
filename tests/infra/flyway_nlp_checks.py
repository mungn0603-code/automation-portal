"""Synthetic V10-V20 test helpers. No Docker/DB operations on import.

All execution is supplied by the isolated Flyway driver's callbacks. No real
people, documents, passwords, models, or development storage are used.
"""
import datetime as dt
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent
STAMP = "2026-01-02T03:04:05+00:00"
MIGRATION_TABLES = {
    10: ("documents", "document_businesses", "qa_entries", "qa_businesses"),
    11: ("question_logs",),
    12: (),
    13: ("question_retention_settings",),
    14: ("nlp_intents", "nlp_intent_businesses", "nlp_intent_examples"),
    15: ("nlp_knowledge_state",),
    16: (),
    17: (),
    19: (),
    20: ("document_versions",),
}
IDENTITIES = {"documents": (10, 1), "qa_entries": (10, 1),
              "question_logs": (11, 4), "nlp_intents": (14, 3),
              "nlp_intent_examples": (14, 2)}
KEYS = {"document_versions": "document_id,content_revision",
        "document_businesses": "document_id,business_id",
        "qa_businesses": "qa_id,business_id",
        "nlp_intent_businesses": "intent_id,business_id"}


def versions(manifest):
    found = set()
    for row in manifest:
        parts = [int(x) for x in row["version"].replace("_", ".").split(".")]
        while len(parts) > 1 and parts[-1] == 0:
            parts.pop()
        if len(parts) == 1 and parts[0] in MIGRATION_TABLES:
            found.add(parts[0])
    return found


def table_names(manifest):
    return [table for version in sorted(versions(manifest)) for table in MIGRATION_TABLES[version]]


def expected_payload(manifest):
    active = versions(manifest)
    rows = {}
    if 10 in active:
        rows.update(documents=[dict(id=1,business_scope="SELECTED",document_type_id=1,
            title="Infra synthetic document",effective_date="2026-01-01",source_type="LINK",
            storage_key=None,original_filename=None,external_url="https://example.invalid/infra-doc",
            content_revision=3,index_status="READY",index_error=None,created_by=1,
            created_at=STAMP,updated_at=STAMP,deleted_at=None)],
            document_businesses=[dict(document_id=1,business_id=1)],
            qa_entries=[dict(id=1,business_scope="SELECTED",qa_key="INFRA-QA-V15",
                question="Synthetic question",answer="Synthetic answer",source_document_id=1,
                source_page=2,is_active=True,created_at=STAMP,updated_at=STAMP)],
            qa_businesses=[dict(qa_id=1,business_id=1)])
    if 11 in active:
        rows["question_logs"] = [dict(id=i,user_id=1,business_id=1,
            conversation_id="00000000-0000-4000-8000-000000000015",request_type=kind,
            masked_query="Synthetic masked question "+str(i),status=status,
            intent_key="INFRA-INTENT-QA" if i in (1,4) else None,
            confidence=0.9 if i==1 else (0.5 if i==4 else None),context_used=i==4,
            response_snapshot={"status":status,"fixture":i},
            intents_snapshot=[{"intent":"INFRA-INTENT-QA","confidence":0.9}] if i==1 else [],
            created_at=STAMP)
            for i,status,kind in ((1,"answered","QUESTION"),(2,"no_answer","NONE_SELECTED"),
                                  (3,"no_answer","QUESTION"),(4,"clarify","QUESTION"))]
        if 12 in active:
            for row in rows["question_logs"]:
                row.update(handled_by=1 if row["id"]==2 else None,
                           handled_at=STAMP if row["id"]==2 else None)
    if 13 in active:
        rows["question_retention_settings"]=[dict(id=1,retention_days=30,version=7,
                                                   updated_by=1,updated_at=STAMP)]
    if 14 in active:
        rows["nlp_intents"]=[dict(id=i,intent_key="INFRA-INTENT-"+kind,name="Synthetic "+kind,
            business_scope="SELECTED",target_type=kind,qa_id=1 if kind=="QA" else None,
            document_id=1 if kind=="DOC" else None,screen_path="/infra-fixture" if kind=="SCREEN" else None,
            is_active=True,created_at=STAMP,updated_at=STAMP)
            for i,kind in ((1,"QA"),(2,"DOC"),(3,"SCREEN"))]
        rows["nlp_intent_businesses"]=[dict(intent_id=i,business_id=1) for i in (1,2,3)]
        rows["nlp_intent_examples"]=[dict(id=i,intent_id=1,example="Synthetic example "+str(i),
                                         created_at=STAMP) for i in (1,2)]
    if 15 in active:
        rows["nlp_knowledge_state"]=[dict(id=1,revision=7,updated_at=STAMP)]
    if 16 in active:
        rows["nlp_knowledge_state"][0].update(sync_status="RETRYING",nlp_revision=6,
            sync_attempts=2,sync_error="RETRYABLE",sync_checked_at=STAMP,
            sync_next_attempt_at=STAMP,sync_token="00000000-0000-4000-8000-000000000016",
            sync_lease_until=STAMP)
    if 17 in active:
        rows["documents"][0].update(index_generation=3,index_attempts=2,
            index_next_attempt_at=STAMP,cleanup_completed_at=STAMP,
            index_token="00000000-0000-4000-8000-000000000017",index_lease_until=STAMP)
    if 19 in active:
        rows["documents"][0].update(file_size_bytes=None, page_count=None)
    if 20 in active:
        rows["document_versions"] = [dict(document_id=1,content_revision=3,source_type="LINK",
            storage_key=None,original_filename=None,external_url="https://example.invalid/infra-doc",
            effective_date="2026-01-01",file_size_bytes=None,page_count=None,created_by=1,created_at=STAMP)]
    return rows


def fixture_counts(manifest):
    return {name:len(rows) for name,rows in expected_payload(manifest).items()}


def payload_sql(manifest):
    tables = table_names(manifest)
    if not tables:
        return None
    pieces = ["SELECT '"+table+"' AS name, (SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY "
              +KEYS.get(table,"id")+"),'[]'::jsonb) FROM public."+table+" t) AS payload_rows"
              for table in tables]
    return "SELECT jsonb_object_agg(name,payload_rows) FROM ("+" UNION ALL ".join(pieces)+") payload;"


def canonical_payload(payload):
    value = json.loads(json.dumps(payload))
    if not isinstance(value,dict):
        raise RuntimeError("NLP fixture payload must be an object.")
    for rows in value.values():
        if not isinstance(rows,list):
            raise RuntimeError("NLP fixture rows must be arrays.")
        for row in rows:
            for key,item in row.items():
                if (key.endswith("_at") or key.endswith("_lease_until")) and item is not None:
                    parsed = dt.datetime.fromisoformat(item)
                    if parsed.tzinfo is None:
                        raise RuntimeError("NLP fixture timestamp requires timezone.")
                    row[key] = parsed.astimezone(dt.timezone.utc).isoformat()
    return value


def validate_payload(manifest,payload):
    if canonical_payload(payload) != expected_payload(manifest):
        raise RuntimeError("NLP fixture payload/relationships differ from synthetic expectations.")


def validate_pristine(state):
    # V13/V15 intentionally insert singleton rows during migration, not JUnit.
    singleton = {"question_retention_settings","nlp_knowledge_state"}
    if any(count != (1 if name in singleton else 0) for name,count in state["counts"].items()):
        raise RuntimeError("Unexpected business data before fixture insertion.")
    for name,rows in state.get("nlp_payload",{}).items():
        if name not in singleton:
            if rows:raise RuntimeError("Unexpected NLP business data before fixture insertion.")
        elif len(rows)!=1 or rows[0].get("id")!=1:
            raise RuntimeError("Invalid migration singleton state.")
        elif name=="question_retention_settings" and any(
                rows[0].get(k)!=v for k,v in {"retention_days":None,"version":0,"updated_by":None}.items()):
            raise RuntimeError("Retention bootstrap was changed before fixture insertion.")
        elif name=="nlp_knowledge_state" and rows[0].get("revision")!=1:
            raise RuntimeError("Knowledge bootstrap was changed before fixture insertion.")


def execute_file(name,manifest,compose,env,execute_sql,*,temp_dir=None):
    active = versions(manifest)
    if not active:
        return False
    switches = "".join("\\set nlp_v"+str(v)+" "+("true" if v in active else "false")+"\n"
                       for v in sorted(MIGRATION_TABLES))
    # subprocess stdin requires fileno(); never use BytesIO for the real driver.
    # Runtime supplies its unique external trial directory. The file closes on errors.
    import tempfile
    if temp_dir is not None and Path(temp_dir).resolve().is_relative_to(ROOT.parents[1]):
        raise RuntimeError("SQL probe temporary storage must be outside the repository.")
    content = switches.encode()+(ROOT/name).read_bytes()
    with tempfile.TemporaryFile(prefix="ax-flyway-nlp-sql-",dir=temp_dir) as stream:
        stream.write(content)
        stream.seek(0)
        execute_sql(compose,env,stream)
    return True


def capture_sequences(manifest,compose,env,work,query):
    active = versions(manifest)
    selected = [name for name,(version,_) in IDENTITIES.items() if version in active]
    if not selected:return {}
    parts=["SELECT '"+name+"' AS name, pg_get_serial_sequence('public."+name+"','id') AS seq" for name in selected]
    mapping=json.loads(query(compose,env,"SELECT json_object_agg(name,seq) FROM ("+
                             " UNION ALL ".join(parts)+") identities;",work))
    if not isinstance(mapping,dict) or set(mapping)!=set(selected):
        raise RuntimeError("NLP identity sequence inventory mismatch.")
    result={}
    for table in selected:
        sequence=mapping[table]
        if not isinstance(sequence,str) or not re.fullmatch(r"public\.[a-z_][a-z_0-9]*",sequence):
            raise RuntimeError("Unexpected NLP identity sequence identifier.")
        statement="SELECT json_build_object('last_value',last_value,'is_called',is_called,"+ \
                  "'increment_by',(SELECT seqincrement FROM pg_sequence WHERE seqrelid='"+sequence+"'::regclass)) FROM "+sequence+";"
        result[table]=json.loads(query(compose,env,statement,work))
    return result


def validate_sequences(manifest,observed):
    expected={name:dict(last_value=last,is_called=True,increment_by=1)
              for name,(version,last) in IDENTITIES.items() if version in versions(manifest)}
    if observed!=expected:
        raise RuntimeError("NLP fixture sequence values differ from expectations.")


def require_sequences(manifest,expected,compose,env,work,query):
    if capture_sequences(manifest,compose,env,work,query)!=expected:
        raise RuntimeError("NLP sequence state changed across validation/restart/restore.")


NEXT_INSERTS={
 "documents": "INSERT INTO documents(document_type_id,title,source_type,external_url,created_by,created_at,updated_at) VALUES (1,'Synthetic next document','LINK','https://example.invalid/next',1,now(),now()) RETURNING id;",
 "qa_entries": "INSERT INTO qa_entries(qa_key,question,answer,source_document_id,source_page,created_at,updated_at) VALUES ('INFRA-QA-NEXT','Synthetic next question','Synthetic next answer',1,1,now(),now()) RETURNING id;",
 "question_logs": "INSERT INTO question_logs(user_id,business_id,conversation_id,request_type,masked_query,status,context_used,response_snapshot,intents_snapshot,created_at) VALUES (1,1,'00000000-0000-4000-8000-000000000016','QUESTION','Synthetic next masked query','no_answer',false,'{}','[]',now()) RETURNING id;",
 "nlp_intents": "INSERT INTO nlp_intents(intent_key,name,target_type,qa_id,created_at,updated_at) VALUES ('INFRA-INTENT-NEXT','Synthetic next intent','QA',1,now(),now()) RETURNING id;",
 "nlp_intent_examples": "INSERT INTO nlp_intent_examples(intent_id,example,created_at) VALUES (1,'Synthetic next example',now()) RETURNING id;",
}


def verify_next_ids(manifest,expected,compose,env,work,query):
    selected={name for name,(version,_) in IDENTITIES.items() if version in versions(manifest)}
    if set(expected)!=selected:
        raise RuntimeError("Missing baseline for restored NLP identity INSERT checks.")
    result={}
    for table in IDENTITIES:
        if table not in selected:continue
        state=expected[table]
        next_id=state["last_value"]+state["increment_by"] if state["is_called"] else state["last_value"]
        actual=int(query(compose,env,NEXT_INSERTS[table],work).splitlines()[0])
        if actual!=next_id:raise RuntimeError("Restored NLP identity did not continue: "+table)
        result[table]=actual
    return result
