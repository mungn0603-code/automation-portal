"""Bounded HTTP/1.1 body framing tests; loopback only, no Docker/DB/models."""
import contextlib
from email.message import Message
import http.client
import io
import json
from pathlib import Path
import secrets
import socket
import sys
import threading
import time
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import nlp_http_stub as stub


def chunks(*parts, extension=b'', trailer=b''):
    return b''.join(format(len(p), 'x').encode()+extension+b'\r\n'+p+b'\r\n'
                    for p in parts) + b'0\r\n'+trailer+b'\r\n'


class BodyReaderTests(unittest.TestCase):
    def handler(self, body, headers):
        h=Mock(); h.rfile=io.BytesIO(body);h.headers=Message()
        for key,value in headers:h.headers[key]=value
        h.connection.gettimeout.return_value=3
        h.close_connection=False
        return h

    def decode(self, body, headers=None, limit=32):
        h=self.handler(body, headers or [('Transfer-Encoding','chunked')])
        return stub.read_request_body(h,limit),h

    def rejected(self, body, headers=None, limit=32):
        h=self.handler(body, headers or [('Transfer-Encoding','chunked')])
        with self.assertRaises(stub.RequestBodyError):stub.read_request_body(h,limit)
        self.assertTrue(h.close_connection)
        self.assertEqual(h.connection.settimeout.call_args.args,(3,))

    def test_content_length_preserved_and_exact(self):
        data,h=self.decode(b'helloEXTRA',[('Content-Length','5')])
        self.assertEqual(data,b'hello');self.assertEqual(h.rfile.read(),b'EXTRA')

    def test_chunked_multiple_chunks_and_mixed_hex(self):
        self.assertEqual(self.decode(b'A\r\n0123456789\r\n2\r\nXY\r\n0\r\n\r\n')[0],b'0123456789XY')

    def test_extensions_and_trailers_not_merged_into_headers(self):
        data,h=self.decode(chunks(b'abc',extension=b';foo=bar; note="a b"',trailer=b'X-Test: fixture\r\n'))
        self.assertEqual(data,b'abc');self.assertIsNone(h.headers.get('X-Test'))

    def test_empty_bodies(self):
        self.assertEqual(self.decode(chunks())[0],b'')
        self.assertEqual(self.decode(b'',[('Content-Length','0')])[0],b'')

    def test_chunk_limit_exact(self):
        self.assertEqual(self.decode(chunks(b'x'*32))[0],b'x'*32)
        self.rejected(chunks(b'x'*33))
        self.rejected(chunks(b'x'*20,b'x'*13))

    def test_length_limit_and_truncation(self):
        for body,size in [(b'', '33'),(b'xx','3'),(b'','999999999999999999999')]:
            with self.subTest(size=size):self.rejected(body,[('Content-Length',size)])

    def test_invalid_chunk_sizes_and_extensions(self):
        for size in [b'G',b'-1',b'+1',b'0x1',b' 1',b'1 ',b'',b'1;bad extension',b'1;x="open']:
            with self.subTest(size=size):self.rejected(size+b'\r\nx\r\n0\r\n\r\n')

    def test_missing_crlf_and_truncated_body_or_terminal_chunk(self):
        for body in [b'1\nx\r\n0\r\n\r\n',b'1\r\nx\n0\r\n\r\n',b'3\r\nx',b'1\r\nx\r\n',b'0\r\n']:
            with self.subTest(body=body):self.rejected(body)

    def test_oversized_chunk_size_line(self):
        self.rejected(b'0'*stub.CHUNK_LINE_LIMIT+b'\r\n\r\n')

    def test_oversized_trailer(self):
        self.rejected(b'0\r\n'+b'X-T: '+b'x'*4000+b'\r\n'+b'Y-T: '+b'y'*4000+b'\r\nZ-T: '+b'z'*300+b'\r\n\r\n')

    def test_total_framing_limit(self):
        with patch.object(stub,'FRAMING_LIMIT',12):self.rejected(chunks(b'a',b'b',b'c',b'd'))

    def test_invalid_or_forbidden_trailers(self):
        for trailer in [b'broken\r\n',b' X-T: x\r\n',b'X-T: \x00\r\n',b'Content-Length: 0\r\n',b'Transfer-Encoding: chunked\r\n',b'X-Service-Token: secret\r\n',b'Content-Type: text/plain\r\n']:
            with self.subTest(trailer=trailer):self.rejected(chunks(b'x',trailer=trailer))

    def test_unsupported_and_duplicate_transfer_encodings(self):
        for headers in [[('Transfer-Encoding','gzip')],[('Transfer-Encoding','gzip, chunked')],[('Transfer-Encoding','chunked, chunked')],[('Transfer-Encoding','chunked'),('Transfer-Encoding','chunked')]]:
            with self.subTest(headers=headers):self.rejected(chunks(b'x'),headers)

    def test_content_length_transfer_encoding_ambiguity(self):
        self.rejected(chunks(b'x'),[('Content-Length','0'),('Transfer-Encoding','chunked')])

    def test_duplicate_and_invalid_content_length(self):
        for headers in [[('Content-Length','1'),('Content-Length','1')],[('Content-Length','1, 1')],[('Content-Length','-1')],[('Content-Length','+1')],[('Content-Length','1.0')],[('Content-Length','')]]:
            with self.subTest(headers=headers):self.rejected(b'x',headers)

    def test_missing_framing_rejected(self):
        h=self.handler(b'',[])
        with self.assertRaises(stub.RequestBodyError):stub.read_request_body(h,32)

    def test_deadline_exceeded_even_with_incoming_bytes(self):
        h=self.handler(chunks(b'x'),[('Transfer-Encoding','chunked')])
        with patch.object(stub.time,'monotonic',side_effect=[0,0,11]),self.assertRaises(stub.RequestBodyError):
            stub.read_request_body(h,32)
        self.assertTrue(h.close_connection)

    def test_read_timeout_has_safe_error_and_restores_socket(self):
        h=self.handler(b'',[('Transfer-Encoding','chunked')]);h.rfile=Mock();h.rfile.read1.side_effect=TimeoutError('secret-value')
        with self.assertRaises(stub.RequestBodyError) as caught:stub.read_request_body(h,32)
        self.assertNotIn('secret-value',str(caught.exception));self.assertTrue(h.close_connection)
        self.assertEqual(h.connection.settimeout.call_args.args,(3,))


class ChunkedHttpTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.token=secrets.token_urlsafe(24);cls.server=stub.make_server(cls.token)
        cls.thread=threading.Thread(target=cls.server.serve_forever,daemon=True);cls.thread.start()
    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown();cls.server.server_close();cls.thread.join(5)

    def request(self, body, *, path='/v1/ask', method='POST', headers=None, content_type='application/json', eof=True):
        lines=[f'{method} {path} HTTP/1.1','Host: localhost','X-Service-Token: '+self.token,'Content-Type: '+content_type]
        lines += headers if headers is not None else ['Transfer-Encoding: chunked']
        with socket.create_connection(self.server.server_address,timeout=3) as conn:
            conn.settimeout(3);conn.sendall(('\r\n'.join(lines)+'\r\n\r\n').encode()+body)
            if eof:conn.shutdown(socket.SHUT_WR)
            response=http.client.HTTPResponse(conn);response.begin();raw=response.read(65536)
            self.assertEqual(response.getheader('Content-Type'),'application/json')
            self.assertEqual(response.getheader('Connection'),'close')
            self.assertEqual(conn.recv(1),b'')
            return response.status,json.loads(raw)

    def test_content_length_json(self):
        payload=b'{"query":"fixture:screen"}'
        code,body=self.request(payload,headers=['Content-Length: '+str(len(payload))])
        self.assertEqual((code,body['status']),(200,'answered'))

    def test_chunked_json_multiple_chunks(self):
        code,body=self.request(chunks(b'{"query":',b'"fixture:',b'screen"}'))
        self.assertEqual((code,body['answer']['type']),(200,'SCREEN'))

    def test_chunk_extensions_trailers_and_unicode(self):
        raw=json.dumps({'query':'한글 질문'},ensure_ascii=False).encode()
        code,body=self.request(chunks(raw[:13],raw[13:],extension=b';part="fixture"',trailer=b'X-Trace: fixture\r\n'))
        self.assertEqual(code,200);self.assertEqual(body['masked_query'],'한글 질문')

    def test_chunked_put_knowledge_and_health_state(self):
        payload={'revision':7,'intents':[{'intent_key':'screen','name':'Fixture','target_type':'SCREEN','target':'/tasks'}],'examples':[{'intent_key':'screen','example':'fixture'}],'qa':[]}
        raw=json.dumps(payload).encode();code,body=self.request(chunks(raw[:10],raw[10:]),path='/v1/kb',method='PUT')
        self.assertEqual((code,body['revision']),(200,7))
        conn=http.client.HTTPConnection(*self.server.server_address,timeout=3);conn.request('GET','/health');res=conn.getresponse()
        self.assertEqual(json.loads(res.read())['kb_revision'],7);conn.close()

    def test_chunked_multipart_index_then_delete(self):
        boundary='chunked-fixture';raw=b''
        for name,data in [('doc_id',b'chunked-doc'),('title','한글 문서'.encode()),('file',stub.PDF_TEXT)]:
            extra='; filename="fixture.pdf"' if name=='file' else ''
            raw+=(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"{extra}\r\n\r\n').encode()+data+b'\r\n'
        raw+=(f'--{boundary}--\r\n').encode()
        code,body=self.request(chunks(raw[:40],raw[40:120],raw[120:]),path='/v1/index',content_type='multipart/form-data; boundary='+boundary)
        self.assertEqual((code,body['doc_id']),(200,'chunked-doc'))
        code,body=self.request(b'',path='/v1/index/chunked-doc',method='DELETE',headers=['Content-Length: 0'])
        self.assertEqual((code,body['deleted']),(200,True))

    def test_empty_and_invalid_json_keep_validation_contract(self):
        for raw in [chunks(),chunks(b'{bad'),chunks(b'\xff')]:
            with self.subTest(raw=raw):
                code,body=self.request(raw);self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))

    def test_malformed_http_closes_connection_and_next_request_works(self):
        for raw in [b'ZZ\r\n',b'1\r\nx!!0\r\n\r\n',b'4\r\nx',b'1\r\nx\r\n',b'0\r\nBroken\r\n\r\n',b'4001\r\n']:
            with self.subTest(raw=raw):
                code,body=self.request(raw);self.assertEqual((code,body['code']),(400,'VALIDATION_ERROR'))
        self.assertEqual(self.request(chunks(b'{"query":"fixture:screen"}'))[0],200)

    def test_ambiguous_or_unsupported_http_headers(self):
        for headers in [['Content-Length: 2','Transfer-Encoding: chunked'],['Transfer-Encoding: gzip'],['Content-Length: 2','Content-Length: 2']]:
            with self.subTest(headers=headers):self.assertEqual(self.request(chunks(b'{}'),headers=headers)[0],400)

    def test_partial_request_timeout_returns_error_without_hanging(self):
        start=time.monotonic()
        with patch.object(stub,'BODY_TIMEOUT',0.15):
            self.assertEqual(self.request(b'4\r\nx',eof=False)[0],400)
        self.assertLess(time.monotonic()-start,2)

    def test_request_body_and_token_are_not_logged(self):
        out=io.StringIO()
        with contextlib.redirect_stdout(out),contextlib.redirect_stderr(out):
            self.assertEqual(self.request(chunks(b'{"query":"private-fixture"}'))[0],200)
        self.assertNotIn(self.token,out.getvalue());self.assertNotIn('private-fixture',out.getvalue())


if __name__=='__main__':unittest.main()
