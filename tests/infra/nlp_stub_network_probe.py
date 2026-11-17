"""JSON contract checks for the isolated HTTP fixture, not real NLP or Spring."""
import json
import os
import sys
import urllib.error
import urllib.request


class ProbeError(RuntimeError):
    pass


def check(condition, description):
    if not condition:
        raise ProbeError(description)


def run(base_url, token):
    check(bool(token), "A temporary service token is required")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(payload=None, auth="valid", path="/v1/ask"):
        headers = {"Content-Type": "application/json"}
        if auth != "missing":
            headers["X-Service-Token"] = token if auth == "valid" else token + "x"
        data = None if payload is None else json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(base_url + path, data=data, headers=headers)
        try:
            response = opener.open(req, timeout=5)
        except urllib.error.HTTPError as exc:
            response = exc
        with response:
            raw = response.read(65537)
            check(len(raw) <= 65536, "Fixture response exceeds the test limit")
            try:
                body = json.loads(raw)
            except (ValueError, UnicodeDecodeError):
                raise ProbeError("Fixture response is not JSON") from None
            check(isinstance(body, dict), "Fixture response must be an object")
            return response.status, body

    code, health = request(auth="missing", path="/health")
    check(code == 200 and health.get("status") == "ok" and
          health.get("config_fingerprint") == "infra-stub-not-a-model",
          "Refusing a service that is not the isolated fixture")
    for auth in ("missing", "wrong"):
        code, body = request({"query": "fixture:none"}, auth=auth)
        check(code == 401 and body.get("code") == "NLP_UNAUTHORIZED" and
              body.get("fieldErrors") == [], "Authentication contract mismatch")
    common = {"status", "intent", "confidence", "answer", "candidates", "intents",
              "masked_query", "context_used", "guide"}
    evidence_fields = {"type", "label", "text", "doc_title", "page", "quote", "doc_id",
                       "path", "qa_key", "intent", "score"}

    def verify_evidence(value):
        check(isinstance(value,dict) and set(value)==evidence_fields,"Common evidence fields mismatch")
        check(value["type"] in ("QA","DOC","SCREEN") and isinstance(value["label"],str),
              "Evidence type/label mismatch")
        check(type(value["score"]) in (int,float) and 0 <= value["score"] <= 1,"Evidence score mismatch")
        if value["type"]=="QA":
            check(isinstance(value["qa_key"],str) and isinstance(value["text"],str),"QA data missing")
        elif value["type"]=="DOC":
            check(isinstance(value["doc_id"],str) and isinstance(value["doc_title"],str)
                  and isinstance(value["page"],int) and isinstance(value["quote"],str),"DOC evidence missing")
            check(value["text"] is None and value["qa_key"] is None,"DOC nullable fields mismatch")
        else:
            check(isinstance(value["path"],str) and value["doc_id"] is None,"SCREEN path mismatch")

    def verify_common(body):
        check(set(body)==common,"Common response contract mismatch")
        check(isinstance(body["masked_query"],str) and isinstance(body["context_used"],bool),"Mask/context mismatch")
        check(isinstance(body["intents"],list) and isinstance(body["candidates"],list),"Ranking arrays missing")
        for row in body["intents"]:
            check(isinstance(row,dict) and set(row)=={"intent","name","confidence"},"Intent rank mismatch")
        if body["status"] in ("answered","no_answer"):
            guide=body["guide"]
            check(isinstance(guide,dict) and set(guide)=={"kind","text"}
                  and isinstance(guide["text"],str),"Guide missing")
            check(guide["kind"] in ({"more"} if body["status"]=="answered" else {"rephrase","contact"}),
                  "Guide kind mismatch")
        else:check(body["guide"] is None,"Unexpected guide")
        for value in body["candidates"]:verify_evidence(value)
        if body["answer"] is not None:verify_evidence(body["answer"])

    scenarios=[("fixture:qa","answered"),("fixture:doc","answered"),("fixture:screen","answered"),
               ("fixture:clarify","clarify"),("fixture:context","clarify"),
               ("fixture:none","no_answer"),("fixture@example.invalid","pii_warning")]
    for query,status in scenarios:
        code,body=request({"query":query,"allowed_doc_ids":["DOC-STUB"],"allowed_qa_keys":["QA-STUB"]})
        check(code==200 and body.get("status")==status,"Fixture status mismatch")
        verify_common(body)
        check(body["masked_query"]==("[\uac1c\uc778\uc815\ubcf4]" if status=="pii_warning" else query),
              "masked_query mismatch")
        check(body["context_used"]==(query=="fixture:context"),"Context fixture mismatch")
        if status=="answered":
            kind={"fixture:qa":"QA","fixture:doc":"DOC","fixture:screen":"SCREEN"}[query]
            check(isinstance(body["answer"],dict) and body["answer"]["type"]==kind,"Answer type mismatch")
        else:check(body["answer"] is None,"Non-answered fixture has an answer")
        if status=="clarify":check(bool(body["candidates"]),"Clarification evidence missing")
    for query in ("fixture:qa","fixture:doc"):
        code,denied=request({"query":query})
        check(code==200 and denied.get("status")=="no_answer","Empty allow-list must fail closed")
    code,screen=request({"query":"fixture:screen"})
    check(code==200 and screen.get("status")=="answered","SCREEN is independent of document allow lists")
    # Selection is a notification, not a second lookup; no answer object is returned.
    code,selected=request({"query":"fixture:clarify","candidate_selected":True})
    verify_common(selected)
    check(code==200 and selected["status"]=="answered" and selected["answer"] is None
          and selected["confidence"] is None and selected["candidates"]==[] and selected["intents"]==[],
          "Candidate selection notification mismatch")
    code,invalid_flags=request({"query":"fixture:none","none_selected":True,"candidate_selected":True})
    check(code==400 and invalid_flags.get("code")=="VALIDATION_ERROR","Selection flags must be exclusive")
    code,legacy=request({"query":"fixture:qa","intent":"ignored-old-field","allowed_qa_keys":["QA-STUB"]})
    check(code==200 and legacy.get("status")=="answered","Legacy intent must be ignored")
    for invalid_query in ("", "   ", "\n\t", "x" * 501):
        code, invalid = request({"query": invalid_query})
        check(code == 400 and invalid.get("code") == "VALIDATION_ERROR" and
              isinstance(invalid.get("fieldErrors"), list), "Error contract mismatch")
        check(set(invalid) == {"code", "message", "fieldErrors"}, "Unexpected error fields")
        check(invalid["message"] == "입력값을 확인해 주세요." and
              invalid["fieldErrors"] == [{"field":"query", "message":"질문은 공백이 아닌 1자 이상 500자 이하여야 합니다."}],
              "Query validation message mismatch")
    return {"spring_client": "NOT_TESTED", "real_models": "NOT_TESTED"}


def main():
    try:
        endpoint = os.environ.get("NLP_BASE_URL", "")
        check(endpoint == "http://nlp:8000", "Expected only the isolated internal endpoint")
        run(endpoint, os.environ.get("NLP_SERVICE_TOKEN", ""))
    except ProbeError as exc:
        print("FAIL:", str(exc), file=sys.stderr)
        return 1
    except Exception:
        print("FAIL: fixture DNS/HTTP/JSON check failed; inspect only isolated test resources",
              file=sys.stderr)
        return 1
    print("PASS: isolated HTTP fixture contract; real Spring and models NOT tested")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
