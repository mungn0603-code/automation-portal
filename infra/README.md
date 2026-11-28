# 인프라 구성 및 운영 가이드

이 문서는 전체 서비스를 배포하고 점검하는 운영 담당자를 위한 안내다. 처음 준비할 항목과 실행 순서를 설명하고, 상세 설정·복구 계약은 기존 배포 가이드와 Runbook으로 연결한다.

프로젝트 소개·기능·화면·개발 실행은 [루트 README](../README.md), NLP 구조·모델·API·평가·개발은 [NLP README](../nlp/README.md)를 먼저 본다. 이 문서는 비개발자용 포털 관리자 매뉴얼을 대신하지 않는다.

## 문서 목적과 실행 모드 선택

먼저 실행 목적을 고른다. 아래 명령과 주소는 사용 예시이며, 이 문서 작업에서는 서비스를 실행하지 않았다.

| 실행 모드 | 목적·사전 준비 | 실행 절차 | 실제 검증 범위 | 실행 후 접속 |
| --- | --- | --- | --- | --- |
| 개발용 PostgreSQL 단독 | API/Web을 호스트에서 개발. Docker와 개발용 DB env·경로 준비 | [백엔드 로컬 실행](../docs/development/backend-local.md) | 기존 DB CI·격리 복원 시험 기록 있음. 이번 실행은 하지 않음 | DB 기본 127.0.0.1:5432. 화면은 별도 실행해야 함 |
| API/Web/DB 전체 Compose | 사전 준비한 이미지·외부 env·독립 DB/PDF 경로·권한 필요 | [전체 실행](../docs/deployment/compose-fullstack-n87.md), [PDF 사전 검사](../docs/deployment/api-document-storage-preflight.md) | Linux/WSL AMD64의 과거 격리 시험 기록. 현재 장비·배포 SHA는 별도 검증 | Web 기본 http://localhost:18081, API는 지정 API_HOST_PORT. DB 호스트 포트 없음 |
| NLP 포함 전체 배포 | 위 준비 + 검토된 NLP 이미지·완료 Manifest가 있는 캐시·데이터/KB 경로·토큰·자원 예산 | [NLP 준비](../docs/deployment/nlp-compose-draft.md) 후 공식 실행기의 --nlp | 스텁 연동 시험과 실제 모델 통합 시험을 구분. 실제 모델 전체 배포는 미검증 | Web 주소는 동일. NLP는 내부 nlp:8000, 호스트에 공개하지 않음 |
| HTTPS Edge 포함 | APP 배포 + 별도 Edge project·TLS 인증서/키·APP 네트워크·신뢰 peer·일치하는 BASE_PATH | [N07 HTTPS](../docs/deployment/base-path-https-n07.md) | 기존 격리 프록시 시험 기록. 운영 도메인·인증서·세션 통합은 별도 검증 | 지정 HTTPS 호스트·포트·BASE_PATH. 기본 bind는 loopback |
| 실제 운영 Mac | M1/16GB/macOS 대상. socket·UID·이미지 ARM64·경로·모델·용량을 먼저 확인 | 아래 준비 목록과 운영 적용 전 확인 사항 | **미검증. 현재 공식 생성기의 Linux/WSL 검증 범위를 그대로 적용할 수 없음** | 검증·승인된 포트/HTTPS 구성이 정해진 뒤 안내 |

개발 Web의 http://localhost:5173은 Vite 개발 서버다. Compose Web 기본 18081과 다르다. localhost는 실행 장비 자신이며 다른 PC나 휴대폰의 접속 주소가 아니다. 다른 장비에 공개하려면 별도 네트워크·TLS·접근 정책을 확정해야 한다.

주요 배포 구성은 Web → API → PostgreSQL이며, NLP와 HTTPS Edge는 선택적으로 추가한다. **루트 compose.yaml만 실행하면 DB만 시작된다.** 전체 배포의 준비·실행 흐름은 다음과 같다.

소스·도구 확인 → 이미지와 저장소 준비 → 외부 env 준비 → NLP 선택 시 캐시 초기화·검증 → Compose config 확인 → 공식 실행기에서 PDF 사전 검사·기동 → 상태·브라우저·Health Check → 정상 기능 확인.

### 목차

1. [문서 목적과 실행 모드 선택](#문서-목적과-실행-모드-선택)
2. [배포 아키텍처](#배포-아키텍처)
3. [실행 환경과 사전 준비](#실행-환경과-사전-준비)
4. [환경변수 및 영속 저장소](#환경변수-및-영속-저장소)
5. [최초 실행 준비](#최초-실행-준비)
6. [서비스 실행·접속·종료](#서비스-실행접속종료)
7. [HTTPS Edge 구성](#https-edge-구성)
8. [Health Check](#health-check)
9. [CI 검증 구조](#ci-검증-구조)
10. [백업 및 복구](#백업-및-복구)
11. [디스크 및 로그](#디스크-및-로그)
12. [장애 대응](#장애-대응)
13. [운영 적용 전 확인 사항](#운영-적용-전-확인-사항)
14. [검증 범위와 관련 문서](#검증-범위와-관련-문서)

## 배포 아키텍처

| 구성요소 | 실제 구현 | 통신·시작 조건 |
| --- | --- | --- |
| Web | React/Vite 빌드 결과를 Nginx가 제공 | `api` healthy 이후 시작, `/api`를 `api:8080`으로 전달 |
| API | Spring Boot 4.1.2, Java 21 | `db` healthy 이후 시작, JDBC는 `db:5432` |
| DB | PostgreSQL 17 | 데이터 bind, `pg_isready` healthcheck |
| NLP | FastAPI/Uvicorn, 선택 overlay와 profile `nlp` | API가 `http://nlp:8000` 호출. API→NLP의 Compose 시작 의존성은 없음 |
| Edge | 별도 Compose 프로젝트의 Nginx, 선택 | 기존 애플리케이션 네트워크에 연결해 Web으로 전달 |

```mermaid
flowchart LR
  Browser["브라우저"]
  subgraph EDGE["선택: 별도 Edge Compose 프로젝트"]
    E["Nginx: HTTP 8080 / TLS 8443"]
  end
  subgraph APP["애플리케이션 Compose 프로젝트 / default 네트워크"]
    W["Web Nginx :8080"]
    A["Spring API :8080"]
    D["PostgreSQL :5432"]
    N["선택 NLP :8000"]
    W -->|"내부 /api"| A
    A -->|"JDBC"| D
    A -->|"NLP overlay 활성 시 HTTP"| N
  end
  Browser -->|"직접 배포: 호스트 loopback Web 포트"| W
  Browser -->|"HTTPS 배포"| E
  E -->|"외부 네트워크로 기존 APP default에 참여"| W
```

PostgreSQL 이미지는 PostgreSQL 17이며 pgvector를 설치·사용하지 않는다. 현재 NLP 검색은 메모리 벡터와 JSON 저장을 사용한다([NLP 저장 구조](../nlp/docs/architecture.md)).

화살표는 통신 방향이며 모든 화살표가 `depends_on`을 뜻하지 않는다. Edge는 애플리케이션 default 네트워크를 `N07_APP_NETWORK`로 명시해 공유하며 별도 DB를 만들지 않는다. N07 Web 설정에서는 신뢰하는 Edge peer만 허용하므로 직접 Web 접근 경로가 제한될 수 있다.

공식 실행 조합은 [compose.yaml](../compose.yaml) → [ci.yaml](compose/ci.yaml) → [application.yaml](compose/application.yaml) → 선택 [nlp.yaml](compose/nlp.yaml)이다. `ci.yaml`이 DB 호스트 포트를 제거하고 DB restart를 끄지만, 뒤의 application overlay가 DB `restart: unless-stopped`를 다시 적용한다. 루트 Compose만 실행하는 개발 DB와 이 조합을 혼동하지 않는다. healthcheck는 상태 판정이고 restart: unless-stopped는 프로세스 종료 시 재시작 정책이다. unhealthy 표시만으로 컨테이너가 자동 재시작되는 것은 아니다.

## 실행 환경과 사전 준비

운영 대상 요구는 **Apple Silicon M1 iMac / 16GB / macOS**다. 현재 공식 생성 실행기의 검증 경계는 Linux/WSL의 로컬 Docker socket과 POSIX UID 검사다. native macOS Docker Desktop socket·UID·bind 경로, ARM64 모델 라이브러리 및 전체 서비스 실행은 별도 검증이 필요하다. Linux/WSL 예시를 그대로 macOS 지원 보장으로 해석하지 않는다.

- Docker Engine 또는 Docker Desktop과 Compose V2: `!reset`, health 조건, `--wait` 및 BuildKit cache mount를 지원하는 조합이 필요하다. 저장소에 통일된 최소 Compose 버전은 명시되지 않았으므로 실제 버전을 기록하고 격리 환경에서 확인한다.
- 호스트 표준 라이브러리 운영 도구는 Python 3.10 이상을 기준으로 한다. NLP 이미지와 NLP CI는 Python 3.12다.
- API 이미지 빌드는 Java 21, Gradle Wrapper 9.9.1을 사용한다. 호스트 Java는 이미지를 실행하기 위한 필수 조건이 아니다.
- Web Dockerfile은 Node 22 계열, PR #154는 Node 22.22.0을 사용한다. 이미지 실행에 호스트 npm 설치가 필요한 것은 아니다.
- NLP 이미지는 사전에 검토·준비해야 한다. overlay는 `pull_policy: never`이며 모델은 이미지에 포함하지 않는다. 고정 모델 revision의 캐시 및 소스 Manifest 검사를 우회하지 않는다.

| 서비스 | Compose 기본 제한 | 의미·추가 확인 |
| --- | --- | --- |
| API | 메모리 768m, CPU 2, 종료 유예 30s | Java `MaxRAMPercentage=65.0`; 실제 RSS 또는 충분한 메모리 보장 아님 |
| Web | 메모리 128m, CPU 0.5, 종료 유예 15s | Nginx 런타임 한도. 빌드 Node heap 1GiB와 별개 |
| NLP | 메모리·CPU·health 시작 유예를 명시적으로 요구 | 예시 env에 확정값 없음. 모델 로딩 실측 후 결정 |
| DB / Edge | 해당 Compose에 명시적 메모리·CPU 한도 없음 | 무제한 사용이 안전하다는 뜻이 아님 |

이미지·빌드 캐시·DB·PDF·NLP 데이터·백업 및 압축/암호화 임시 파일·Drive 스트리밍 캐시 공간을 함께 계산한다. 16GB RAM이나 고정 여유 디스크만으로 전체 구성의 충분성을 단정하지 않는다.

```text
compose.yaml                   개발 DB 기본 정의
infra/compose/                 application·NLP·CI overlay와 환경변수 이름 예시
infra/scripts/                 공식 생성기, PDF 사전 검사, NLP 무결성, N12 도구
infra/proxy/                   N07 설정 생성기와 별도 Edge Compose
ops/                           PostgreSQL·백업·상태·디스크·로그·의존성 도구
docs/deployment/                기동·NLP·HTTPS 상세 절차
docs/runbooks/                  각 운영 도구의 계약 및 제한
tests/infra/                   합성 회귀와 일부 실제 Docker 통합 시험
.github/workflows/             CI 정의
```

## 환경변수 및 영속 저장소

아래는 Compose 배포에 필요한 변수의 안내다. 호스트 개발용 Spring datasource 전체 변수 이름과 셸 전달은 [백엔드 로컬 실행](../docs/development/backend-local.md)을 따른다. NLP 모델·판정 변수는 [NLP 설정](../nlp/README.md#설정)에 둔다.

실제 env는 저장소 밖의 접근 제한 파일로 관리한다. [application.env.example](compose/application.env.example)과 [nlp.env.example](compose/nlp.env.example)은 **변수 이름과 예시**이며 운영 비밀값 또는 승인된 경로가 아니다. 셸 환경변수가 env 파일보다 우선하므로 의도치 않은 override도 확인한다.

표의 기본값은 예시 env의 입력값이 아니라 실제 Compose의 미설정·빈 값 대체 규칙이다. ‘없음’은 비어 있으면 구성을 거부하는 필수 값, ‘빈 문자열’은 빈 값 전달을 뜻한다. 조건부 필수는 해당 기능을 선택했을 때 준비한다. 배포 변수는 아래 Compose 파일과 [Edge Compose](proxy/edge-compose.yaml), 캐시 초기화 구성에 대조했다.

| 환경변수 | 필수 여부 | 기본값 | 설명 |
| --- | --- | --- | --- |
| POSTGRES_DB | 선택 | automation_portal_dev | DB/API 대상 DB. 예시 env의 automation_portal_integration과 다름 |
| POSTGRES_USER | 선택 | automation_portal | DB/API 계정. 운영 이름은 명시적으로 선택 |
| POSTGRES_PASSWORD | 필수 | 없음 | 비밀값, 출력·Git 저장 금지 |
| POSTGRES_DATA_DIR | 필수 | 없음 | 기존 데이터와 분리한 DB bind 경로 |
| API_DOCUMENTS_HOST_DIR | 필수 | 없음 | PDF 경로. API UID/GID 10001:10001 접근 필요 |
| API_IMAGE / WEB_IMAGE | 선택 | automation-portal-api:local / automation-portal-web:local | 해당 이름의 사전 준비 이미지 필요. 전달 완료 증거가 아님 |
| API_HOST_PORT | 필수 | 없음 | 127.0.0.1 호스트 포트. 18080은 예시 값 |
| WEB_HOST_PORT | 선택 | 18081 | 127.0.0.1 호스트 포트 |
| AUTH_MODE | 선택 | disabled | 예시 env의 test와 다름. 운영 인증 정책 별도 확정 |
| TEST_LOGIN_PASSWORD | test 모드 조건부 필수 | 빈 문자열 | Spring 시험 인증기가 비어 있으면 거부. 비밀값 |
| AUTH_ALLOWED_ORIGINS | 필수 | 없음 | 실제 브라우저 Origin 목록. URL 경로 접두사 제외 |
| SESSION_COOKIE_SECURE | 선택, HTTPS 배포 시 true 설정 | false | HTTP/HTTPS 접근 방식과 일치 |
| BASE_PATH | 선택 | / | Web 빌드 인자. /portal/ 선택 시 재빌드·프록시 일치 필요 |
| WEB_NGINX_CONFIG | 선택, N07 구성 시 지정 | ./apps/web/nginx.conf | 외부 검토된 web.conf 경로 |
| SPECIAL_DAY_API_KEY | 공휴일 연동 시 조건부 필수 | 빈 문자열 | 비밀값. 전달만으로 연동 성공을 보장하지 않음 |
| DISCORD_WEBHOOK_URL / SLACK_WEBHOOK_URL | 선택한 메신저 연동 시 조건부 필수 | 각각 빈 문자열 | URL 전체가 비밀값. 백업 실패 발송기는 미연결 |
| MESSENGER_DUE_SOON_BUSINESS_DAYS | 선택 | 2 | 업무 마감 임박 영업일 기준 |
| API_MEMORY_LIMIT / API_CPU_LIMIT | 선택 | 768m / 2 | 실측 자원 충분성 증거가 아님 |
| WEB_MEMORY_LIMIT / WEB_CPU_LIMIT | 선택 | 128m / 0.5 | Web 런타임 제한 |
| NLP_IMAGE / NLP_SERVICE_TOKEN | NLP 활성 시 필수 | 없음 | 검토한 로컬 이미지·서버 전용 비밀 토큰 |
| NLP_MODELS_HOST_DIR | NLP 활성 시 필수 | 없음 | 초기화·검증이 완료된 캐시를 /models에 연결 |
| NLP_MODELS_READ_ONLY | NLP 활성 시 선택 | false | 완료된 캐시에 true 선택 가능. initializer는 쓰기 필요 |
| NLP_DATA_HOST_DIR / NLP_KB_HOST_DIR | NLP 활성 시 필수 | 없음 | /data는 영속 쓰기, /kb는 읽기 전용 원본 |
| NLP_CACHE_INIT_HOST_DIR | 별도 캐시 초기화 시 필수 | 없음 | 새 빈 절대 경로. 기존 캐시에 덮어쓰기 금지 |
| NLP_MEMORY_LIMIT / NLP_CPU_LIMIT / NLP_HEALTH_START_PERIOD | NLP 활성 시 필수 | 없음 | 담당자 실측 후 자원·초기 로딩 유예 예산 지정 |
| NLP_KNOWLEDGE_SYNC_ENABLED / DOCUMENT_INDEX_ENABLED | NLP 활성 시 선택 | application은 각각 false 고정, NLP overlay는 각각 true | NLP overlay에서만 env로 변경 가능 |
| NLP_CONNECT_TIMEOUT / NLP_READ_TIMEOUT | 선택 | 3s / 10s | API→NLP 연결·질문 시간. 종료 예산과 별개 |
| NLP_DOCUMENT_READ_TIMEOUT / NLP_KNOWLEDGE_READ_TIMEOUT | 선택 | 60s / 30s | API→NLP 문서·지식 요청 시간 |
| N07_PROXY_IMAGE / N07_APP_NETWORK | Edge 선택 시 필수 | 없음 | 검토한 로컬 이미지·정확한 기존 APP 네트워크 |
| N07_EDGE_CONFIG / N07_CERT_FILE / N07_KEY_FILE | Edge 선택 시 필수 | 없음 | 생성 설정·인증서·개인키 경로. 키는 Git 밖 별도 권한 관리 |
| N07_HTTP_PORT / N07_HTTPS_PORT | Edge 선택 시 필수 | 없음 | 승인된 미사용 포트 |
| N07_BIND_IP | Edge 선택 시 선택 | 127.0.0.1 | 외부 공개는 별도 승인 |

현재 구성에서 외부 입력으로 치환되는 배포 변수는 위 표에 포함했다. SERVER_PORT·datasource URL·DOCUMENT_STORAGE_DIR, NLP의 HF_HOME=/models·HF_HUB_OFFLINE=1·고정 모델 revision 등은 Compose가 직접 지정한다. 같은 이름을 env 파일에 추가해도 자동 전달·덮어쓰기되지 않는다. 모델 상세 설정은 NLP 문서의 범위를 유지한다.

| 데이터 | 컨테이너·호스트 연결 | 보존·복구 범위 |
| --- | --- | --- |
| PostgreSQL·감사 로그 | POSTGRES_DATA_DIR → /var/lib/postgresql/data | 감사 DB 테이블도 해당 DB dump에 포함. 역할·ACL 등은 별도 복구 검증 |
| 업로드 PDF·보존 과거 버전 | API_DOCUMENTS_HOST_DIR → /data/documents | DB와 동일 세트 필요. classpath/seed PDF와 구분 |
| NLP 데이터 | NLP_DATA_HOST_DIR → /data | docs와 kb를 함께 보존. DB·원본 PDF로 재생성 가능한 범위도 실제 확인 |
| NLP 원본 지식 | NLP_KB_HOST_DIR → /kb (RO) | 색인과 구분해 원본 snapshot 보관 |
| NLP 모델 캐시 | NLP_MODELS_HOST_DIR → /models | 고정 revision으로 다시 준비 가능하나 용량·다운로드·시간 예산 필요 |
| 백업 | F19 config의 backup_root / scratch_root / external_root 등 | 운영자가 명시. 기본 PG 도구 경로를 자동 운영 저장소로 사용하지 않음 |
| 환경 설정·키·인증서 | Git 밖 별도 관리 | 백업 세트에 비밀값을 섞지 않음. 접근·암호화 키 복구 절차 별도 |

## 최초 실행 준비

각 항목은 필요한 책임 수준을 표시한다. 체크 완료 여부는 실행 장비에서 확인하며 아래 표 자체가 완료 증거는 아니다. 새 경로를 준비할 때 기존 개발·운영·백업 데이터를 덮어쓰지 않는다.

| 준비 항목 | 구분 | 완료 전에 확인할 것 |
| --- | --- | --- |
| Docker Desktop/Engine·Compose V2 | 사용자가 직접 준비 가능 | 승인된 설치본·실행 계정·버전 기록. !reset·--wait 등 필요한 기능 지원 여부 |
| Python | 사용자가 직접 준비 가능 | 공식 실행기와 호스트 도구는 Python 3.10 이상. NLP 이미지 내부는 3.12 |
| 프로젝트 소스 | 사용자가 직접 준비 가능 | 팀이 선택한 정확한 소스 SHA와 저장소 루트 확인. 최신 main을 자동 배포 대상으로 간주하지 않음 |
| API/Web 이미지 | 운영 담당자 설정 필요 | [API Dockerfile](../apps/api/Dockerfile)·[Web Dockerfile](../apps/web/Dockerfile), 소스 SHA·플랫폼·이미지 이름/태그를 대조. API_IMAGE·WEB_IMAGE와 일치 |
| NLP 이미지 | 운영 담당자 설정 필요 | [NLP Dockerfile](../nlp/Dockerfile), 검토된 로컬 이미지와 NLP_IMAGE 일치. overlay는 자동 build/pull하지 않음 |
| 모델 캐시 초기화 | 운영 담당자 설정 필요 | 별도 다운로드 승인 후 NEW 빈 캐시 경로에서 정식 initializer 사용. 기존 캐시를 재사용해 초기화하지 않음 |
| 캐시 완료 Manifest | 별도 사전 검증 필요 | 정식 check로 revision·파일 크기·SHA-256·ax-nlp-cache-complete.json 검증 성공. 모델 파일만 존재하면 부족 |
| 외부 env | 운영 담당자 설정 필요 | application.env.example과 선택 NLP/Edge 항목을 검토해 Git 밖에 준비. 비밀값·실제 경로·Origin·포트 설정 |
| PostgreSQL 데이터 경로 | 운영 담당자 설정 필요 | POSTGRES_DATA_DIR의 대상·권한·기존 데이터 여부 확인. 다른 프로젝트 DB 경로와 중첩 금지 |
| PDF 저장소 | 운영 담당자 설정 필요 | API_DOCUMENTS_HOST_DIR 준비, API UID/GID 10001:10001 접근 및 좁은 허용 루트·검사 실행 계정 권한 확인 |
| 개발·백업 보호 경로 | 운영 담당자 설정 필요 | --protected-root에 실제 보호 루트를 빠짐없이 지정. 실행기가 모든 외부 경로를 자동 발견하지 않음 |
| 프로젝트명·포트 | 사용자가 직접 준비 가능 | 기존 프로젝트명과 충돌하지 않는 소문자 이름, 승인된 미사용 포트·브라우저 Origin 일치 |
| 디스크 여유 | 별도 사전 검증 필요 | 이미지/빌드 캐시·DB/PDF·모델·색인·백업/압축/암호화 임시 공간·Drive cache를 합쳐 예산 확인 |
| 실제 장비 호환성 | 별도 사전 검증 필요 | macOS ARM64·socket·UID·NLP wheel·모델 로딩·전체 통합. 설정된 자원 제한을 충분성 증거로 사용하지 않음 |

설치 여부·버전은 아래 조회로 확인한다. Python은 3.10 이상인지 확인하고, Docker/Compose 버전은 앞 절의 기능 지원과 함께 기록한다. Git은 clone·SHA 조회 방식으로 소스를 준비할 때 필요하며, 팀이 검증한 소스 묶음을 전달하면 실행 자체의 필수 도구는 아니다. 이 경우에도 전달본의 소스 SHA·무결성 증거는 필요하다. macOS/Linux 예시이며 Windows에서는 설치한 Python 실행 파일 이름을 확인한다.

```sh
docker --version
docker compose version
python3 --version
# Git으로 소스를 준비하거나 이력을 확인하는 경우
git --version
```

이미지의 실제 빌드 장소·태그·전달/배포 방식은 팀에서 확정해야 한다. 이 문서는 미확정 이미지 빌드·push·load 명령을 추측해 추가하지 않는다. 아래 --no-build 예시는 필요한 이미지가 해당 실행 장비에 이미 준비됐을 때만 유효하다.

### NLP 캐시 준비의 정식 경로

[NLP 배포 가이드의 별도 캐시 초기화·검증 절차](../docs/deployment/nlp-compose-draft.md)를 따른다. 이 초기화 Compose는 APP 파일 목록에 섞지 않는 독립 구성이다.

1. 검토된 로컬 NLP 이미지, 다운로드 승인, 새 빈 캐시 경로 및 초기화용 외부 env를 준비한다.
2. nlp-cache-init.yaml의 config를 확인한 뒤 initialize를 실행한다. 다운로드가 필요한 단계이며 이 문서 작업에서 실행하지 않았다.
3. HF_HUB_OFFLINE=1로 check를 수행해 완료 Manifest와 파일 무결성을 확인한다.
4. 성공한 경로만 NLP_MODELS_HOST_DIR로 연결하고 모델 revision·소스 Manifest·NLP 토큰·데이터 경로를 확인한다.
5. 정상 NLP 실행은 HF_HUB_OFFLINE=1을 유지한다.

NLP README의 단순 모델 다운로드 예시는 위 완료 Manifest를 생성하지 않는다. 다운로드 성공을 Compose용 캐시 초기화 완료로 간주하지 않는다. 모델·판정 기준·평가는 [NLP README](../nlp/README.md), 소스 Manifest 변경·검증은 [NLP 소스 무결성 가이드](../docs/deployment/nlp-source-integrity.md)에 둔다.

## 서비스 실행·접속·종료

아래 /approved 경로와 ax-demo 이름은 **치환해야 하는 예시**다. 필요한 디렉터리·이미지·권한이 이미 준비됐다는 전제이며, 기존 데이터 경로를 새 프로젝트로 재사용하지 않는다. 상세 준비는 [PDF 사전 검사](../docs/deployment/api-document-storage-preflight.md)와 [전체 실행](../docs/deployment/compose-fullstack-n87.md)을 따른다.

1. 외부 env의 필수 변수·경로·Origin과 승인된 소스 SHA·이미지·프로젝트명을 확인한다.
2. 실행 장비의 이미지·저장소·디스크 예산과 PDF 권한·보호 경로 준비를 완료한다.
3. 아래 config로 구성 구문을 확인한다. 공식 실행기는 내부에서 config --quiet를 호출해 치환된 설정·비밀값 원문을 출력하지 않는다. CLI에 별도 --quiet 옵션은 없으므로 아래처럼 config만 지정한다. Docker Compose를 호출하지만 서비스 생성·PDF UID 검사는 하지 않는다.
4. 공식 up 실행 시 PDF 경로·bind·실제 UID 접근 검사가 수행되고 통과한 구성만 기동한다. nonce 쓰기 및 제한된 검사 컨테이너를 사용하므로 읽기 전용 점검이 아니다.
5. 같은 Compose 조합의 ps로 서비스 상태를 확인하고, 아래 접속·Health·업무 확인 순서를 따른다.

PDF 권한 준비와 실제 검사 방법은 [PDF 사전 검사 가이드](../docs/deployment/api-document-storage-preflight.md)를 따른다. 실행 계정의 접근 권한이 부족한데 검사를 생략하거나 컨테이너 사용자 제한을 풀어 진행하지 않는다.

```sh
python3 -B infra/scripts/application_compose.py --project-name ax-demo \
  --env-file /approved/private/application.env config

python3 -B infra/scripts/application_compose.py --project-name ax-demo \
  --env-file /approved/private/application.env \
  --allowed-root /approved/pdf-only \
  --protected-root /approved/backups --protected-root /approved/development \
  up db api web --detach --no-build --wait --wait-timeout 300
```

`--protected-root`에는 실제 모든 개발·백업 보호 루트를 반복 지정한다. 원격 Docker selector 및 Compose override를 해제해야 하며, 단순히 직접 Compose를 실행하면 PDF 사전 검사를 우회한다. 공식 실행기의 명령은 config/up/create/run뿐이며 stop/ps/restart 명령은 없다.

NLP는 [캐시·소스 준비 절차](../docs/deployment/nlp-compose-draft.md)를 먼저 따른다. 캐시 initialize는 다운로드가 수반될 수 있는 별도 승인 작업이다. application.env와 nlp.env.example의 필요한 항목을 **저장소 밖 하나의 검토된 env 파일**로 준비한다. 아래 application-nlp.env는 그 파일의 예시 이름이다. --nlp를 command 앞에 지정하면 기존 파일 목록 뒤에 infra/compose/nlp.yaml과 profile nlp를 추가한다.

```sh
python3 -B infra/scripts/application_compose.py --project-name ax-demo \
  --env-file /approved/private/application-nlp.env --nlp config

python3 -B infra/scripts/application_compose.py --project-name ax-demo \
  --env-file /approved/private/application-nlp.env --nlp \
  --allowed-root /approved/pdf-only \
  --protected-root /approved/backups --protected-root /approved/development \
  up db api web nlp --detach --no-build --wait --wait-timeout 300
```

db/api/web/nlp 전체 목록과 PDF 허용·보호 루트를 명시한다. --no-build는 사전 이미지 준비를 전제로 하며 NLP는 pull_policy: never다. --wait-timeout 300은 예시 대기 시간이지 실제 모델 초기 로딩에 충분하다는 검증값이 아니다. ps/stop도 같은 env·overlay·profile로 수행한다. 캐시 완료 Manifest·이미지·실제 모델 E2E 검증 대신 HTTP stub을 사용하지 않는다.

### 접속·정상 기능 확인

기본 root 배포에서 Web은 http://localhost:18081이며 WEB_HOST_PORT를 바꿨으면 해당 포트로 접속한다. API는 API_HOST_PORT의 /api 경로를 사용한다. N07 배포는 다음 절에서 정한 HTTPS 호스트·포트·BASE_PATH로 접속한다. localhost:5173은 별도 Vite 개발 서버에만 해당한다.

1. ps에서 DB/API/Web 및 활성 NLP가 예상한 project의 단일 인스턴스로 기동·healthy인지 확인한다.
2. 브라우저에서 Web을 열고 승인된 인증 모드로 로그인한다. test 모드는 승인된 시연 환경에서만 AUTH_MODE=test와 공통 TEST_LOGIN_PASSWORD를 설정하고, 계정/시드 절차는 [백엔드 실행](../docs/development/backend-local.md)과 [개발 시드 안내](../docs/database/development-seed.md)를 따른다. 운영 DB에 개발 시드를 임의 실행하지 않는다.
3. 아래 Health Check 절에 따라 정확한 project·port 설정으로 점검한다. 기본 미검사 출력은 성공이 아니다.
4. 승인된 시험 데이터로 로그인·역할별 화면·업무 조회·PDF 보기 및 NLP 활성 시 실제 질문/근거 흐름을 확인한다. 새 데이터 쓰기나 운영 문서 변경은 별도 승인한다.
5. Compose health·Health Check·업무 확인 결과를 별도로 기록한다. /healthz 성공만으로 전체 기능이 검증됐다고 판단하지 않는다.

### 상태 조회·일반 종료·재실행

조회·일반 종료는 **같은 env·프로젝트·파일 목록**으로 한정한다. 아래는 NLP 미활성 구성이다. NLP 구성은 `-f infra/compose/nlp.yaml --profile nlp`를 추가하고 해당 서비스도 함께 관리한다.

```sh
docker compose --project-directory . --project-name ax-demo \
  --env-file /approved/private/application.env \
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml ps

docker compose --project-directory . --project-name ax-demo \
  --env-file /approved/private/application.env \
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml stop
```

stop은 일반 종료 예시이며 DB/PDF 일관성 백업 승인을 대신하지 않는다. 재실행은 앞의 공식 up 경로로 진행하고, start/restart로 PDF 검사를 우회하지 않는다. 볼륨 삭제나 전역 Docker 정리는 일반 종료·장애 대응에 포함하지 않는다.

## HTTPS Edge 구성

Edge는 [N07 가이드](../docs/deployment/base-path-https-n07.md)의 순서를 따른다. APP 네트워크 준비 → render_n07.py로 외부 edge.conf 생성 → 별도 Edge project 시작 → 실제 peer IPv4 확인 → 신뢰 peer를 지정해 외부 web.conf 생성 → WEB_NGINX_CONFIG 연결 및 Web 재생성 순서다. 생성기의 실제 옵션은 `--component edge|web|both`, `--base-path`, `--public-host`, `--https-port`, `--web-upstream`, `--trusted-proxy`, `--output-dir`이다. 아래 별도 project 예시는 필요한 설정·인증서·네트워크를 먼저 준비한 뒤에만 사용한다.

```sh
docker compose --project-name ax-demo-edge --env-file /approved/private/edge.env \
  -f infra/proxy/edge-compose.yaml config --quiet
docker compose --project-name ax-demo-edge --env-file /approved/private/edge.env \
  -f infra/proxy/edge-compose.yaml up --detach edge
docker compose --project-name ax-demo-edge --env-file /approved/private/edge.env \
  -f infra/proxy/edge-compose.yaml stop edge
```

BASE_PATH는 런타임 변수 변경만으로 빌드 결과를 바꾸지 않는다. /portal/ 배포는 Web을 해당 base로 재빌드하고 Edge 접두사 제거·세션 쿠키·Origin·Spring 전달 헤더 처리를 함께 확인한다. Edge peer IP 변경 시 기존 Web allow 규칙의 재생성이 필요하다.

## Health Check

[service_health.py](../ops/service_health.py)와 [상세 Runbook](../docs/runbooks/service-health-check.md)을 재사용한다. 기본 모드는 설정만 읽고 **unknown/2**이며 실제 검사하지 않는다.

```sh
python3 -B ops/service_health.py --config /approved/ops/health.json
# 별도 승인 이후의 실제 로컬 Docker/HTTP 점검 예시
python3 -B ops/service_health.py --config /approved/ops/health.json --execute-local --format text
```

설정은 명시적 project·API/Web 포트·direct/edge·선택 NLP/Edge를 지정한다. DB/API/Web은 필수다. 기본 단일 timeout은 3초(1~10), 전체 deadline은 45초(1~120)이며 운영 실측값이 아니다. 출력은 서비스별 상태·고정 사유·검사 범위와 전체 종료 코드이며 설정·응답 본문·토큰을 진단에 노출하지 않는다.

| 판정 | 종료 코드 | 범위 |
| --- | --- | --- |
| healthy | 0 | 필수 검사 계약 통과. 업무 전체 정상 보장 아님 |
| unhealthy | 1 | 필수 서비스 장애 또는 신뢰 가능한 응답의 계약 위반 |
| unknown | 2 | 미검사·연결/파싱·인스턴스/경로 신뢰 등 검증 불가 |
| degraded | 3 | 필수 서비스가 정상인 상태에서 활성 선택 서비스 장애/미확인, 또는 Web→API 연결 검사 미충족 |

DB pg_isready는 readiness이며 SELECT 1과 별도다. API /api/auth/me의 401 + UNAUTHENTICATED는 비인증 응답 계약이며 API→DB 업무 쿼리를 증명하지 않는다. Web /healthz의 200·ok 및 HTML/assets 참조 검사도 JS 실행·전체 업무 흐름 검증이 아니다. NLP fingerprint는 구성 확인이며 검색 품질 검증이 아니다. Edge 로컬 TLS·HTML 응답은 전체 upstream 동작 보장이 아니다. HTTP 3xx는 자동 추적하지 않고 unhealthy로 판정하며 연결·파싱 실패는 unknown을 유지한다.

## CI 검증 구조

정의는 [.github/workflows](../.github/workflows/)가 기준이다. **CI 검증과 운영 자동 배포는 다르며**, 조사한 Workflow에 운영 자동 배포는 없다.

| Workflow / Job | 이벤트·경로 범위 | 검사·timeout |
| --- | --- | --- |
| PostgreSQL CI / Infrastructure syntax | main 외 Push: ops, infra/scripts, tests/infra, scripts/ci, 자체 Workflow / main 대상 PR: 경로 필터 없음 | Python AST·Bash 구문, 3분 |
| PostgreSQL CI / PostgreSQL Compose | main 대상 PR만 | Compose·DB health·인증, 10분 |
| PostgreSQL CI / Spring Boot Flyway and backup restore | main 대상 PR만 | infra unittest·Java 21·Gradle/JUnit·Flyway·백업 복원·영속성, 35분 |
| NLP CI / NLP pytest | main 대상 PR, nlp/**·seed/dummy-pack/**·자체 Workflow | 의존성 설치 및 모델 없는 pytest, 15분 |
| NLP Source Integrity | 모든 branch Push·PR·수동 실행, 경로 필터 없음 | Manifest inventory/hash·합성 회귀, 5분 |
| N12 ResolutionResult verification | 수동 이벤트만, graphs if=false | 현재 실행 차단, 설정 timeout 20분 |
| Dependency security | main PR의 API/Web package/NLP requirements·도구·테스트·자체 Workflow 경로 + 수동 | security if=false, 설치/스캔 미등록, 설정 timeout 15분 |
| Web CI, PR #154 병합 | main 외 Push·main PR, apps/web/**·자체 Workflow·infra/compose/application.yaml | metadata 3분, main PR만 npm ci/lint 및 /·/portal/ 빌드 15분 |

Backend 의존성 그래프/산출물 검증 도구는 N12 범위이며 독립적으로 활성화된 취약점 검사 Job이 아니다. Dependency Security는 입력·출처·결과 정규화 기반이고 실제 Scanner 실행 제어기가 미구현이다. partial 및 provenance_verified=false를 검사 완료로 승격하지 않는다. LICENSE·NOTICE 감사도 완료되지 않았다.

모든 main Workflow의 runner는 `[self-hosted, linux, automation]`이다. 일반 Workflow의 concurrency는 `github.workflow + "-" + github.ref`, cancel-in-progress=true다. **N12만** 고정 group n12-resolution-disabled, cancel=false와 Job 상수 false를 유지한다. 공통 러너 사용은 미검토 소스 실행의 보안 격리·관리자 승인 증거가 아니다.

Web CI는 Node.js 22.22.0을 고정하고 npm ci가 lockfile 정합성을 검증한다. metadata는 JSON 최소 구조·중복 키·비표준 상수·lint/build 스크립트만 확인한다. Configure npm cache가 최초 npm 호출 전에 GITHUB_ENV에 RUNNER_TEMP/web-npm-cache를 기록하며 후속 npm Step이 같은 임시 경로를 사용한다. setup-node의 자동 패키지 캐시는 끈다. NODE_OPTIONS의 1GiB는 Node heap 한도이며 전체 프로세스 메모리 한도가 아니다. 루트 .npmrc는 경로 필터에 포함하지 않는다.

Push와 PR의 ref가 달라 모든 중복 실행이 제거되는 것은 아니다. 경로 필터와 Required Check 설정에 따라 Pending이 남을 수 있으며 Branch Protection은 관리자 확인이 필요하다. 기존 Docker/DB Job의 강제 취소 시 잔여 자원 정리 안전성도 해결됐다고 보지 않는다.

## 백업 및 복구

상세 데이터 계약·설정·주의사항은 [PostgreSQL·F19 Runbook](../docs/runbooks/postgresql-backup-restore.md)을 따른다. 기존 PostgreSQL 경로와 F19 통합 경로를 구분한다.

- [postgres.py](../ops/postgres.py): custom pg_dump, 목록·SHA-256·메타데이터·격리 pg_restore/재덤프 지문 검증. `backup`은 `--compose-file` 반복·`--project-name`·`--env-file`을 **모두 함께** 지정할 수 있고 `--output-dir`을 지원한다. `verify <archive>`는 읽기 전용 체크가 아니라 격리 DB 복원 시험을 수행한다. 별도 운영 승인 없이 실행하지 않는다.
- [backup.py](../ops/backup.py): DB dump·PDF 현재/과거 파일·Manifest의 동일 Backup ID 묶음, Lock·.incomplete·저널·Publication·경로/링크/해시 검증. `create --config <file>`, `verify <bundle>`, `restore-plan <bundle>`을 제공한다. create의 기본 서비스 제어는 CONSISTENCY_ADAPTER_UNAVAILABLE로 차단된다.
- [backup_service_control.py](../ops/backup_service_control.py): 종료 의도·소유권·drain·재기동/health 및 독립 복구 예산의 합성 제어 기반. 실제 Docker 어댑터는 없다.
- [backup_external.py](../ops/backup_external.py): DB/PDF 독립 압축 패키지·age 호출 경계·암호화 결과/receipt·저장소 검증 기반. 운영 경로는 STORAGE_ADAPTER_UNAVAILABLE로 차단하며 실제 age/Drive 검증은 미완료다.
- [backup_retention.py](../ops/backup_retention.py): 합성 catalog의 보관·복구 범위·삭제 후보 계산. 실제 삭제는 없고 executable=false다.
- [backup_scheduler.py](../ops/backup_scheduler.py): 합성 순서·실패 이벤트·비활성 launchd XML 생성 함수. 기본 CLI 및 --scheduled-request는 blocked/2이며 실제 백업/압축/외부 전송과 자동 연결되지 않는다.

설계 흐름은 API 정상 종료 증거 확보 → PostgreSQL은 가동 유지 → DB dump·PDF 복사본 확보 → API 재기동·health → 복사본 SHA/Manifest 검증 → 압축·암호화·외부 검증이다. API 종료 코드나 OOMKilled=false만으로 모든 HTTP·비동기 작업·DB commit 완료를 증명하지 않는다. 초기부터 중단된 API 보호, 소유권 확인, 최초 실패와 복구 실패 보존 및 복구 실패 후 Publication 차단을 유지한다.

Spring은 graceful과 단계당 90s를 명시하지만 Compose API stop_grace_period는 30s다. 90초는 전체 종료 시간의 상한이 아니다. 백엔드 종료 증거와 시연 최악 시간을 확인해 Spring·Docker·백업의 시간 예산을 함께 조정해야 하며 현재 값으로 운영 백업이 안전하다고 확정하지 않는다.

Manifest는 파일 목록·크기·SHA·출처·일관성 상태를 연결한다. 검증된 동일 Manifest 바이트를 해시·선택에 사용하며 체크섬은 진본성 인증이나 실제 복구 성공을 뜻하지 않는다. DB 역할·ACL·DB/PDF 참조 관계·빈 장비 복구 및 실제 복구 시간을 별도 검증한다.

### 참고 설계 기준과 우리 팀 운영 승인 경계

아래 시간·보관 기간·Drive·암호화·알림 채널은 **동일 프로젝트의 다른 팀이 진행한 의뢰사 질의응답을 참고한 설계 기준**이다. 우리 팀이 직접 확정받은 정책이나 실제 운영 설정 완료를 뜻하지 않는다. 코드가 기간 입력을 제한하더라도 운영 승인을 대신하지 않는다.

| 구분 | 내용 | 현재 적용 |
| --- | --- | --- |
| 다른 팀 질의응답을 참고한 설계 기준 | 02:30 KST·launchd·상시 가동, 외부 DB 일일 14일·PDF 전체 일일 7일, 월별 6개월 활성화, 외부 암호화, 같은 메신저 채널 | 우리 팀이 의뢰사로부터 직접 확정받은 운영 정책이 아님. 실행·보관·전송 기준은 별도 확인 필요 |
| 실제 담당·설정 범위 추가 확인 | Google Drive 계정·공유 드라이브 권한·실제 스트리밍 경로, 운영 Mac 로그인·Docker 자동 시작 | 다른 팀 답변을 우리 팀의 역할 분담·계정 연결·설정 완료 증거로 사용하지 않음 |
| 팀 내부 제안·추가 확인 | 로컬 7일·최소 보관 수·월간 전체 DB/PDF·기간 경계·삭제 권한 | 코드의 명시 입력 요구를 운영 정책 승인으로 해석하지 않음 |
| 합성 정책 | 테스트 catalog·가짜 종료 증거·가짜 저장소 | 실제 복원 또는 원격 업로드 성공이 아님 |

DB 14일/PDF 7일 분리 보관이면 8~14일 전에는 DB-only일 수 있다. 월간 전체 대상·누락 월·최소 보관 수를 별도 확정하고, 공통 Backup ID 및 receipt로 복구 범위를 구분한다. 다른 팀 질의응답의 구현이나 운영 승인 상태를 이 팀에 전이하지 않는다.

Drive 스트리밍 폴더에 로컬 복사·재읽기 성공은 원격 업로드 완료가 아니다. 원격 증거가 없으면 external_verified=true로 표시하지 않는다. 실제 경로를 추측하지 않고 마운트 검증·키 별도 보관·원격 검증·실패 시 정상 로컬 백업 보호가 선행되어야 한다. 로컬 보관 기간 미확정 상태에서 자동 삭제하지 않는다.

## 디스크 및 로그

| 도구 | 목적·범위 | 기본 실행 | 상태·종료 코드 |
| --- | --- | --- | --- |
| [디스크 감시](../ops/disk_monitor.py) | 명시한 9개 저장소 ID의 파일시스템 용량·위험 이벤트·next_state 생성 | config만 읽고 not_checked/2 | normal=0, warning=1, unknown/not_checked=2, critical=3 |
| [로그 보관 진단](../ops/log_retention.py) | 전용 아카이브의 선언 정책·메타데이터·삭제 후보 제안 | config만 읽고 not_checked/2 | ok=0, policy_gap=1, unknown/not_checked=2, disk_risk=3 |

같은 숫자라도 Health Check의 degraded=3과 의미가 다르다. 운영자가 승인한 경로·임계값·정책 파일을 준비한 뒤에만 실제 로컬 검사 옵션을 사용한다.

```sh
python3 -B ops/disk_monitor.py --config /approved/ops/disk.json
python3 -B ops/log_retention.py --config /approved/ops/log-policy.json

# 별도 승인 후 사용하는 로컬 진단 예시
python3 -B ops/disk_monitor.py --config /approved/ops/disk.json --inspect-local
python3 -B ops/log_retention.py --config /approved/ops/log-policy.json \
  --archive-root /approved/log-archive --inspect-local --format text
```

디스크 사용률은 >= 상한, free는 <= 하한으로 판정한다. 동일 파일시스템 경로를 독립 용량으로 합산하지 않고 APFS 공유 공간·Docker VM 내부 용량을 호스트 관측으로 대체하지 않는다. 임계값은 운영 미확정이며 예시 80/90%를 자동 적용하지 않는다.

저장 상태 버전·식별 불가 위험 보존·동일 파일시스템 복구의 상세 계약은 [디스크 Runbook](../docs/runbooks/disk-monitor.md)에 둔다. 위험을 다른 볼륨 정상 관측으로 해소하지 않는다. 실제 상태 영속화·Lock·outbox·ACK·발송은 미구현이며 notification_sent=false, delivery_verified=false다.

로그의 14일은 UTC 경과 시간이며 mtime < cutoff만 후보로 본다. mtime은 로그 행 시각이 아니고, free < 하한 기준은 디스크 감시의 <=와 다르다. 최종 경로·권한·I/O·deadline 검증 실패 시 후보를 무효화하고, 이전 위험 관측은 unverified_observation으로 남긴다. 상세 marker·경계·제안·종료 코드 계약은 [로그 Runbook](../docs/runbooks/log-retention.md)을 따른다.

실제 로그 수집·일별 회전·삭제·스케줄·알림은 없다. retention_verified 등 운영 보관 검증 플래그는 false, 삭제 제안은 executable=false다. Compose에는 서비스별 14일 보관·회전 옵션이 없으며 실제 daemon driver는 미조회다. API/NLP console, Web stderr warn·access_log off를 운영 수집 완료로 해석하지 않는다. Docker 관리 로그를 직접 지우지 않으며, DB 업무 감사·질문 기록의 보관 정책과 운영 로그 14일을 혼동하지 않는다.

## 장애 대응

아래 조회도 운영 대상·권한을 확인한 뒤 수행한다. 출력에 민감정보가 있을 수 있어 전체 env·Compose config·inspect·로그 원문을 PR/메신저에 붙이지 않는다. 강제 종료·자동 재시도·기존 데이터 삭제를 기본 해결책으로 사용하지 않는다.

| 증상 | 안전한 점검 순서·명령 | 해석·담당자 연결 |
| --- | --- | --- |
| Compose/환경변수 오류 | 공식 실행기 config → 명시 env/프로젝트/필수 키/경로 존재·권한 확인 | --quiet도 실패 이유의 민감한 원문 공유 금지. [PDF 검사](../docs/deployment/api-document-storage-preflight.md) |
| DB 연결 실패 | 같은 파일 조합의 compose ps → DB health → 권한 승인 후 제한 로그 | pg_isready와 SQL·API datasource를 구분. [PostgreSQL](../docs/deployment/postgresql.md) |
| API 시작 실패 | DB healthy·Flyway·이미지 SHA·PDF UID·인증 설정 순서 확인 | 실패 마이그레이션을 임의 수정/재실행하지 않음. [Spring 배포](../docs/deployment/spring-postgres-compose.md) |
| Web 접근 실패 | loopback 포트·API healthy·/healthz·BASE_PATH·이미지 재빌드 여부 확인 | 직접/Edge 접근 경로 구분. [Web 배포](../docs/deployment/react-spring-postgres-compose.md) |
| NLP 로딩/연결 실패 | profile·검토 이미지·소스 Manifest·고정 revision 캐시·자원·시작 유예 확인 | 오프라인 설정을 풀어 자동 다운로드로 우회하지 않음. [NLP 구성](../docs/deployment/nlp-compose-draft.md) |
| HTTPS/Edge 실패 | 별도 project·APP 네트워크·TLS 이름/유효성·peer IP·web.conf 확인 | TLS 검증을 끄거나 신뢰 peer를 넓히지 않음. [N07](../docs/deployment/base-path-https-n07.md) |
| Health unknown/unhealthy | 서비스별 reason·instance·port·deadline·응답 계약 구분 | unknown을 정상으로 처리하지 않음. [Health](../docs/runbooks/service-health-check.md) |
| 디스크 부족 | 명시한 파일시스템 위험/unknown과 실제 VM 범위 확인 → 백업/로그 증가량 협의 | Docker prune·백업 일괄 삭제 금지. [디스크](../docs/runbooks/disk-monitor.md) |
| 백업 실패 | 최초 오류·복구 오류·저널·.incomplete 확인 → 소유권과 API 상태를 담당자가 확인 | 저널만으로 임의 API 기동 금지. [F19](../docs/runbooks/postgresql-backup-restore.md) |
| CI 실패 | 실제 Workflow/Job/Step·이벤트·SHA·러너·Skip/대기·최초 오류 확인 | Required Check Pending·ARM64·자원·취소를 구분. 무조건 재실행하거나 실패 조건을 완화하지 않음 |

특정 서비스 로그가 필요한 경우 앞서 확인한 정확한 Compose 조합에 `logs --tail 100 api` 등 고정 서비스명을 사용한다. 로그 원문에는 개인정보·경로·요청 URL이 있을 수 있으므로 별도 권한 검토·마스킹 후 최소 진단만 공유한다.

## 운영 적용 전 확인 사항

- 실제 macOS ARM64에서 이미지·Compose·UID·socket·NLP wheel/모델·APFS 및 전체 서비스 통합을 검증한다.
- 운영 env·저장 경로·포트·프로젝트·이미지/소스 SHA, 외부 공개·TLS·세션·BASE_PATH를 확정한다.
- 백엔드의 HTTP/문서 작업 drain·DB commit·다른 writer 통제·재기동 복구 증거와 시간 예산을 확인한다.
- 실제 서비스 중단·재기동은 별도 승인 후 격리 환경부터 검증한다. F19 차단을 문서만으로 해제하지 않는다.
- DB/PDF 동일 시점·역할/ACL·빈 장비 복구·전체 소요 시간을 검증한다.
- 암호화 도구/키 관리·Drive 실제 경로/접근·원격 업로드/재읽기 증거·외부 장애 시 로컬 보존을 확정한다.
- 로컬 보관 기간·월간 대상·최소 보관·삭제 권한·실패 보존 정책을 확정한다.
- 다른 팀 질의응답을 참고한 02:30 KST·launchd 등 설계 기준의 우리 팀 채택 여부를 먼저 확인한다. 이후 실행 계정·OS 시간대·로그인/전원·재부팅 후 Docker/Drive·누락 실행 정책을 검증한다.
- 같은 메신저 채널 활용 여부를 우리 팀에서 확인한 뒤 실패 알림 전달/ACK·영속 상태·중복 억제·Lock을 설계하고 실제 발송을 별도 승인한다.
- 디스크 임계값·운영 경로, 로그 수집/회전/14일 보관·장애 보존·개인정보 정책을 합의한다.
- 공유 러너 격리·미검토 소스·외부 DB 접근 승인, ARM64 도구·실자원·Required Check·취소 정리 정책을 확인한다.

## 검증 범위와 관련 문서

### 조사 기준과 변경 이력

- 최신화 조회일: 2026-11-26 KST. 기준 main: [`f63cd25e0acd5ee9352da9fd6fbe54942812f04d`](https://github.com/mungn0603-code/automation-portal/commit/f63cd25e0acd5ee9352da9fd6fbe54942812f04d). 이전 조사일은 2026-11-25 KST, 당시 main은 `c791af27874754d7a2527ba4b12d458c0cd2eff8`였다.
- 최초 가이드 기준 main은 `2ca4d64fa1df0ec0386e8f94bef64c5d1355e58d`다. 당시 조사 이후 Backend 검증·파트 문서와 Web CI 등이 병합되었으므로 과거 증적의 대상 SHA를 현재 main으로 바꾸지 않는다.
- F19 [PR #151](https://github.com/mungn0603-code/automation-portal/pull/151)은 MERGED. 코드 병합과 운영 활성화·실제 복구 성공은 별개다.
- Web CI [PR #154](https://github.com/mungn0603-code/automation-portal/pull/154)는 **MERGED**, 병합 시각 2026-11-26 11:52:27 KST, Merge SHA `f63cd25e0acd5ee9352da9fd6fbe54942812f04d`다. PR HEAD는 `d60b8f7eea21502a0736288622248ff9f3a460d7`이며 현재 main의 Workflow와 대조했다.
- 인프라 문서 [PR #156](https://github.com/mungn0603-code/automation-portal/pull/156)는 **MERGED**, 병합 시각 2026-11-26 11:06:17 KST, Merge SHA `edce99e04d22113afd86855a86f89d9dba7e24fd`다.
- 이 문서 작업은 소스·CLI·링크·구문 대조만 수행했다. 아래 기존 실행 증적을 이번 운영 실행 결과로 표현하지 않는다.

### 실제 조회한 Web CI 증적

2026-11-26 KST 재조회한 리뷰 수정 후 HEAD `d60b8f7eea21502a0736288622248ff9f3a460d7`의 실행 증적:

- [Push Run 45608475387](https://github.com/mungn0603-code/automation-portal/actions/runs/45608475387): Web metadata success, Web lint and build는 Push 조건에 따른 skipped.
- [PR Run 45608487060](https://github.com/mungn0603-code/automation-portal/actions/runs/45608487060): Web metadata 및 Web lint and build success. Configure npm cache·Set up Node.js·Install locked dependencies(npm ci)·Lint·Build root deployment·Build prefixed deployment 각 Step의 success를 확인했다.

### 실행 시점별 CI 증적

아래는 2026-11-26 KST에 기존 로그·Job 결과·Artifact를 재조회한 기록이다. 이번 문서 작업에서 CI나 테스트를 재실행하지 않았다. 시각은 Run 생성 시각(KST)이며 PR HEAD와 실제 checkout된 PR 통합 Commit을 구분한다.

| Run / 생성 시각(KST) | 대상 SHA·이벤트 | 실제 실행 환경 | 확인된 검증 범위·결과 |
| --- | --- | --- | --- |
| [Web PR 45608487060](https://github.com/mungn0603-code/automation-portal/actions/runs/45608487060), 2026-11-25 20:52:47 | PR HEAD d60b8f7eea21502a0736288622248ff9f3a460d7, checkout f323ed766e870a4c2a96e0a3b6bc46c9e02369b4 | 공통 self-hosted Linux, metadata mac-runner-1 / build mac-runner-4, Node 22.22.0 | metadata·npm ci·lint·루트 및 /portal/ 빌드 success. NODE_OPTIONS와 임시 NPM_CONFIG_CACHE 전달 로그 확인 |
| [Web Push 45608475387](https://github.com/mungn0603-code/automation-portal/actions/runs/45608475387), 2026-11-25 20:52:43 | d60b8f7eea21502a0736288622248ff9f3a460d7, push | 공통 self-hosted Linux, mac-runner-3 | metadata success, build skipped는 의도된 Push 조건 |
| [PostgreSQL 45740957921](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921), 2026-11-26 11:13:23 | PR #160 HEAD 4e68c45d91fdf71bc43d4ae807a307d14590141f, checkout ace08f02de5ee76b9201ee501ad7137d54a6df90 | 공통 self-hosted Linux, DB/Flyway mac-runner-1, Java 21 컨테이너 | Backend JUnit 1,919/1,919 통과, 실패·오류·Skip 0. 인프라 1,533건 중 1,532 통과·1 Skip, 실패·오류 0. Compose·Flyway·격리 백업/복원·영속성 검증 success |
| [NLP 45740957909](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957909), 2026-11-26 11:13:23 | 위 PR #160 HEAD·동일 checkout, pull_request | 공통 self-hosted Linux ARM64, mac-runner-2, Python 3.12.16 | pytest 60 통과. 모델 없는 테스트이며 실제 모델 전체 Compose 검증이 아님 |
| [main Source Integrity 45745282879](https://github.com/mungn0603-code/automation-portal/actions/runs/45745282879), 2026-11-26 11:52:30 | f63cd25e0acd5ee9352da9fd6fbe54942812f04d, push | 공통 self-hosted Linux, mac-runner-3 | NLP source integrity Job success. 모델·Docker 없는 inventory/hash 및 합성 회귀 |

PostgreSQL Run의 [JUnit Artifact 15081701556](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921/artifacts/15081701556)(spring-postgres-test-reports) XML 집계로 1,919건을 대조했고 인프라 수치는 실행 로그의 Ran 1533 / OK (skipped=1)로 확인했다. 성공 Artifact에도 Scheduler의 Clock 관련 NullPointerException이 남아 있다. 테스트 재실행 성공이나 이 Run의 성공을 테스트 격리 문제 해결로 해석하지 않는다.

최신 main SHA에서 확인한 것은 위 Source Integrity 실행이다. Backend·NLP·Web 전체 검증을 최종 main에서 새로 실행한 것이 아니며, 러너 이름의 mac 표기는 운영 macOS 검증 증거가 아니다.

아래 Run과 SHA는 수정 전 과거 검증 기록으로 보존한다.

[실패 Run 45570719738](https://github.com/mungn0603-code/automation-portal/actions/runs/45570719738), HEAD 0c7b6a78…는 Job env에서 허용되지 않는 runner.temp 컨텍스트로 Workflow validation failure가 발생해 Job 0개였다. npm·빌드는 실행되지 않았다. 이후 수정 및 아래 성공 기록과 구분한다.

[PR #154의 pull_request Run](https://github.com/mungn0603-code/automation-portal/actions/runs/45572757623), HEAD 3a823a34…:
Web metadata 및 Web lint and build 모두 success. 후자는 Set up Node.js·npm ci·Lint·Build root deployment·Build prefixed deployment 각 Step의 success를 직접 확인했다. 실행 러너는 mac-runner-4, 공통 라벨 3개다. 러너 이름만으로 macOS/ARM64 실행을 단정하지 않는다.

[브랜치 Push Run](https://github.com/mungn0603-code/automation-portal/actions/runs/45572080212)은 metadata success, Web lint and build는 이벤트 조건에 따른 skipped다. PR 체크 총 7 success/1 skipped에는 이 Push 결과가 함께 포함되어 있어, 건수만으로 PR 빌드 성공을 추정하지 않았다. 이 증적은 Docker 이미지·브라우저·운영 macOS 통합 성공을 뜻하지 않는다.

**구현됨:** 공식 Linux/WSL 생성 사전 검사, Compose healthcheck, 표준 라이브러리 상태/디스크/로그 진단, F19 합성 제어·무결성·비실행 보관 계획, CI 정의.

**실제 실행 증거 있음:** 위 표의 Web npm ci·lint·두 BASE_PATH 빌드, PostgreSQL 격리 백업·복원/영속성, Backend JUnit 및 모델 없는 NLP pytest. 기존 상세 문서의 기록도 각각 명시한 과거 SHA·환경의 증거다. DB/PDF 통합 백업은 합성 제어·가짜 저장소 검증이며 실제 운영 일관성 백업·복원을 증명하지 않는다.

**미완료/미검증:** 실제 운영 F19 자동화·복원·Drive·launchd·메신저, 지속 로그 수집·회전/삭제, 주기적 디스크 알림, native macOS/ARM64 전체 모델 통합, 실제 취약점 검사·LICENSE/NOTICE 감사.

백업 Runbook도 다른 팀 질의응답 참고 기준·코드 입력 제약·우리 팀 운영 승인 여부를 구분한다. 실제 채택·운영 적용은 별도 확인하며 참고값을 확정 정책으로 승격하지 않는다.

기존 Runbook의 초기 SHA·“미병합/미구현”은 당시 기록이며, 후반 보완과 이 가이드의 기준 SHA를 함께 확인한다. **우리 팀 운영 Mac 자동 로그인은 확인 근거가 없어 추가 확인이 필요하다.** 재부팅 후 Docker Desktop·Google Drive 자동 시작과 실제 동작도 별도 검증 대상이다.

[tests/infra 안내](../tests/infra/README.md)는 과거 개인 경로·고정 시험 수와 실제 Docker 시험 명령을 포함한다. 전체 unittest 수집에 실제 Docker 호출 경로가 섞여 있으므로 “모든 테스트가 합성·안전”하다고 가정하지 않는다. 문서 검증은 운영 명령 실행 없이 소스 인자·상대 링크·정적 계약으로 수행한다.

### 관련 문서

- [전체 서비스 실행·복구](../docs/deployment/compose-fullstack-n87.md)
- [PostgreSQL 개발 구성](../docs/deployment/postgresql.md)
- [Spring/PostgreSQL](../docs/deployment/spring-postgres-compose.md), [React/Spring/PostgreSQL](../docs/deployment/react-spring-postgres-compose.md)
- [PDF 저장소 사전 검사](../docs/deployment/api-document-storage-preflight.md)
- [NLP Compose·모델 준비](../docs/deployment/nlp-compose-draft.md), [소스 무결성](../docs/deployment/nlp-source-integrity.md)
- [NLP 격리 시험](../docs/deployment/nlp-isolated-runtime-test.md), [HTTP 스텁 시험](../docs/deployment/nlp-stub-docker-test.md)
- [BASE_PATH·HTTPS·Edge](../docs/deployment/base-path-https-n07.md)
- [서비스 Health Check](../docs/runbooks/service-health-check.md)
- [PostgreSQL·F19 백업/복구](../docs/runbooks/postgresql-backup-restore.md)
- [로그 보관](../docs/runbooks/log-retention.md), [디스크 감시](../docs/runbooks/disk-monitor.md)
- [의존성 취약점 입력·결과 기반](../docs/runbooks/dependency-security.md)
- [NLP 권한](../docs/runbooks/nlp-permissions.md), [D03 검증](../docs/runbooks/d03-validation.md)
- [N12 후속 계획](../docs/licenses/n12-followup-plan.md)
