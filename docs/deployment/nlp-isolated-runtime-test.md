# #87 실제 NLP 격리 실행 검증 가이드

이 문서는 메모리 여유가 있는 Linux AMD64 / WSL Linux 시험 호스트용 절차입니다.
이번 변경은 설정·정적 검증 준비이며 실제 모델 로딩이나 Spring 연동 성공 기록이 아닙니다.
기존 개발 프로젝트와 DB, PDF, 모델 캐시를 재사용하거나 종료하지 않습니다.
공식 실행기는 로컬 Docker daemon을 사용하는 Linux/WSL에서 실행합니다.
Windows Python과 원격 DOCKER_HOST/DOCKER_CONTEXT는 공식 실행 경로가 아닙니다.

## 1. 자원 및 보존 조건

- NLP 단독 시험 제안: RAM 8GiB 이상 호스트, 시작 전 Linux `MemAvailable` 4GiB 이상,
  NLP 초기 제한 3GiB와 NLP 외 여유 1GiB 이상. 과거 RSS 약 2.5GiB는 피크 보장이 아닙니다.
- 전체 서비스+CI는 별도 예산이 필요합니다. 위 값으로 동시 실행 가능하다고 판단하지 않습니다.
- 이미지·캐시를 새로 준비한다면 디스크 여유 최소 10GiB를 계획값으로 잡고 실제 이미지,
  다운로드 임시 공간, 데이터 증가량을 확인합니다. 모델 파일은 약 0.94GB 규모이며 보장값이 아닙니다.
- OOM, 가용 메모리 512MiB 미만, 1GiB 미만 지속/페이징 증가, 캐시·소스 불일치,
  읽기 전용 경로 쓰기 오류, health 제한시간 초과 시 중단합니다. 무조건 재시도하지 않습니다.
- 고유 프로젝트명, 기존 자원과 겹치지 않는 경로·포트를 사용하고 시험 전 컨테이너 ID,
  Compose 라벨, bind, 네트워크 연결을 기록합니다. 모델 캐시와 데이터는 절대 중첩하지 않습니다.

## 2. 이미지·캐시·외부 환경 파일 준비

저장소 루트에서 실행합니다. `NLP_IMAGE`에는 현재 소스와 일치하는 로컬 Linux AMD64 이미지를
사용합니다. 기존 이미지가 있다면 재빌드하지 말고 아키텍처·소스 일치를 확인합니다.
이미지가 없다면 별도 승인 후 공식 `nlp/Dockerfile`과 `requirements.lock`으로만 준비합니다.
고유 태그를 사용하고 기존 태그를 덮어쓰지 않습니다. 새 준비가 필요한 경우의 명령 형태:

```sh
docker build -f nlp/Dockerfile -t "$NLP_IMAGE" nlp
```

이는 이 문서 작성 중 실행한 명령이 아닙니다. 의존성 네트워크 접근·용량 확보를 먼저 승인받습니다.
완성된 고정 revision 캐시가 있으면 재다운로드하지 않습니다. 별도 호스트로 전달할 때에는
symlink를 유지하고 Hub 토큰 등 인증 파일을 배포하지 않습니다. 초기화가 필요할 때만
[nlp-compose-draft.md](nlp-compose-draft.md)의 독립 `nlp-cache-init.yaml` 절차를 사용합니다.
초기화는 새 빈 디렉터리에만 수행하며, 완료된 캐시를 초기화 대상으로 지정하지 않습니다.

`application.env.example`과 `nlp.env.example` 값을 저장소 밖의 한 시험 환경 파일에 합칩니다.
소유자만 읽도록 권한을 제한하고 Git에 넣지 않습니다. 새 토큰·DB 비밀번호·시험 로그인
비밀번호는 운영자가 비밀 관리자 또는 안전한 난수 생성기로 준비합니다. 값은 출력하지 않습니다.
쉘 xtrace(`set -x`)와 전체 config/inspect 환경 출력은 금지합니다.

반드시 지정·확인할 항목:

- POSTGRES_DATA_DIR, API_DOCUMENTS_HOST_DIR, NLP_DATA_HOST_DIR: 서로 다른 새 절대 Linux 경로.
- NLP_KB_HOST_DIR: 공식 `seed/dummy-pack/07_물어보기`를 별도 경로로 복사한 시험 지식.
  `/kb`는 읽기 전용이며 선택적 정의·expected questions 파일 정책을 그대로 따릅니다.
- NLP_MODELS_HOST_DIR: 검증된 완성 캐시, NLP_MODELS_READ_ONLY=true.
  기본값 unset/false는 기존 쓰기 가능 동작입니다. 초기화 Compose에는 이 값이 적용되지 않습니다.
- NLP_IMAGE, API_IMAGE, WEB_IMAGE: 로컬에 준비된 고유 태그. 이미지 재빌드는 별도 작업입니다.
- NLP_MEMORY_LIMIT, NLP_CPU_LIMIT, NLP_HEALTH_START_PERIOD: 시험 예산에 맞게 명시합니다.
  초기 제안은 3g / 2 / 300s이며 실측에 따라 별도 판단합니다.
- NLP_SERVICE_TOKEN: 새 시험용 비밀값. 동일 값이 Spring/NLP에 전달됩니다.
- POSTGRES_PASSWORD, AUTH_ALLOWED_ORIGINS, API_HOST_PORT 및 WEB_HOST_PORT 등 기본 필수값.
  NLP 단독 선택도 전체 Compose를 해석하므로 기본 서비스 환경값은 필요합니다.
- 전체 시험의 AUTH_MODE=test, TEST_LOGIN_PASSWORD와 실제 브라우저 Origin을 별도로 준비합니다.

모든 bind 디렉터리를 명시적으로 준비합니다. `config`는 존재·권한·이미지 준비를 검증하지
않습니다. `create_host_path:false`만 믿지 말고 경로 중첩·실제 runtime UID 접근도 확인합니다.
API PDF는 [공식 저장소 사전 검사](api-document-storage-preflight.md)의 UID 10001 절차를 따릅니다.
기존 캐시 권한이나 소유권을 변경하지 않습니다.

## 3. 정적 확인과 NLP 단독 기동

다음 변수는 운영자가 실제 외부 파일·고유 이름으로 설정합니다. 비밀값을 직접 명령에 넣지 않습니다.
`COMPOSE_FILE`, `COMPOSE_ENV_FILES`, `COMPOSE_PROFILES`, `DOCKER_HOST`, `DOCKER_CONTEXT`가
셸에 남아 있으면 공식 실행기가 거부하므로 원인을 확인합니다.

```sh
# ENV_FILE: 저장소 밖의 실제 시험 환경 파일 절대 경로
# PROJECT: 고유한 소문자 시험 프로젝트명
: "${ENV_FILE:?외부 환경 파일 경로를 먼저 설정하세요}"
: "${PROJECT:?고유 시험 프로젝트명을 먼저 설정하세요}"
python3 -B infra/scripts/application_compose.py \
  --env-file "$ENV_FILE" --project-name "$PROJECT" --nlp config

# 실행 승인과 자원·캐시 확인 후에만:
python3 -B infra/scripts/application_compose.py \
  --env-file "$ENV_FILE" --project-name "$PROJECT" --nlp \
  up nlp --no-deps --detach --no-build --wait --wait-timeout 300
```

단독 명령은 DB/API/Web을 시작하지 않습니다. NLP는 호스트 포트를 공개하지 않습니다.
시작 전 소스 manifest, 모델 revision, 비어 있지 않은 토큰 및 전체 캐시 SHA-256 검사를 합니다.
읽기 전용 캐시에서 종속 라이브러리가 쓰기를 요구하면 경로를 기록하고 중단합니다.
읽기 전용을 해제하거나 검증을 우회해서 통과시키지 않습니다.

관리·조회 명령은 공식 실행기에 없는 옵션을 넣지 않고 아래의 동일한 파일 조합을 사용합니다.
`ci.yaml`이 DB 호스트 포트를 제거합니다. 함수 호출은 현재 시험 프로젝트에만 한정됩니다.

```sh
C() {
  docker compose --project-directory . --project-name "$PROJECT" --env-file "$ENV_FILE" \
    -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml \
    -f infra/compose/nlp.yaml --profile nlp "$@"
}
C ps
C exec -T nlp python /opt/infra/nlp_cache_init.py check
```

## 4. Health·인증·실제 모델 요청

다음 명령은 NLP 컨테이너 내부 loopback을 사용합니다. 토큰은 컨테이너 환경에서 읽으며
응답 원문·질문·인증 헤더는 출력하지 않습니다. 합성 질문과 빈 권한 목록으로 인증·응답
구조를 확인하는 검사이며 검색 품질이나 실제 QA/DOC 검색 성공 검사는 아닙니다.

```sh
C exec -T nlp python - <<'PY'
import json, os, secrets, urllib.request, urllib.error

def request(path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token is not None:
        headers["X-Service-Token"] = token
    req = urllib.request.Request("http://127.0.0.1:8000" + path,
        data=None if body is None else json.dumps(body).encode(), headers=headers)
    try:
        response = urllib.request.urlopen(req, timeout=60)
    except urllib.error.HTTPError as exc:
        response = exc
    with response:
        return response.status if hasattr(response, "status") else response.code, json.load(response)

code, health = request("/health")
assert code == 200 and health.get("status") == "ok" and health.get("config_fingerprint")
print("health: PASS")
body = {"query": "휴가 신청 절차를 알려주세요", "allowed_doc_ids": [], "allowed_qa_keys": []}
for label, token, expected in (("missing", None, 401), ("wrong", secrets.token_urlsafe(32), 401),
                               ("valid", os.environ["NLP_SERVICE_TOKEN"], 200)):
    code, response = request("/v1/ask", body, token)
    assert code == expected, label + ": unexpected status"
    if expected == 200:
        assert response.get("status") in ("answered", "clarify", "no_answer", "pii_warning")
        assert {"answer", "candidates", "intents", "context_used", "guide", "masked_query"} <= response.keys()
    print(label + ": PASS")
PY
```

실제 검색은 복사한 더미팩의 QA key와 색인한 doc ID를 허용 목록에 넣어 별도 확인합니다.
답변 유형·근거 필드·허용 목록 밖 자료 미노출을 실제 데이터와 비교합니다.
`no_answer`도 정상 계약일 수 있으므로 임의의 질문이 반드시 answered라고 가정하지 않습니다.
[API 계약](../../contracts/api/nlp-ask.md)과 실제 main 구현을 함께 기준으로 사용합니다.

## 5. 재생성·자동 복구·데이터 보존

첫 기동 전과 시험 후 캐시의 공식 `check`와 외부 SHA-256 목록을 대조합니다.
캐시 내용을 바꾸거나 전역 캐시를 삭제하지 않습니다. `/data/docs`와 `/data/kb`는 함께 보존하고,
초기 `/kb`와 모델 캐시를 별도로 관리합니다. 단독 ask만으로 데이터 파일 생성은 보장되지 않습니다.
권한 있는 시험 색인/지식 동기화 후 파일 해시와 `/health`의 kb_revision을 기록합니다.

같은 환경·프로젝트에 공식 `up nlp --no-deps --detach --no-build --wait --wait-timeout 300`을
다시 실행하면 상태 수렴 검사이며, 반드시 프로세스가 재시작되는 것은 아닙니다.
컨테이너 재생성 시험은 소유권 확인 후 `C stop --timeout 20 nlp`, `C rm -f nlp`로 자기
컨테이너만 제거하고 위 공식 단독 up을 다시 실행합니다. 모델·데이터 bind는 삭제하지 않습니다.
재생성 후 health·질문·캐시 및 데이터 해시·revision을 재확인합니다.

자동 복구는 별도 단계입니다. 메모리 여유가 있을 때 시험 NLP 내부 주 프로세스만 비정상
종료하고 restart policy, RestartCount 증가 및 health 회복을 확인합니다. 수동 restart나
재생성 성공을 자동 복구 성공으로 기록하지 않습니다. Docker/WSL 전체 재시작은 금지합니다.

## 6. Spring → NLP와 전체 네 서비스

NLP 단독 검증 후에만 진행합니다. API/PDF 경로 사전 검사와 로컬 API/Web 이미지 준비,
사용 가능한 loopback 포트, 새 DB 경로를 먼저 확인합니다. API는 NLP readiness에 의존하지
않으므로 먼저 NLP health를 확인해야 합니다. 토큰은 같은 환경 파일에서 전달되고
NLP_BASE_URL은 http://nlp:8000입니다. API 연결 3s, ask 10s, document 60s, knowledge 30s가 기본입니다.

```sh
# PDF_ALLOWED_ROOT: 새 PDF 전용 허용 루트
# PROTECTED_ROOT: 실제 기존 개발/백업 루트. 여러 개면 --protected-root를 반복합니다.
python3 -B infra/scripts/application_compose.py \
  --env-file "$ENV_FILE" --project-name "$PROJECT" \
  --allowed-root "$PDF_ALLOWED_ROOT" --protected-root "$PROTECTED_ROOT" --nlp \
  up db api nlp web --detach --no-build --wait --wait-timeout 300
```

공식 실행기는 API 시작 전에 UID 접근 검사용 일회성 컨테이너를 실행합니다.
DB/Flyway·API/Web health 확인 후 실제 로그인 → 인증 요청 → 질문 API → 로그아웃을
실행합니다. 현재 질문 경로는 `POST /api/questions`이며 `QuestionController`와 `QuestionRequest`가 기준입니다.
로그인 쿠키와 허용된 Origin을 유지하는 HTTP 클라이언트로 다음 필드를 전달합니다.
`businessId`는 시험 DB의 활성 사업 ID 문자열, `query`는 합성 질문이며 첫 요청에서는
`conversationId`를 생략합니다. 후속 요청은 응답 대화 ID와 `candidateSelected` 또는
`noneSelected`를 사용합니다(동시에 true 금지). 실제 쿠키·비밀번호는 로그에 남기지 않습니다.
응답과 NLP 로그/DB 기록을 대조해 Spring을 통한 실제 호출인지 확인합니다.
시험 로그인만으로 ACTIVE 업무 권한이 있다고 가정하지 않습니다. 합성 시험 계정과
허용된 시험 지식만 사용하고 DB revision/NLP kb_revision 및 질문 이력의 masked_query를
비교합니다. DNS 또는 NLP 직접 요청 성공만으로 Spring 연동 성공을 기록하지 않습니다.

API/Web/NLP 순차 장애·시험 DB 재시작 및 전체 재생성 후 인증·데이터 보존을 확인합니다.
한 번에 여러 서비스를 종료하지 말고 각 단계가 정상 회복한 뒤 진행합니다.
RAM·CPU·디스크와 각 단계 요청 시간을 반복 측정합니다. ARM64/M1과 CI 동시 부하는 별도 시험입니다.

## 7. 실패 진단·안전한 종료·결과 기록

- 실패 시 후속 단계와 무분별한 재시도를 중단합니다. 원래 실패와 로그/정리 실패를 구분합니다.
- `C logs --no-color --tail 200 nlp` 등 현재 시험 프로젝트 로그만 외부 보호 경로에 저장합니다.
  원문에는 질문 등 민감정보가 포함될 수 있으므로 화면/PR에 그대로 붙이지 말고 마스킹합니다.
  전체 config, inspect 환경, 쿠키·토큰·비밀번호는 출력하지 않습니다.
- 종료 전 프로젝트 라벨·컨테이너 ID·bind·네트워크 연결이 기록과 일치하는지 확인합니다.
  다른 프로젝트 자원이 연결되어 있거나 소유권이 불명확하면 정리를 중단합니다.
- 검증한 자기 프로젝트에만 `C down --timeout 20`을 사용합니다. `-v`, `--rmi`,
  `--remove-orphans`, prune은 사용하지 않습니다. 공유/기존 프로젝트에는 실행하지 않습니다.
- 외부 시험 env, 로그, DB/PDF/NLP 데이터와 모델 캐시는 보존합니다. 비밀값이 든 env는
  소유자 전용으로 관리합니다. 정상 종료해도 이미지와 데이터는 자동 삭제하지 않습니다.

기록할 항목: 소스 Commit/이미지 ID·아키텍처, 캐시 검증, 시작/첫 질문/복구 시간,
관측 메모리 최대치와 OOM 여부, HTTP 기대/실제 상태, 각 단계 성공·실패·미실행,
원래 오류·진단 오류·정리 결과. 이 가이드 준비만으로 #87 전체 통합 완료가 되지는 않습니다.
