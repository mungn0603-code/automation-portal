"""Loopback contract fixture tests only: no models, Spring, Docker, DB or real PDFs."""
import ast
import copy
import json
from pathlib import Path
import secrets
import sys
import threading
import unittest
import urllib.error
import urllib.request
sys.path.insert(0,str(Path(__file__).resolve().parent))
import nlp_http_stub as stub
ROOT=Path(__file__).resolve().parents[2]

class ManagementTests(unittest.TestCase):
    def setUp(self):
        self.token=secrets.token_urlsafe(24)
        self.server=stub.make_server(self.token)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.base='http://127.0.0.1:'+str(self.server.server_port)
        self.opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.thread.join(5)
    def request(self,method,path,payload=None,token=True,raw=None,content_type='application/json'):
        headers={'Content-Type':content_type}
        if token is not False:headers['X-Service-Token']=self.token if token is True else token
        data=raw if raw is not None else json.dumps(payload).encode() if payload is not None else None
        req=urllib.request.Request(self.base+path,data=data,headers=headers,method=method)
        try:res=self.opener.open(req,timeout=3)
        except urllib.error.HTTPError as exc:res=exc
        with res:
            self.assertEqual(res.headers.get_content_type(),'application/json')
            return res.status,json.load(res)
    def kb(self,revision=1):
        return dict(revision=revision,intents=[dict(intent_key='i',name='Fixture',target_type='QA',target='q')],
            examples=[dict(intent_key='i',example='Fixture example')],qa=[dict(qa_key='q',question='Fixture question',answer='Fixture answer')])
    def upload(self,content=stub.PDF_TEXT,omit=None,token=True):
        boundary='infra-contract-boundary'
        data=b''
        for name,value in [('doc_id',b'17'),('title',b'Fixture document'),('file',content)]:
            if name==omit:continue
            disposition='; filename="fixture.pdf"' if name=='file' else ''
            data+=(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"{disposition}\r\n\r\n').encode()+value+b'\r\n'
        data+=f'--{boundary}--\r\n'.encode()
        return self.request('POST','/v1/index',token=token,raw=data,content_type='multipart/form-data; boundary='+boundary)
    def test_public_health_revision_before_and_after_knowledge(self):
        self.assertIsNone(self.request('GET','/health',token=False)[1]['kb_revision'])
        code,body=self.request('PUT','/v1/kb',self.kb(3));self.assertEqual(code,200)
        self.assertEqual(set(body),{'revision','intents','qa','config_fingerprint'})
        self.assertEqual((body['revision'],body['intents'],body['qa']),(3,1,1))
        health=self.request('GET','/health',token=False)[1]
        self.assertEqual(health['kb_revision'],3);self.assertEqual(health['config_fingerprint'],body['config_fingerprint'])
    def test_all_management_methods_require_service_token(self):
        for token in (False,'wrong'):
            for method,path in [('PUT','/v1/kb'),('POST','/v1/index'),('DELETE','/v1/index/17')]:
                code,body=self.request(method,path,self.kb(),token=token)
                self.assertEqual((code,body['code']),(401,'NLP_UNAUTHORIZED'))
                self.assertEqual(body,stub.management_error('NLP_UNAUTHORIZED'))
    def test_same_revision_idempotent_and_stale_non_retryable(self):
        _,first=self.request('PUT','/v1/kb',self.kb(2))
        changed=self.kb(2);changed['intents'][0]['target']='missing'
        self.assertEqual(self.request('PUT','/v1/kb',changed),(200,first))
        code,body=self.request('PUT','/v1/kb',self.kb(1))
        self.assertEqual((code,body['code']),(409,'STALE_REVISION'))
        self.assertEqual(body['fieldErrors'][0]['field'],'revision')
        self.assertEqual(self.request('GET','/health')[1]['kb_revision'],2)
    def test_shape_and_reference_failures_do_not_change_revision(self):
        cases=[None,{},dict(self.kb(),revision=0),dict(self.kb(),intents=[]),dict(self.kb(),examples=[])]
        bad=self.kb();bad['examples'][0]['intent_key']='missing';cases.append(bad)
        bad=self.kb();bad['intents'][0]['target']='missing';cases.append(bad)
        bad=self.kb();bad['intents']*=2;cases.append(bad)
        bad=self.kb();bad['qa']*=2;cases.append(bad)
        bad=self.kb();bad['intents'][0]['target_type']='OTHER';cases.append(bad)
        for payload in cases:
            code,body=self.request('PUT','/v1/kb',payload)
            self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))
            self.assertTrue(body['fieldErrors'])
            self.assertIsNone(self.request('GET','/health')[1]['kb_revision'])
    def test_empty_qa_and_doc_screen_targets_are_valid(self):
        for revision,kind in enumerate(('DOC','SCREEN'),1):
            payload=self.kb(revision);payload['qa']=[];payload['intents'][0].update(target_type=kind,target='17' if kind=='DOC' else '/tasks')
            code,body=self.request('PUT','/v1/kb',payload)
            self.assertEqual((code,body['qa']),(200,0))
    def test_malformed_json_and_wrong_content_type(self):
        for raw,ctype in [(b'{','application/json'),(b'{}','text/plain')]:
            code,body=self.request('PUT','/v1/kb',raw=raw,content_type=ctype)
            self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))
    def test_retryable_build_failure_preserves_prior_revision_then_retry(self):
        state=stub.ManagementState();self.assertEqual(state.knowledge(self.kb())[0],200)
        state.kb_build_failures=1
        code,body=state.knowledge(self.kb(2))
        self.assertEqual((code,body['code']),(500,'KB_BUILD_FAILED'));self.assertEqual(state.revision,1)
        self.assertEqual(state.knowledge(self.kb(2))[0],200);self.assertEqual(state.revision,2)
    def test_retryable_failure_over_http(self):
        self.server.shutdown();self.server.server_close();self.thread.join(5)
        self.server=stub.make_server(self.token,kb_build_failures=1)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.base='http://127.0.0.1:'+str(self.server.server_port)
        code,body=self.request('PUT','/v1/kb',self.kb())
        self.assertEqual((code,body['code']),(500,'KB_BUILD_FAILED'))
        self.assertIsNone(self.request('GET','/health')[1]['kb_revision'])
        self.assertEqual(self.request('PUT','/v1/kb',self.kb())[0],200)
    def test_multipart_index_delete_and_missing_document(self):
        self.assertEqual(self.upload(),(200,dict(doc_id='17',pages=1,chunks=1)))
        self.assertEqual(self.request('DELETE','/v1/index/17'),(200,dict(doc_id='17',deleted=True)))
        code,body=self.request('DELETE','/v1/index/17')
        self.assertEqual((code,body['code']),(404,'NOT_FOUND'));self.assertEqual(body['fieldErrors'],[])
    def test_invalid_and_no_text_files_and_missing_parts(self):
        for content,expected in [(b'not-pdf','INVALID_FILE'),(stub.PDF_NO_TEXT,'NO_TEXT')]:
            code,body=self.upload(content);self.assertEqual((code,body['code']),(422,expected))
            self.assertEqual(body,stub.management_error(expected,'file',field_message='PDF 아님' if expected=='INVALID_FILE' else '텍스트 없음'))
        for field in ('doc_id','title','file'):
            code,body=self.upload(omit=field);self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))
    def test_malformed_multipart_is_not_success(self):
        for raw,content_type in [(b'bad','multipart/form-data'),(b'{}','application/json')]:
            code,body=self.request('POST','/v1/index',raw=raw,content_type=content_type)
            self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))

    def test_failed_reindex_keeps_existing_fixture_index(self):
        self.assertEqual(self.upload()[0],200);self.assertEqual(self.upload(b'bad')[0],422)
        self.assertEqual(self.request('DELETE','/v1/index/17')[0],200)
    def test_unknown_management_paths_are_not_successful(self):
        for method,path in [('PUT','/v1/unknown'),('POST','/v1/unknown'),('DELETE','/v1/index/')]:
            code,body=self.request(method,path,self.kb());self.assertEqual((code,body['code']),(404,'NOT_FOUND'))
    def test_latest_app_and_spring_contract_fields_are_present(self):
        tree=ast.parse((ROOT/'nlp/app/main.py').read_text(encoding='utf-8'))
        classes={n.name:{x.target.id for x in n.body if isinstance(x,ast.AnnAssign) and isinstance(x.target,ast.Name)} for n in ast.walk(tree) if isinstance(n,ast.ClassDef)}
        self.assertEqual(classes['KbRequest'],{'revision','intents','examples','qa'})
        self.assertEqual(classes['KbIntent'],{'intent_key','name','business','target_type','target'})
        for path in ('/v1/kb','/v1/index','/v1/index/{doc_id}'):
            self.assertIn(path,(ROOT/'nlp/app/main.py').read_text(encoding='utf-8'))
        java='\n'.join(p.read_text(encoding='utf-8') for p in (ROOT/'apps/api/src/main/java').rglob('*Client.java'))
        for marker in ('/v1/kb','/v1/index'):
            self.assertIn(marker,java)
    def test_fixture_retains_no_pdf_or_kb_payload(self):
        state=stub.ManagementState();state.knowledge(self.kb())
        self.assertEqual(set(vars(state)),{'lock','revision','counts','documents','kb_build_failures'})

if __name__=='__main__':unittest.main()
