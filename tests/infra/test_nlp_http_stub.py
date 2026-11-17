"""Real loopback HTTP tests of a deterministic fixture; not real NLP/Spring."""
import contextlib
import io
import json
from pathlib import Path
import secrets
import sys
import threading
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parent))
import nlp_http_stub as stub


class StubTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.token = secrets.token_urlsafe(24)
        cls.server = stub.make_server(cls.token)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = "http://127.0.0.1:" + str(cls.server.server_port)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=5)

    def request(self, payload=None, token=True, path="/v1/ask", raw=None):
        headers = {"Content-Type": "application/json"}
        if token is not False:
            headers["X-Service-Token"] = self.token if token is True else token
        data = raw if raw is not None else (json.dumps(payload).encode() if payload is not None else None)
        req = urllib.request.Request(self.base + path, data=data, headers=headers)
        # Ignore host proxy configuration: traffic must remain loopback.
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            response = opener.open(req, timeout=3)
        except urllib.error.HTTPError as exc:
            response = exc
        with response:
            return response.status, json.load(response)

    def ask(self, query, **kw):
        return self.request(dict(query=query, **kw))

    def test_health_without_token(self):
        code, body = self.request(token=False, path="/health")
        self.assertEqual(code, 200)
        self.assertEqual(body["config_fingerprint"], "infra-stub-not-a-model")

    def test_missing_and_invalid_token(self):
        for token in (False, "invalid-placeholder", ""):
            code, body = self.request({"query": "fixture:qa"}, token=token)
            self.assertEqual(code, 401)
            self.assertEqual(body["code"], "NLP_UNAUTHORIZED")
            self.assertEqual(body["fieldErrors"], [])

    def test_empty_token_refuses_start(self):
        with self.assertRaises(ValueError):
            stub.make_server("")

    def test_all_four_statuses_and_masked_query(self):
        cases = (("fixture:qa", "answered"), ("fixture:clarify", "clarify"),
                 ("fixture:none", "no_answer"), (stub.PII_QUERY, "pii_warning"))
        for query, status in cases:
            with self.subTest(status=status):
                code, body = self.ask(query, allowed_qa_keys=["QA-STUB"])
                self.assertEqual(code, 200)
                self.assertEqual(body["status"], status)
                self.assertEqual(set(body), stub.RESPONSE_FIELDS)
                self.assertEqual(body["masked_query"], stub.MASK if status == "pii_warning" else query)
                if status == "answered":
                    self.assertIsInstance(body["answer"], dict)
                else:
                    self.assertIsNone(body["answer"])
                if status == "clarify":
                    self.assertGreaterEqual(len(body["candidates"]), 1)
                self.assertNotIn("matched_question", body)  # Proposal, not required contract.

    def test_qa_doc_screen_shapes(self):
        for scenario, kind in (("qa", "QA"), ("doc", "DOC"), ("screen", "SCREEN")):
            code, body = self.ask("fixture:" + scenario, allowed_doc_ids=["DOC-STUB"],
                                  allowed_qa_keys=["QA-STUB"])
            self.assertEqual(code, 200)
            self.assertEqual(body["answer"]["type"], kind)
        answer = self.ask("fixture:doc", allowed_doc_ids=["DOC-STUB"])[1]["answer"]
        self.assertEqual(set(answer),stub.EVIDENCE_FIELDS)
        self.assertIsInstance(answer["quote"],str)
        self.assertIsInstance(answer["doc_title"],str)
        self.assertIsInstance(answer["page"],int)
        self.assertIsNone(answer["text"])
        self.assertNotIn("passages",answer)
        qa=self.ask("fixture:qa",allowed_doc_ids=["DOC-STUB"],allowed_qa_keys=["QA-STUB"])[1]["answer"]
        self.assertEqual(set(qa),stub.EVIDENCE_FIELDS)
        self.assertIsNotNone(qa["doc_id"]);self.assertIsNotNone(qa["quote"])
        no_doc=self.ask("fixture:qa",allowed_qa_keys=["QA-STUB"])[1]["answer"]
        self.assertIsNone(no_doc["doc_id"]);self.assertIsNone(no_doc["quote"])

    def test_empty_allow_lists_are_not_all_allowed(self):
        for query in ("fixture:qa", "fixture:doc", "fixture:clarify"):
            code, body = self.ask(query)
            self.assertEqual(code, 200)
            self.assertEqual(body["status"], "no_answer")
            self.assertEqual(body["candidates"], [])

    def test_candidate_selected_is_notification_without_second_answer(self):
        initial=self.ask("fixture:clarify",allowed_qa_keys=["QA-STUB"])[1]
        self.assertEqual(set(initial["candidates"][0]),stub.EVIDENCE_FIELDS)
        code,body=self.ask("fixture:clarify",candidate_selected=True)
        self.assertEqual(code,200);self.assertEqual(body["status"],"answered")
        self.assertIsNone(body["answer"]);self.assertIsNone(body["confidence"])
        self.assertEqual(body["candidates"],[]);self.assertEqual(body["intents"],[])
        self.assertEqual(body["guide"]["kind"],"more")
        self.assertEqual(body["masked_query"],"fixture:clarify")
        code,body=self.ask("fixture:none",candidate_selected=True,none_selected=True)
        self.assertEqual(code,400);self.assertEqual(body["fieldErrors"][0]["field"],"candidate_selected")

    def test_guide_counts_and_selection_reset_without_recording_questions(self):
        cid="unit-conversation-"+secrets.token_hex(8)
        for kind in ("rephrase","contact"):
            self.assertEqual(self.ask("fixture:none",conversation_id=cid,none_selected=True)[1]["guide"]["kind"],kind)
        self.ask("fixture:none",conversation_id=cid,candidate_selected=True)
        self.assertEqual(self.ask("fixture:none",conversation_id=cid)[1]["guide"]["kind"],"rephrase")
        for _ in range(2):self.assertEqual(self.ask("fixture:none")[1]["guide"]["kind"],"rephrase")

    def test_screen_permission_and_context_response_fields(self):
        self.assertEqual(self.ask("fixture:screen")[1]["status"],"answered")
        code,body=self.ask("fixture:context",allowed_qa_keys=["QA-STUB"])
        self.assertEqual(code,200);self.assertTrue(body["context_used"])
        self.assertEqual(body["status"],"clarify");self.assertIsNone(body["guide"])
        self.assertEqual(set(body["candidates"][0]),stub.EVIDENCE_FIELDS)
        self.assertEqual(self.ask("fixture:qa",intent="ignored",allowed_qa_keys=["QA-STUB"])[1]["status"],"answered")

    def test_validation_and_malformed_requests(self):
        for payload, code, field in (
            ({"query": ""}, "VALIDATION_ERROR", "query"),
            ({"query": "x" * 501}, "VALIDATION_ERROR", "query"),
            ({"query": "fixture:qa", "allowed_doc_ids": "not-a-list"}, "VALIDATION_ERROR", "allowed_doc_ids"),
            ({"query": "fixture:qa", "conversation_id": ""}, "VALIDATION_ERROR", "conversation_id"),
            ({"query": "fixture:qa", "none_selected": []}, "VALIDATION_ERROR", "none_selected"),
        ):
            status, body = self.request(payload)
            self.assertEqual(status, 400)
            self.assertEqual(body["code"], code)
            self.assertEqual(body["fieldErrors"][0]["field"], field)
            self.assertEqual(set(body), {"code", "message", "fieldErrors"})
        self.assertEqual(self.request(raw=b"{bad-json")[0], 400)

    def test_query_validation_matches_latest_contract(self):
        import ast
        tree=ast.parse((Path(__file__).resolve().parents[2]/"nlp/app/main.py").read_text(encoding="utf-8"))
        messages=next(ast.literal_eval(node.value) for node in tree.body
                      if isinstance(node,ast.Assign) and any(isinstance(t,ast.Name) and t.id=="FIELD_MESSAGES" for t in node.targets))
        expected={"code":"VALIDATION_ERROR", "message":"입力값을 확인해 주세요.",
                  "fieldErrors":[{"field":"query", "message":messages["query"]}]}
        expected["message"]="입력값을 확인해 주세요."
        for query in ("", "   ", "\n\t", "\u3000", "x"*501):
            with self.subTest(query_length=len(query)):
                status,body=self.ask(query)
                self.assertEqual(status,400)
                self.assertEqual(body,expected)
        status,body=self.ask("fixture:qa",allowed_qa_keys=["QA-STUB"])
        self.assertEqual(status,200)
        self.assertEqual(body["status"],"answered")
        self.assertEqual(body["masked_query"],"fixture:qa")

    def test_errors_and_request_logs_do_not_echo_secrets_or_queries(self):
        out, err = io.StringIO(), io.StringIO()
        marker = "synthetic-private-value-" + "x" * 501
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            status, body = self.ask(marker)
            self.request({"query": marker}, token="wrong-private-token")
        captured = json.dumps(body) + out.getvalue() + err.getvalue()
        self.assertEqual(status, 400)
        for secret in (marker, self.token, "wrong-private-token"):
            self.assertNotIn(secret, captured)

    def test_unknown_route_is_authenticated_and_returns_error_shape(self):
        self.assertEqual(self.request(token=False, path="/docs")[0], 401)
        code, body = self.request(path="/unknown")
        self.assertEqual(code, 404)
        self.assertEqual(body["code"], "NOT_FOUND")


if __name__ == "__main__":
    unittest.main()
