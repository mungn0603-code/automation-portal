"""Model-free ask/knowledge/index HTTP contracts for main 1c73d0e; not NLP/Spring."""
import argparse
from email import policy
from email.parser import BytesParser
from urllib.parse import unquote
import json
import os
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MASK = "[\uac1c\uc778\uc815\ubcf4]"
PII_QUERY = "fixture@example.invalid"
GUIDES = {"more": "\uc790\uc138\ud55c \ub0b4\uc6a9\uc740 \ub2f4\ub2f9\uc790\uc5d0\uac8c \ubb38\uc758\ud574 \uc8fc\uc138\uc694.", "rephrase": "\ucc3e\uc73c\uc2dc\ub294 \ub2f5\uc744 \ucc3e\uc9c0 \ubabb\ud588\uc5b4\uc694. \ub2e4\uc2dc \ub9d0\uc500\ud574 \uc8fc\uc138\uc694.", "contact": "\ub2f5\uc744 \ucc3e\uc9c0 \ubabb\ud588\uc5b4\uc694. \ub2f4\ub2f9\uc790\uc5d0\uac8c \ubb38\uc758\ud574 \uc8fc\uc138\uc694."}
EVIDENCE_FIELDS = {"type", "label", "text", "doc_title", "page", "quote", "doc_id",
                   "path", "qa_key", "intent", "score"}
RESPONSE_FIELDS = {"status", "intent", "confidence", "answer", "candidates", "intents",
                   "masked_query", "context_used", "guide"}


def evidence(kind, score=0.9):
    value = dict.fromkeys(EVIDENCE_FIELDS)
    value.update(type=kind, label="Fixture only", score=score)
    if kind == "QA":
        value.update(text="Fixture answer", doc_title="Fixture document", page=1,
                     quote="Fixture quote", doc_id="DOC-STUB", qa_key="QA-STUB", intent="fixture_qa")
    elif kind == "DOC":
        value.update(doc_title="Fixture document", page=1, quote="Fixture quote", doc_id="DOC-STUB")
    else:
        value.update(path="/my-tasks", intent="fixture_screen")
    return value


class FixtureState:
    """Only miss counts/timestamps, no raw questions. Not NLP context inference."""
    def __init__(self):
        self.misses = {}
        self.lock = threading.Lock()

    def guide(self, conversation_id, status):
        if status not in ("answered", "no_answer"):
            return None
        now = time.monotonic()
        with self.lock:
            for key in [k for k, (_, stamp) in self.misses.items() if now-stamp > 1800]:
                del self.misses[key]
            if status == "answered":
                self.misses.pop(conversation_id, None)
                kind = "more"
            else:
                count = self.misses.get(conversation_id, (0,0))[0]+1 if conversation_id else 1
                if conversation_id:self.misses[conversation_id] = (count, now)
                kind = "rephrase" if count == 1 else "contact"
        return {"kind":kind, "text":GUIDES[kind]}


def error(code, field=None):
    return {"code":code, "message":"Fixture request rejected",
            "fieldErrors":[] if field is None else [{"field":field, "message":"Invalid field"}]}


def reply(payload, state=None):
    """Documented JSON types only, not a replica of Pydantic coercion/retrieval."""
    if not isinstance(payload, dict):return 400, error("VALIDATION_ERROR", "body")
    query = payload.get("query")
    if not isinstance(query,str) or not 1 <= len(query) <= 500 or not query.strip():
        # Match the NLP query validation contract; never echo rejected input.
        return 400, {"code":"VALIDATION_ERROR", "message":"입력값을 확인해 주세요.",
                     "fieldErrors":[{"field":"query", "message":"질문은 공백이 아닌 1자 이상 500자 이하여야 합니다."}]}
    for field in ("allowed_doc_ids","allowed_qa_keys"):
        value=payload.get(field,[])
        if not isinstance(value,list) or any(not isinstance(x,str) for x in value):
            return 400, error("VALIDATION_ERROR",field)
    cid=payload.get("conversation_id")
    if cid is not None and (not isinstance(cid,str) or not 1 <= len(cid) <= 100):
        return 400, error("VALIDATION_ERROR","conversation_id")
    for field in ("none_selected","candidate_selected"):
        if not isinstance(payload.get(field,False),bool):return 400,error("VALIDATION_ERROR",field)
    none=payload.get("none_selected",False);selected=payload.get("candidate_selected",False)
    if none and selected:return 400,error("VALIDATION_ERROR","candidate_selected")
    result={"status":"no_answer","intent":None,"confidence":None,"answer":None,
            "candidates":[],"intents":[],"masked_query":MASK if query==PII_QUERY else query,
            "context_used":False}
    if selected:
        result["status"]="answered"  # Notification only; answer stays null, no second retrieval.
    elif none:
        pass
    elif query==PII_QUERY:
        result["status"]="pii_warning"
    else:
        kind={"fixture:qa":"QA","fixture:doc":"DOC","fixture:screen":"SCREEN",
              "fixture:clarify":"QA","fixture:context":"QA"}.get(query)
        permitted=(kind=="SCREEN" or kind=="QA" and "QA-STUB" in payload.get("allowed_qa_keys",[])
                   or kind=="DOC" and "DOC-STUB" in payload.get("allowed_doc_ids",[]))
        if permitted:
            clarify=query in ("fixture:clarify","fixture:context")
            value=evidence(kind,0.5 if clarify else 0.9)
            if kind=="QA" and "DOC-STUB" not in payload.get("allowed_doc_ids",[]):
                value.update(doc_id=None,quote=None)
            result["confidence"]=value["score"]
            if value["intent"]:
                result["intents"]=[{"intent":value["intent"],"name":"Fixture intent","confidence":0.9}]
            if clarify:
                result.update(status="clarify",candidates=[value],context_used=query=="fixture:context")
            else:
                result.update(status="answered",intent=value["intent"],answer=value)
    result["guide"]=(state or FixtureState()).guide(cid,result["status"])
    return 200,result


FINGERPRINT = "infra-stub-not-a-model"
# Deliberately synthetic multipart fixtures, not a PDF parser/model substitute.
PDF_TEXT = b"%PDF-infra-text"
PDF_NO_TEXT = b"%PDF-infra-no-text"


def management_error(code, field=None, message=None, field_message=None):
    messages = {"NLP_UNAUTHORIZED":"서비스 토큰이 올바르지 않습니다.",
        "NOT_FOUND":"대상을 찾을 수 없습니다.", "VALIDATION_ERROR":"입력값을 확인해 주세요.",
        "STALE_REVISION":"이미 더 새로운 지식이 반영되어 있습니다.",
        "KB_BUILD_FAILED":"지식을 반영하지 못했습니다. 이전 지식으로 답합니다.",
        "INVALID_FILE":"PDF 파일을 읽을 수 없습니다.", "NO_TEXT":"문서에서 텍스트를 찾을 수 없습니다."}
    return {"code":code,"message":message or messages[code],
            "fieldErrors":[] if field is None else [{"field":field,"message":field_message or "Invalid field"}]}


def kb_shape(payload):
    """Strict documented JSON types, not Pydantic's implicit type coercion."""
    if not isinstance(payload,dict):return "body"
    if type(payload.get('revision')) is not int or payload['revision']<1:return 'revision'
    for group,required,optional in (
        ('intents',{'intent_key':True,'name':False,'target_type':True,'target':False},{'business':str}),
        ('examples',{'intent_key':False,'example':True},{}),
        ('qa',{'qa_key':True,'question':True,'answer':False},{'business':str,'source_doc':str,'source_page':int})):
        values=payload.get(group,[])
        if not isinstance(values,list) or (group!='qa' and not values):return group
        for row in values:
            if not isinstance(row,dict):return group
            if any(not isinstance(row.get(k),str) or (nonempty and not row[k]) for k,nonempty in required.items()):return group
            if group=='intents' and row['target_type'] not in ('QA','DOC','SCREEN'):return group
            for key,kind in optional.items():
                if key in row and not (key=='source_page' and row[key] is None) and type(row[key]) is not kind:return group
    return None


class ManagementState:
    """Ephemeral IDs/counts only; no PDFs, KB contents, raw questions or tokens retained."""
    def __init__(self,kb_build_failures=0):
        self.lock=threading.Lock()
        self.revision=None
        self.counts={'intents':0,'qa':0}
        self.documents=set()
        # Trusted test-driver fault injection only: never an HTTP header/route.
        self.kb_build_failures=kb_build_failures

    def knowledge(self,payload):
        field=kb_shape(payload)
        if field:return 400,management_error('VALIDATION_ERROR',field)
        with self.lock:
            revision=payload['revision']
            if self.revision is not None and revision<self.revision:
                return 409,management_error('STALE_REVISION','revision',field_message=f'현재 판은 {self.revision}입니다')
            if revision!=self.revision:
                intents=payload['intents'];examples=payload['examples'];qa=payload.get('qa',[])
                keys=[i['intent_key'] for i in intents];qkeys=[q['qa_key'] for q in qa]
                bad=(len(set(keys))!=len(keys) or len(set(qkeys))!=len(qkeys)
                     or any(e['intent_key'] not in keys for e in examples)
                     or any(i['target_type']=='QA' and i['target'] not in qkeys for i in intents)
                     or (qa and not any(i['target_type']=='QA' for i in intents)))
                if bad:return 400,management_error('VALIDATION_ERROR','intents')
                if self.kb_build_failures:
                    self.kb_build_failures-=1
                    return 500,management_error('KB_BUILD_FAILED')
                self.revision=revision
                self.counts={'intents':len(intents),'qa':len(qa)}
            return 200,dict(revision=self.revision,**self.counts,config_fingerprint=FINGERPRINT)



# Test-server limits: decoded body limits remain endpoint-specific (16KiB/1MiB/11MiB).
# Framing/trailers are separately bounded; no request bodies/headers are logged.
BODY_TIMEOUT = 5
BODY_DEADLINE = 10
CHUNK_LINE_LIMIT = 4096
TRAILER_LIMIT = 8192
FRAMING_LIMIT = 65536
_TOKEN = rb"[!#$%&'*+.^_`|~0-9A-Za-z-]+"
_EXTENSION = re.compile(rb'(?:;[ \t]*' + _TOKEN +
    rb'(?:[ \t]*=[ \t]*(?:' + _TOKEN + rb'|"(?:[\x20-\x21\x23-\x5b\x5d-\x7e]|\\[\x20-\x7e])*"))?[ \t]*)*')


class RequestBodyError(ValueError):
    """Invalid/ambiguous HTTP framing; never echo rejected bytes or credentials."""


def read_request_body(handler, limit):
    """Decode a bounded Content-Length or chunked body, independently of JSON/multipart.

    Reject CL+TE, duplicate lengths/encodings and unsupported codings. Trailer
    fields are validated but never merged into request headers. Deadline checks
    occur between bounded reads, including slow-dripped framing bytes.
    """
    if type(limit) is not int or limit <= 0:
        raise ValueError('Invalid body limit')
    deadline = time.monotonic() + BODY_DEADLINE
    previous_timeout = handler.connection.gettimeout()
    framing = 0

    def read_some(size):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RequestBodyError('Request body timeout')
        handler.connection.settimeout(min(BODY_TIMEOUT, remaining))
        data = handler.rfile.read1(size)
        if not data:
            raise RequestBodyError('Incomplete request body')
        return data

    def exact(size):
        result = bytearray()
        while len(result) < size:
            result.extend(read_some(min(65536, size - len(result))))
        return bytes(result)

    def line(bound):
        nonlocal framing
        result = bytearray()
        while not result.endswith(b'\r\n'):
            result.extend(read_some(1))
            framing += 1
            if len(result) > bound or framing > FRAMING_LIMIT:
                raise RequestBodyError('Request framing limit exceeded')
            if result[-1:] == b'\n' and not result.endswith(b'\r\n'):
                raise RequestBodyError('Invalid request line ending')
        return bytes(result[:-2])

    try:
        encodings = handler.headers.get_all('Transfer-Encoding', [])
        lengths = handler.headers.get_all('Content-Length', [])
        if encodings and lengths:
            raise RequestBodyError('Ambiguous request framing')
        if encodings:
            if len(encodings) != 1 or encodings[0].strip().lower() != 'chunked':
                raise RequestBodyError('Unsupported transfer encoding')
            body = bytearray()
            while True:
                chunk_line = line(CHUNK_LINE_LIMIT)
                size_text, sep, extensions = chunk_line.partition(b';')
                if not re.fullmatch(rb'[0-9A-Fa-f]+', size_text) or (
                        sep and not _EXTENSION.fullmatch(sep + extensions)):
                    raise RequestBodyError('Invalid chunk size or extension')
                # Bound integer conversion as well as allocation, even with zero padding.
                significant = size_text.lstrip(b'0') or b'0'
                if len(significant) > len(format(limit, 'x')):
                    raise RequestBodyError('Request body limit exceeded')
                size = int(significant, 16)
                if size > limit - len(body):
                    raise RequestBodyError('Request body limit exceeded')
                if size == 0:
                    trailer_bytes = 0
                    while True:
                        trailer = line(min(CHUNK_LINE_LIMIT, TRAILER_LIMIT - trailer_bytes))
                        trailer_bytes += len(trailer) + 2
                        if trailer_bytes > TRAILER_LIMIT:
                            raise RequestBodyError('Trailer limit exceeded')
                        if not trailer:
                            return bytes(body)
                        name, colon, value = trailer.partition(b':')
                        if not colon or not re.fullmatch(_TOKEN, name) or any(
                                char < 32 and char != 9 or char == 127 for char in value):
                            raise RequestBodyError('Invalid trailer')
                        if name.lower() in (b'content-length', b'transfer-encoding', b'host',
                                b'authorization', b'x-service-token', b'content-type', b'trailer'):
                            raise RequestBodyError('Forbidden trailer')
                body.extend(exact(size))
                if exact(2) != b'\r\n':
                    raise RequestBodyError('Invalid chunk terminator')
        if len(lengths) != 1 or not re.fullmatch(r'[0-9]+', lengths[0]):
            raise RequestBodyError('Invalid body length')
        significant = lengths[0].lstrip('0') or '0'
        if len(significant) > len(str(limit)) or int(significant) > limit:
            raise RequestBodyError('Request body limit exceeded')
        return exact(int(significant))
    except (ValueError, OSError) as exc:
        handler.close_connection = True
        if isinstance(exc, RequestBodyError):
            raise
        raise RequestBodyError('Invalid or incomplete request body') from None
    finally:
        handler.connection.settimeout(previous_timeout)


def make_server(token, host="127.0.0.1", port=0, *, kb_build_failures=0):
    if not token:
        raise ValueError("NLP_SERVICE_TOKEN is required")
    if type(kb_build_failures) is not int or kb_build_failures<0:
        raise ValueError("Invalid trusted fixture failure count")
    state=FixtureState()
    management=ManagementState(kb_build_failures)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            pass  # Do not retain query, headers, token or error request bodies.

        def send_json(self, status, body):
            data=json.dumps(body).encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type','application/json')
            self.send_header('Content-Length',str(len(data)))
            if self.close_connection:
                self.send_header('Connection','close')
            self.end_headers()
            self.wfile.write(data)

        def authorized(self):
            if secrets.compare_digest(self.headers.get('X-Service-Token',''),token):return True
            self.send_json(401,management_error('NLP_UNAUTHORIZED'))
            return False

        # Bound idle reads, including request headers, on this test-only server.
        timeout = BODY_TIMEOUT

        def read_body(self,limit):
            return read_request_body(self, limit)

        def do_GET(self):
            if self.path=='/health':
                with management.lock:revision=management.revision
                self.send_json(200,dict(status='ok',config_fingerprint=FINGERPRINT,kb_revision=revision))
            elif self.authorized():self.send_json(404,management_error('NOT_FOUND'))

        def do_PUT(self):
            if not self.authorized():return
            if self.path!='/v1/kb':
                self.send_json(404,management_error('NOT_FOUND'));return
            try:
                if self.headers.get_content_type()!='application/json':raise ValueError('Expected JSON')
                payload=json.loads(self.read_body(1024*1024))
            except (ValueError,UnicodeDecodeError):
                self.send_json(400,management_error('VALIDATION_ERROR','body'));return
            self.send_json(*management.knowledge(payload))

        def index(self):
            try:
                if self.headers.get_content_type()!='multipart/form-data':raise ValueError('Expected multipart')
                raw=self.read_body(11*1024*1024)
                prefix=('Content-Type: '+self.headers['Content-Type']+'\r\nMIME-Version: 1.0\r\n\r\n').encode()
                message=BytesParser(policy=policy.default).parsebytes(prefix+raw)
                if not message.is_multipart() or message.defects:raise ValueError('Invalid multipart')
                parts={}
                for part in message.iter_parts():
                    name=part.get_param('name',header='content-disposition')
                    if name in parts:raise ValueError('Duplicate field')
                    parts[name]=(part,part.get_payload(decode=True))
                if not {'doc_id','title','file'}<=set(parts):raise ValueError('Missing multipart field')
                if any(not isinstance(parts[k][1],bytes) for k in ('doc_id','title','file')):
                    raise ValueError('Invalid multipart payload')
                if any(parts[k][0].get_filename() is not None for k in ('doc_id','title')):
                    raise ValueError('Expected form text')
                doc_id=parts['doc_id'][1].decode('utf-8');parts['title'][1].decode('utf-8')
                if parts['file'][0].get_filename() is None:raise ValueError('Expected upload')
            except (ValueError,TypeError,UnicodeDecodeError):
                self.send_json(400,management_error('VALIDATION_ERROR','body'));return
            content=parts['file'][1]
            if content==PDF_NO_TEXT:
                self.send_json(422,management_error('NO_TEXT','file',field_message='텍스트 없음'));return
            if content!=PDF_TEXT:
                self.send_json(422,management_error('INVALID_FILE','file',field_message='PDF 아님'));return
            with management.lock:management.documents.add(doc_id)
            self.send_json(200,dict(doc_id=doc_id,pages=1,chunks=1))

        def do_DELETE(self):
            if not self.authorized():return
            prefix='/v1/index/'
            if not self.path.startswith(prefix) or not self.path[len(prefix):] or '/' in self.path[len(prefix):]:
                self.send_json(404,management_error('NOT_FOUND'));return
            doc_id=unquote(self.path[len(prefix):])
            with management.lock:
                found=doc_id in management.documents
                management.documents.discard(doc_id)
            self.send_json(200,dict(doc_id=doc_id,deleted=True)) if found else self.send_json(404,management_error('NOT_FOUND'))

        def do_POST(self):
            if not self.authorized():return
            if self.path=='/v1/index':
                self.index();return
            if self.path!='/v1/ask':
                self.send_json(404,management_error('NOT_FOUND'));return
            try:payload=json.loads(self.read_body(16384))
            except (ValueError,UnicodeDecodeError):
                self.send_json(400,error('VALIDATION_ERROR','body'));return
            self.send_json(*reply(payload,state))

    server=ThreadingHTTPServer((host,port),Handler)
    server.daemon_threads=True
    server.timeout=5
    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8000)
    args = parser.parse_args()
    with make_server(os.environ.get("NLP_SERVICE_TOKEN", ""), args.host, args.port) as server:
        print("Model-free NLP fixture listening; not production NLP.")
        server.serve_forever()


if __name__ == "__main__":
    main()
