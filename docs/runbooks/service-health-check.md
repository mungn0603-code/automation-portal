# 통합 서비스 Health Check

이 문서는 **합성 테스트로 검증한 구현 계약**이다. 실제 Docker·DB·HTTP·NLP·Edge 운영 검증은 수행하지 않았다. 기준 소스는 main `72627f2b1d3c5ed1002820d6fa1fb7afec811db1`이다.

운영 가용성과 강한 응답 출처 인증을 분리한다. 승인된 로컬 Docker endpoint, 정확한 project/service, 단일 컨테이너, 로컬 포트 바인딩, probe 전후 동일 인스턴스·상태 및 HTTP 계약이 모두 맞으면 제한된 운영 가용성을 healthy로 판정할 수 있다. origin_verified는 실제 호스트 HTTP 어댑터에서 계속 false이며 upstream 신원이나 업무 기능 정상까지 의미하지 않는다. 실제 운영 실행은 미검증이다.

## 목적과 범위

`ops/service_health.py`는 기존 Compose healthcheck를 변경하지 않고 컨테이너 상태, 서비스 응답, 연결 상태를 분리해서 보고한다. 자동 시작·종료·재시작·복구·삭제·알림 기능은 없다. Python 3.10 이상 표준 라이브러리만 사용한다.

기존 `infra/scripts/application_compose.py`는 생성·실행 도구이며 상태 조회 명령이 없다. 이 도구는 해당 실행기를 호출하지 않는다. `ops/postgres.py`의 백업·복구도 호출하지 않는다. `check_document_storage.py`의 쓰기 probe 및 임시 컨테이너 생성은 건강 상태 점검에 사용하지 않는다.

## 기존 계약과 한계

| 대상 | 기존 계약 | 새 도구의 검사 | 판정 범위 |
| --- | --- | --- | --- |
| DB | Compose pg_isready | 컨테이너·Docker health·pg_isready·선택적 SELECT 1 | readiness와 SQL 연결을 별도 기록 |
| API | /api/auth/me의 비인증 401 | JSON code=UNAUTHENTICATED까지 확인 | 사용자 로그인·DB 연결 증거가 아님 |
| Web | /healthz 200 | 본문 ok, HTML과 BASE_PATH의 assets 참조 | JS 파일 다운로드·브라우저 기능은 미검증 |
| NLP | /health status=ok와 fingerprint | 기존 프로세스에 같은 계약으로 GET | 검색·모델 품질·Spring 연결은 미검증 |
| Edge | 별도 Compose, Docker health 없음 | TLS 검증을 유지한 HTTPS HTML 제공 | 전체 헤더·쿠키·리다이렉트 정책은 별도 검증 |

근거:
- [DB Compose](../../compose.yaml), [애플리케이션 Compose](../../infra/compose/application.yaml), [NLP overlay](../../infra/compose/nlp.yaml)
- [공식 실행기](../../infra/scripts/application_compose.py), [기존 PostgreSQL 도구](../../ops/postgres.py)
- [문서 저장소 검사](../../infra/scripts/check_document_storage.py)
- [API 인증 컨트롤러](../../apps/api/src/main/java/com/team1/portal/domain/auth/controller/AuthController.java), [세션 처리](../../apps/api/src/main/java/com/team1/portal/domain/auth/session/AuthSession.java)
- [Web Nginx](../../apps/web/nginx.conf), [Web 빌드 설정](../../apps/web/vite.config.ts)
- [NLP health](../../nlp/app/main.py), [Edge Compose](../../infra/proxy/edge-compose.yaml), [N07 설정 생성기](../../infra/proxy/render_n07.py)

API의 비인증 요청은 사용자 DB 조회 전에 거절될 수 있다. 그러므로 DB의 SELECT 1 성공과 API의 401 성공을 합쳐도 API→DB 연결을 증명하지 않는다. PDF 접근은 쓰기 없는 공식 점검 계약이 없어 not_checked로 남긴다.

## 실행 승인과 설정

기본 실행은 **검사하지 않으며 unknown/종료 코드 2**를 출력한다. 실제 검사는 운영자가 명시적 대상과 접근 권한을 확인한 뒤 별도로 승인해야 한다. 아래 명령은 사용법 예시이며 실제 운영에서 실행하지 않았다.

설정 파일은 저장소 밖에서 작성한다. 비밀번호·토큰·DB URL·웹훅·환경변수 원문은 넣지 않는다. 예시 프로젝트명과 포트는 실제 값이 아니다.

```json
{
  "project": "ax-demo",
  "base_path": "/",
  "access_mode": "direct",
  "api_port": 18080,
  "web_port": 18081,
  "db_sql": true,
  "nlp_enabled": false,
  "nlp_required": false,
  "edge_enabled": false,
  "edge_required": false,
  "timeout_seconds": 3,
  "deadline_seconds": 45
}
```

```sh
# 비실행: 설정 검증과 not_checked 결과만 출력
python -B ops/service_health.py --config /approved/config/health.json

# 별도 승인 이후에만 실행할 예시
python -B ops/service_health.py --config /approved/config/health.json --execute-local
python -B ops/service_health.py --config /approved/config/health.json --execute-local --format text
```

임의 URL·SQL·명령·서비스명·대상 IP는 설정할 수 없다. project는 명시적으로 지정하며 다른 프로젝트를 탐색해 자동 선택하지 않는다. 활성 서비스별 인스턴스가 여러 개면 임의 선택하지 않고 unknown으로 처리한다. 이 도구에는 Compose 파일이나 env 원문을 읽는 기능이 없으며 Compose render 결과도 수집하지 않는다.

API와 Web 포트는 1~65535 정수이며 생략하면 해당 HTTP 검사는 unknown이다. 실제 컨테이너의 8080/tcp가 지정한 127.0.0.1 호스트 포트에 바인딩됐는지 먼저 검사한다. wildcard 바인딩은 승인된 로컬 전용 경로로 간주하지 않는다.

## NLP와 Edge

DB·API·Web은 항상 필수다. NLP·Edge는 명시적으로 enabled=false인 경우에만 disabled다. enabled=true지만 누락되면 장애이며 선택 서비스는 전체 degraded, 필수 서비스는 unhealthy가 된다.

NLP 활성화 시 다음을 추가한다.

```json
{
  "nlp_enabled": true,
  "nlp_required": false,
  "nlp_startup_grace_seconds": 600
}
```

600초는 **예시**이며 측정된 시작 시간이 아니다. 실제 Compose 시작 유예 예산을 확인해 1~7200초 범위로 명시해야 한다. starting은 유예 안에서는 unknown, 유예 초과는 unhealthy다. 시작 시각이 잘못됐으면 unknown이다. polling·재시도·기동·모델 import는 없다.

NLP는 호스트 포트가 공개되지 않으므로 식별된 기존 컨테이너에서 고정 Python 표준 라이브러리 GET을 수행하는 설계다. 모델 코드를 import하지 않는다. 이 docker exec 경로도 이번 작업에서 실행하지 않았다.

Edge는 별도 project를 지정하고 app project와 같으면 거부한다.

```json
{
  "base_path": "/portal/",
  "access_mode": "edge",
  "edge_enabled": true,
  "edge_required": true,
  "edge_project": "ax-demo-edge",
  "edge_port": 18443,
  "edge_server_name": "portal.example",
  "edge_ca_file": "/approved/certificates/demo-ca.pem"
}
```

이는 앞선 기본 설정에 병합해 사용할 예시다. edge_ca_file은 선택이며 없으면 시스템 CA를 사용한다. 지정할 때는 절대 경로의 일반 인증서 파일(최대 1MiB)을 사용한다. 인증서 경로는 출력하지 않는다. TLS 검증 비활성 옵션은 없다.

TCP 목적지는 항상 127.0.0.1이다. server_name은 TLS SNI·인증서 이름·Host 검증용이며 외부 DNS 목적지로 사용하지 않는다. 해당 컨테이너의 8443/tcp 로컬 바인딩을 먼저 확인한다. 이 바인딩과 TLS 호스트 검증만으로 응답 컨테이너 또는 프록시 upstream의 프로젝트를 인증하지 않는다. 인증서를 신뢰할 수 없으면 TLS_FAILED다.

N07은 Web 직접 접근을 Edge peer로 제한할 수 있다. 이 경우 access_mode=edge로 Web 응답과 Web→API 계약을 HTTPS Edge 경유로 점검한다. 결과의 access_mode가 측정 경로를 나타내며 직접 Web 연결을 검증했다고 표현하지 않는다.

| 모드 | Web health | Web HTML | Web→API |
| --- | --- | --- | --- |
| direct, BASE_PATH=/ | /healthz | / | /api/auth/me |
| direct, BASE_PATH=/portal/ | /healthz | /portal/ | /api/auth/me |
| edge, BASE_PATH=/portal/ | /portal/healthz | /portal/ | /portal/api/auth/me |

Edge의 Docker healthcheck 부재는 not_checked/HEALTHCHECK_ABSENT로 남기고 전체 Edge 필수 검사에서 제외한다. TLS·HTML 검사 성공을 Docker healthcheck 성공으로 기록하지 않는다. API 자체 HTTP는 항상 별도 로컬 API 포트의 /api/auth/me를 사용한다.

## DB 검사 계약

고정 pg_isready 명령은 readiness만 확인한다. 고정 SELECT 1은 컨테이너 내부의 POSTGRES_USER/POSTGRES_DB/POSTGRES_PASSWORD 환경변수를 사용한다. 비밀번호를 호스트 명령 인자로 확장하거나 출력하지 않는다. psql -X, ON_ERROR_STOP, 읽기 전용 transaction 기본값, statement_timeout=2000, PGCONNECT_TIMEOUT=2를 사용한다.

SELECT 1 성공은 해당 PostgreSQL 인증 설정에서 연결과 SQL 실행이 성공했다는 뜻이다. trust 인증 설정이라면 비밀번호 정확성까지 검증한 것은 아니다. Spring datasource 값과의 일치도 미검증이다. db_sql=false이면 필수 SQL 검사가 not_checked라서 전체 healthy가 될 수 없다.

DDL·DML·마이그레이션·백업·복구는 없다. 원격 Docker selector 환경변수가 있거나 Docker context가 승인된 로컬 unix socket/npipe 형식이 아니면 검사 전에 중단한다. Docker context 판정은 로컬 daemon 설정 자체의 신뢰성을 인증하는 기능은 아니다. 확인한 로컬 endpoint를 이후 명령의 --host로 고정하고 Docker selector 환경변수를 매번 검사하며 자식 환경에서 제거한다.

## 상태와 종료 코드

| 전체 상태 | 종료 코드 | 의미 |
| --- | --- | --- |
| healthy | 0 | 정의된 모든 필수 검사 충족, 활성 선택 서비스와 Web→API 검사 충족 |
| unhealthy | 1 | 필수 서비스 또는 필수 검사에 확인된 장애 |
| unknown | 2 | 필수 검사 unknown/not_checked 또는 설정·대상 검증 실패 |
| degraded | 3 | 필수 서비스 계약은 충족하지만 활성 선택 서비스 또는 Web→API 검사에 문제 |

우선순위는 필수 unhealthy → 필수 unknown/not_checked → 선택 서비스/검사 문제 → healthy다. 빈 필수 검사 목록, 필수 DB/API/Web 누락, 필수 서비스 disabled는 unknown이며 정상으로 집계하지 않는다. disabled는 명시적 비활성화만 뜻한다. HTTP timeout·연결 거부·도구 오류는 신뢰 가능한 응답을 확보하지 못한 unknown으로 표시한다. 응답이 왔지만 계약이 다른 경우 unhealthy다. 실행 중이어도 Docker unhealthy·OOM·restarting은 정상으로 처리하지 않는다.

API→DB, API→NLP, API→문서 저장소는 검증할 수 있는 애플리케이션 계약이 없어 별도 unknown/not_checked다. 이 연결 상태는 숨기지 않지만 정의된 필수 health 계약에는 포함하지 않는다. 운영 요구가 해당 연결 검증을 필수로 요구한다면 본 도구의 healthy만으로 배포를 승인하면 안 된다.

## 결과 데이터 계약

최상위 필드:
- schema_version=1, reason: 정상 수집 시 null, CLI 오류 시 고정 오류 코드
- started_at, finished_at: UTC ISO 시각
- duration_ms: monotonic 기준 소요 시간
- project, access_mode, base_path: 명시한 로컬 대상과 접근 경로
- status, exit_code: 위 집계 정책
- services: db/api/web/nlp/edge별 enabled, required, status, container, checks
- container: id, status, health, exit_code, restart_count, oom_killed, started_at만 기록
- checks: status, reason, elapsed_ms 및 HTTP 검사 시 http_status/contract_status. 선택적인 required=false는 Edge의 미설정 Docker health 검사에만 사용. HTTP 결과는 origin_verified/origin_level, container_response_association, tls_peer_verified, fingerprint_match를 별도 기록한다. 출처와 로컬 바인딩 연관성 증거가 모두 없으면 HTTP_ORIGIN_UNVERIFIED/unknown이다.
- connections: 서비스 간 연결별 status와 reason
- unverified: 미검증 범위 고정 목록
- assessment: availability_contracts_only 범위, 로컬 host/daemon 신뢰 전제, 강한 출처 인증·업무 기능·F19 재기동·정상 종료·DB/PDF 일관성·원자적 snapshot 미검증 플래그
- license_review_complete=false: 라이선스 감사와 무관한 도구이며 완료를 주장하지 않음

CLI 설정 오류·중단·예상하지 못한 예외에도 같은 최상위 필드를 유지한다. 이때 project/access_mode/base_path는 null, services/connections는 빈 객체, status=unknown, exit_code=2이며 원래 예외를 출력하지 않는다.

다음은 출처가 통제된 모의 어댑터를 사용한 전체 출력의 일부인 **합성 예시**다.

```json
{
  "schema_version": 1,
  "status": "healthy",
  "exit_code": 0,
  "connections": {
    "api_db": {"status": "unknown", "reason": "NO_READ_ONLY_APPLICATION_CONTRACT"},
    "api_documents": {"status": "not_checked", "reason": "NO_NONMUTATING_STORAGE_CONTRACT"}
  },
  "license_review_complete": false
}
```

컨테이너 환경변수·mount 원본 경로·inspect 전체·응답 본문·진단 stderr·TLS 인증서·비밀값은 출력하지 않는다. HTTP 본문은 제한 안에서 필요한 필드만 검사하고 버린다. 고정 사유 코드만 출력하며 예외 메시지는 출력하지 않는다.

## 시간·출력·자원 제한

순차 검사이며 자동 재시도는 0회다. 컨테이너 전후 확인까지 합친 probe의 기본 timeout 3초(설정 1~10초), 전체 deadline 45초(1~120초)다. deadline 이후 새로운 검사는 실행하지 않는다. 종료 시 소유 프로세스 회수를 위해 최대 약 2초의 추가 대기가 발생할 수 있다. OS/Docker 자체가 응답하지 않을 경우의 엄격한 wall-clock 보장은 실제 검증이 필요하다.

- 설정 JSON: 최대 16KiB, 중복 키·잘못된 UTF-8 거부. 설정/CA의 UNC·네트워크·Windows 장치 네임스페이스 경로는 파일 접근 전에 거부
- HTTP 본문: 최대 64KiB, header: 최대 16KiB, wire 응답: 최대 80KiB
- 프로세스 stdout: 최대 128KiB, stderr는 저장하지 않음
- HTTP: IPv4 127.0.0.1 고정이며 IPv6/mapped IPv6/사용자 지정 URL은 입력 계약에 없음. 고정 GET, redirect 거부, proxy 환경변수 미사용, cookie/Authorization 미전달, 압축 응답 거부
- subprocess: host shell=False, 고정 argv. DB 컨테이너 내부 shell은 고정 명령만 사용
- 정리: 생성한 child/process group만 종료. 기존 컨테이너·파일·캐시·다른 프로세스 정리 없음

Docker CLI 종료가 컨테이너 exec 프로세스 종료까지 보장하지는 않는다. DB probe는 내장 timeout을 사용하고 NLP probe는 Python alarm을 사용한다. Docker 내부 exec 잔류, Windows 자식 프로세스 계층, Linux process group 및 socket 취소의 실제 동작은 별도 검증이 필요하다. 도구 자신이 강제 종료되면 finally 수행도 보장되지 않는다.

## 장애 대응

| 사유 | 운영자 확인 |
| --- | --- |
| CONTAINER_MISSING / AMBIGUOUS | 명시 project·서비스·replica 확인. 자동 선택하지 않음 |
| NOT_RUNNING / RESTARTING / OOM_KILLED | 별도 승인된 로그 조사 및 자원 확인. 도구는 재기동하지 않음 |
| STARTING / NLP_STARTUP_GRACE_EXCEEDED | 실제 모델 준비 시간·Compose 유예 예산 확인 |
| SQL_SELECT_RESULT 실패 | DB 인증·가용성 별도 조사. 비밀값을 출력하지 않음 |
| HTTP_CONTRACT_FAILED | 지정 경로·예상 401 코드·BASE_PATH 확인 |
| TLS_FAILED / TARGET_BINDING_MISMATCH | 로컬 포트·인증서 신뢰·Edge 접근 경로 확인 |
| DEADLINE_EXCEEDED / COMMAND_TIMEOUT | 부하·daemon 응답 조사. 자동 재시도하지 않음 |
| unknown / not_checked | 필요한 증거 확보 후 재평가. 정상으로 간주하지 않음 |

## F19에서 재사용 가능한 범위

함수 collect의 모의 가능한 adapter 경계를 재사용하여 백업 전 DB/API 상태, 재기동 이후 API의 제한된 응답 복구를 확인할 수 있다. API를 의도적으로 중단한 구간은 전체 필수 서비스 집계가 unhealthy일 수 있으므로 DB 개별 검사 결과를 사용해야 한다.

호스트 응답의 contract_status=healthy만으로 재기동 검증 완료를 선언할 수 없다. 실제 응답 출처 확인 계약은 후속 작업이다. HTTP 응답 성공·종료 코드·OOMKilled=false로 HTTP drain, background drain, 다른 writer 차단, DB·PDF 일관성 또는 정상 종료를 증명하지 않는다. F19 서비스 제어 어댑터의 별도 증거 계약을 유지한다. F19 파일과 기존 운영 차단은 수정하지 않았다.

## 검증과 운영 도입 조건

합성 테스트는 FakeAdapter·모의 runner·메모리 HTTP 응답만 사용한다. 실제 Docker·DB·HTTP 운영 endpoint 접근은 금지한다. Windows와 WSL 테스트 결과는 작업 보고에서 구분하고 macOS 실측과 혼동하지 않는다.

```sh
python -B -m unittest discover -s tests/infra -p test_service_health.py
```

기존 PostgreSQL CI Infrastructure syntax는 ops와 tests/infra Python AST를 검사하므로 신규 파일도 구문 범위에 들어간다. 기존 무거운 CI가 이 unittest를 수집하는 것은 아니다. 이번에는 Workflow를 추가하거나 변경하지 않는다.

실제 운영 도입 전 필요 사항:
1. 승인된 project·포트·BASE_PATH·NLP 필수 여부 및 시작 유예 확인
2. 로컬 Docker context와 최소 읽기/exec 권한 검토
3. DB 읽기 전용 probe 및 NLP 컨테이너 exec의 별도 승인
4. Edge 인증서·로컬 바인딩·trusted peer 경로 확인
5. Windows/WSL/macOS 실제 Docker Desktop 및 ARM64에서 제한된 검사 검증
6. timeout·큰 응답·중단·컨테이너 교체 경합·프로세스 회수 검증
7. API→DB/NLP/문서 저장소 실제 통합 검증은 담당자와 별도 수행

체크 결과는 순간 관측이다. 각 DB/NLP/HTTP probe 전후에 project·service·ID·시작 시각·재시작 횟수·상태·포트를 재조회하며 달라지면 INSTANCE_CHANGED/unknown이다. 복수 컨테이너·이전 잔류 인스턴스도 임의 선택하지 않는다. 조회 사이의 A→B→A 교체나 로컬 포트 재바인딩을 원자적으로 차단하지는 못하므로, 안정된 스냅샷과 응답 내용 일치만으로 HTTP 출처를 확정하지 않는다. Edge→Web 및 Web→API upstream도 다른 프로젝트가 아닌지 증명할 현재 계약이 없다. 신뢰할 수 있는 로컬 관리자와 daemon을 전제로 한다. 실제 서비스 정상 여부와 운영 준비 완료를 합성 테스트만으로 선언하지 않는다.

## 최종 코드 검토 보완

- 호스트 응답 출처 미증명: HttpObservation으로 계약 결과와 대상 신원을 분리한다. 실제 어댑터에는 origin_verified를 설정하는 우회 옵션이 없다.
- 교체·재시작 경합: 모든 실제 probe에 전후 스냅샷 검사를 적용한다. 실패·timeout 후에도 예산 내에서 재확인을 시도하며, 예산 소진 시 검증 완료로 처리하지 않는다.
- 빈 집계: 필수 검사가 없거나 DB/API/Web 계약이 누락되면 unknown이다.
- HTML 오판: HTMLParser로 실제 html/script/link 태그를 확인한다. 주석, 다른 태그의 링크, 외부 base/asset, 중복 속성, 경로 이탈·인코딩 asset을 정상으로 인정하지 않는다. 참조 존재만 검사하며 asset 파일을 가져오지 않는다.
- timeout: 전후 확인·명령·HTTP가 하나의 probe 예산을 공유한다. TLS 준비 이후 예산이 소진됐다면 요청을 전송하지 않는다.
- 오류 스키마: 성공·실패의 최상위 데이터 구조를 유지하며 원래 오류 문자열은 출력하지 않는다.

NLP fingerprint는 기본적으로 비어 있지 않은 문자열 계약만 검사한다. 선택적인 nlp_expected_fingerprint를 승인된 비밀 아닌 식별자(ASCII 영숫자/밑줄/점/콜론/하이픈, 1~128자)로 지정하면 matched/mismatch를 별도 기록하며 불일치는 endpoint 실패다. 미지정은 unverified이고 실제 값은 출력하지 않는다. 일치해도 모델 가중치·검색 품질 검증은 아니다. 시작 유예는 즉시 상태 분류용 예산이며 준비 완료를 polling하지 않는다. 운영 가용성 healthy는 가능하지만 F19 재기동 검증 완료를 확정하지 않는다.

SIGKILL·호스트 장애·Windows 하위 프로세스·Docker exec 잔류·프로세스 그룹 재사용 경합·소켓 취소는 실제 환경 검증이 남아 있다. 합성 테스트는 이 경계를 운영에서 검증한 증거가 아니다.

## 운영 가용성과 출처 인증의 분리 계약

기존 계약은 호스트 HTTP 출처 미증명만으로 항상 unknown이었다. 변경 계약은 다음 증거를 함께 확보할 때만 OPERATIONAL_CONTRACT_MET/healthy를 허용한다.

1. prepare에서 허용된 로컬 Docker endpoint를 확인하고 이후 CLI 대상을 고정한다.
2. 명시 project/service의 단일 전체 컨테이너 ID와 running/health 상태를 확인한다. OOM·restarting·Docker unhealthy는 허용하지 않는다.
3. 지정 호스트 127.0.0.1 포트가 해당 컨테이너의 8080/tcp 또는 Edge 8443/tcp에 매핑됐는지 확인한다.
4. HTTP 직전·직후 ID, project/service, started_at, restart_count, 상태, health, 포트 snapshot이 일치해야 한다.
5. 고정 경로·Content-Type·상태 코드·본문 계약을 충족해야 한다. API 401/UNAUTHENTICATED는 정상 미인증 응답이다. Web healthz는 text/plain/ok, HTML은 BASE_PATH의 자산 참조 계약을 각각 검사한다.

healthy의 의미는 신뢰하는 로컬 관리자·호스트·Docker daemon 아래의 운영 가용성이다. 실제 어댑터는 origin_verified=false/origin_level=unverified를 유지하고 container_response_association=stable_local_binding으로 관측 연관성만 표시한다. 단순 응답 또는 준비되지 않은 어댑터의 응답은 이 증거를 충족하지 않는다. 별도의 설정값으로 origin_verified를 켤 수 없다.

동일 응답을 위장하는 프로세스, Docker 설정을 조작할 수 있는 관리자, A→B→A 교체 및 검사 직후 포트 탈취는 현재 snapshot 방식으로 배제하지 못한다. 적대적인 로컬 호스트를 가정한 출처 인증이 필요하면 이 healthy를 승인 근거로 사용하지 말고 별도 격리·인증된 응답 또는 인스턴스 결합 계약을 확보한다. TLS peer 검증은 인증서의 이름·체인을 확인하며 컨테이너/upstream 신원까지 인증하지 않는다.

미검증 관측은 unknown이다. 운영 연관성 증거가 있으나 응답 계약이 틀리면 unhealthy이며, 이는 해당 endpoint 경로의 장애 관측이지 원인 서비스나 공격자 식별이 아니다. 필수 서비스 unknown은 healthy를 막고, 활성 선택 서비스 문제 및 Web API proxy 실패는 degraded다. 확인된 필수 장애는 다른 unknown보다 우선한다. Web 자체 응답 성공과 API proxy 성공을 합치지 않는다.

DB readiness, SELECT 1, API의 미인증 응답, Web 정적 참조, NLP 준비 상태, TLS는 각기 별도 증거다. 자산 참조만으로 자산 다운로드를 증명하지 않으며, fingerprint 문자열 일치도 모델 품질이나 파일의 진본성을 인증하지 않는다. 최상위 assessment와 unverified 목록은 전체 healthy일 때도 이러한 제한을 유지한다.

F19는 이 결과로 제한된 endpoint 가용성 관측을 보조할 수 있다. 재기동 의도·소유권·예상 인스턴스와의 결합·종료/문서 drain·다른 writer 차단·정상 종료·DB/PDF 일관성은 별도 제어 계약이 필요하다. f19_restart_verified/shutdown_verified/db_pdf_consistency_verified는 항상 false이며 기존 F19 차단을 해제하지 않는다.

실제 운영 검증은 승인 후 올바른 project·포트·BASE_PATH에서 정상, 컨테이너 누락/교체/재시작, 잘못된 바인딩·내용·Content-Type, proxy 장애, TLS 실패 및 timeout을 각각 확인한다. 결과의 가용성 상태와 origin_verified=false가 함께 유지되는지 확인한다. 이번에는 이 절차를 실행하지 않았다. macOS/ARM64, 실제 Docker Desktop, 자식 프로세스 정리·exec 잔류 역시 미검증이다.

## HTTP 3xx의 공통 판정

실제 local_http → decode_http → check_response 경로에서도 정상적으로 파싱하고 크기·인코딩·본문 완전성 검사를 통과한 HTTP 3xx는 REDIRECT_REFUSED/unhealthy다. Location을 반환하거나 따라가지 않고 추가 요청을 만들지 않는다. 필수 endpoint의 3xx는 전체 unhealthy, 선택 서비스의 3xx는 기존 집계 규칙에 따라 degraded다. Web API proxy의 3xx는 Web 자체 가용성과 분리한다.

연결 실패·상태줄/헤더 파싱 실패·불완전한 본문·timeout·본문/헤더/wire 상한 초과·지원하지 않는 인코딩은 신뢰 가능한 응답 계약을 확인하지 못한 unknown이다. 따라서 상태줄에 3xx가 있다는 사실만으로 크기 제한이나 파싱 실패를 무시하지 않는다. 정상 API 401/UNAUTHENTICATED 및 Web 200 계약과 종료 코드는 유지한다. 실제 네트워크 대신 가짜 소켓을 사용해 수신·파싱·공통 판정·집계까지 회귀 검증한다.
