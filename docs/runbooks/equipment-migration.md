# 장비 이전 및 빈 장비 복구 절차

## 목적과 적용 범위

기존 장비의 DB·PDF·NLP 데이터와 실행 구성을 보존하면서 신규 장비에 서비스를 재구성하기 위한 운영 계획이다. **실제 운영 장비 이전·빈 장비 복구 리허설은 아직 수행하지 않았다.** 아래 체크리스트는 완료 실적이 아니다.

기준 소스는 2026-11-26 조회 main `834f67a9d6de5a729318d7fdff1396d4b0dd5388`다. PR #162의 문서 최신화는 조회 당시 OPEN이며 읽기 전용으로 참고했다. 해당 Commit을 병합하지 않았다. [인프라 개요](../../infra/README.md), [공식 실행 절차](../deployment/compose-fullstack-n87.md), [백업 Runbook](postgresql-backup-restore.md)을 함께 사용한다. 기존 문서의 과거 SHA·시험 기록을 이 기준의 운영 검증으로 바꾸지 않는다.

운영 대상 M1/16GB/macOS와 과거 Linux/WSL AMD64 시험 환경을 구분한다. 공식 실행기는 현재 Linux/WSL 로컬 Docker socket·POSIX UID를 검사한다. **native macOS의 socket·경로·UID가 검증되지 않으면 실제 이전 실행을 보류한다.** 검사 우회로 지원됐다고 처리하지 않는다.

## 이전 대상과 보존 단위

경로는 외부 env와 승인된 설정으로 결정한다. 아래 변수는 이름이며 실제 운영 경로나 비밀값이 아니다.

| 대상 | 실제 위치·결정 방식 | 영속성·이전 필요 | 확보·재생성 방식 | 검증 | 비밀값·실패 영향 |
| --- | --- | --- | --- | --- | --- |
| PostgreSQL 업무 데이터·감사 로그 | POSTGRES_DATA_DIR → /var/lib/postgresql/data, PostgreSQL 17 | 필수 영속 데이터 | 검증된 custom pg_dump·메타데이터. 가동 중 데이터 디렉터리 단순 복사를 논리 백업 대신 사용하지 않음 | 격리 복원·스키마/데이터 지문·업무 표본·시퀀스 | 개인정보 포함. 누락 시 업무·감사 기록 유실 |
| Flyway 스키마 이력 | 같은 DB의 flyway_schema_history, apps/api/src/main/resources/db/migration | DB와 함께 필수 | DB dump의 이력과 해당 이미지/SQL 소스 함께 보존 | 적용 버전·checksum·성공 여부 대조 | 이력 강제 수정 금지. 불일치 시 API 기동 실패 |
| 업로드 PDF·과거 버전 | API_DOCUMENTS_HOST_DIR → /data/documents | 필수 영속 데이터 | DB와 같은 쓰기 중단 구간의 전체 snapshot. classpath/seed 원본과 구분 | 상대 경로·크기·SHA-256·DB 문서/버전 참조 대조 | 문서 민감정보. DB만 복원하면 파일 참조 손실 가능 |
| NLP 문서 색인 자료 | NLP_DATA_HOST_DIR/docs, 컨테이너 /data/docs/*.json | 보존 우선 | 추출 페이지 JSON 전체 보존. 시작 시 다시 임베딩하지만 원본 문서의 자동 재등록 완료를 보장하지 않음 | doc_id·문서 수·참조 관계·검색 표본 | 문서 내용 포함. 누락 시 검색 누락 |
| NLP 지식 revision | NLP_DATA_HOST_DIR/kb, /data/kb/current.json 및 revision 디렉터리 | 현재 지식 상태 필수 | 포인터와 revision을 같은 snapshot으로 확보 | /health의 kb_revision과 Spring DB revision 비교 | 업무 지식 포함. 혼합 revision이면 잘못된 답변 가능 |
| NLP 모델 캐시 | NLP_MODELS_HOST_DIR → /models | 재준비 가능, 시간·용량 예산 필요 | 검증 캐시 이전 또는 승인 후 새 빈 경로에서 정식 초기화 | 고정 모델명·revision·파일 목록·크기·SHA | HF 자격증명 포함 여부 별도 검토. 그대로 배포 금지 |
| 캐시 완료 Manifest | /models/ax-nlp-cache-complete.json | 캐시와 같은 세트 필요 | 캐시 초기화 도구가 생성. 수동 성공 표식 작성 금지 | 정식 check로 실파일과 대조 | 단독 복사로 모델 준비 완료 아님 |
| 시드 지식·문서 | NLP_KB_HOST_DIR → /kb RO, seed/dummy-pack 및 배포 입력 | 버전 보존 | 해당 소스 snapshot·승인된 원본 파일 | 해시·소스 SHA·선택 intent_definitions.yaml 확인 | /data/kb의 최신 내용을 seed로 대체하지 않음 |
| 외부 env | Git 밖 승인된 파일, application.env.example·nlp.env.example은 이름 예시 | 안전하게 재구성 | 비밀 전달 경로로 별도 이관, 대상 장비 경로·Origin 재설정 | 변수명·필수값 존재만 확인, 원문 출력 금지 | 비밀번호·토큰. 누락 시 기동/외부 연동 실패 |
| 서비스 이미지·소스 | API_IMAGE·WEB_IMAGE·NLP_IMAGE, Git SHA·플랫폼·이미지 ID/Digest | 재현 가능한 버전 필수 | 승인된 아키텍처별 이미지 확보. 이미지 전달/빌드 방식은 팀 확정 필요 | 태그와 실제 ID/Digest·OS/CPU 대조 | floating tag만으로 원본 버전 보존 불가 |
| Nginx 설정 | apps/web/nginx.conf 또는 WEB_NGINX_CONFIG, infra/proxy | 실행 구성 보존 | 승인한 설정 snapshot, BASE_PATH와 Web 산출물 일치 | config·/healthz·접두사·프록시·쿠키 확인 | 잘못된 경로/신뢰 peer는 접속 장애 |
| HTTPS 인증서·개인키 | N07_CERT_FILE·N07_KEY_FILE 및 승인된 Edge 설정 | 별도 보안 관리 | 키는 일반 데이터/공유 보고서와 분리, 대상 권한 설정 | 도메인·유효기간·체인·키 접근 권한, 값 출력 금지 | 개인키 유출·TLS 실패 |
| 외부 API·메신저 설정 | SPECIAL_DAY_API_KEY·DISCORD_WEBHOOK_URL·SLACK_WEBHOOK_URL | 별도 보안 관리 | 대상 환경 허용·담당자 확인, 키 교체 여부 결정 | 승인 후 제한된 기능 시험, 중복 발송 방지 | API 키·Webhook 비밀. 이 문서 작성에서는 발송 없음 |
| 백업·운영 설정 | 운영자가 지정한 backup_root·외부 경로·진단 config | 설정·필요 복구본 보존 | 운영 합의한 보관본과 무결성 증거, 암호화 키는 분리 | Backup ID·receipt·SHA·복구 범위 대조 | 복사 성공은 Drive 원격 검증 아님 |
| 운영 로그·진단 상태 | 명시적 설정 경로, 현재 수집/영속화 범위 확인 필요 | 필요 기간·민감정보 정책 확인 | 기존 증적은 보호, 미구현 상태 저장을 이전 완료로 취급하지 않음 | 경로·기간·실제 파일 존재·관측 시각 | 로그 민감정보·사고 조사 근거 손실 |

NLP 근거는 [main.py](../../nlp/app/main.py)의 saved_kb·시작 시 JSON 로딩·index/삭제·지식 포인터 교체와 [NLP 배포 가이드](../deployment/nlp-compose-draft.md)다. 임베딩은 시작 시 재생성하지만, PDF → 추출 JSON → DB 색인 상태의 일괄 재구축·삭제 복구는 담당자 시연이 필요하다. 재생성 가능하다는 이유로 기존 /data를 폐기하지 않는다. PostgreSQL/pgvector 기반 벡터 저장은 현재 사용하지 않는다.

## 이전 전 준비와 실행 승인

| 준비 | 확인·통과 조건 | 미충족 시 |
| --- | --- | --- |
| 장비·도구 | OS·CPU·Docker/Compose·Python 버전 기록. Python 호스트 도구 3.10 이상, Compose !reset·--wait 지원 확인 | 설치·호환성 담당자 검증 후 재계획 |
| Mac 호환성 | M1 ARM64 이미지·NLP wheel·모델·socket·UID·bind 검사, 실제 장비에서 사전 리허설 | Linux/WSL 성공을 전용하지 않고 이전 보류 |
| 자원 | DB/PDF/NLP·이미지·백업·압축/암호화·스트리밍 캐시를 포함한 여유 공간·메모리 예산 | 기존 백업/캐시 삭제로 확보하지 않음 |
| 이미지·설정 | 실행 소스 SHA, 이미지 플랫폼·ID/Digest, Compose 파일 순서·env 버전·BASE_PATH 기록 | floating tag만 있으면 복귀 이미지 확보 |
| 네트워크 | project명·포트 충돌 없음, loopback과 외부 접속 경로·TLS·Origin·DNS 전환 담당 구분 | 외부 공개를 임의 변경하지 않음 |
| 계정·권한 | API UID/GID 10001:10001의 PDF 접근, 분리된 DB/PDF/NLP 경로, 좁은 허용 루트·보호 루트 | 권한·경로를 운영 담당자가 준비 |
| 승인 | 중단 일정·쓰기 차단 주체·전환 시점·복귀 기준·허용 데이터 손실·책임자 기록 | 승인 전 데이터 확보/복원 명령 실행 금지 |
| 복귀 자원 | 기존 장비·이미지·설정·원본 snapshot 보존, 새 장비와 동시 쓰기 금지 방식 합의 | 이전 시작 보류 |

자원 기준은 API 기본 768m/CPU 2, Web 128m/CPU 0.5이며 NLP 메모리·CPU·시작 유예는 명시 입력한다. DB·Edge에는 해당 Compose의 명시적 한도가 없다. 이것은 충분한 자원이라는 판정이 아니다. 이미지 빌드·배포 전달 방식과 운영 Mac 자동 로그인·Docker/Drive 자동 시작은 별도 확인한다.

## 기존 장비에서 일관된 복구 세트 확보

1. 승인된 조회로 서비스 project·컨테이너·이미지·마운트·DB 버전·Flyway 상태·문서 수를 기록한다. env 전체·로그 개인정보는 보고서에 넣지 않는다.
2. 신규 HTTP 요청과 비동기 색인·PDF 삭제·지식 동기화 등 **모든 DB/PDF/NLP 쓰기 주체**를 식별한다. 다른 클라이언트·스케줄러가 없다는 근거도 필요하다.
3. 운영 승인된 정상 종료/쓰기 차단 절차로 HTTP·백그라운드 파일 처리·DB commit 완료를 확인한다. PostgreSQL은 dump 동안 가동한다. API 종료 코드 0/143 또는 OOMKilled=false만으로 drain 완료를 확정하지 않는다.
4. NLP의 관리 요청·지식 갱신까지 멈춘 상태를 확보한 후 같은 기준 시점의 DB dump·메타데이터, PDF 현재/과거 파일, NLP docs·kb와 포인터·시드 snapshot을 확보한다. 단일 DB dump의 일관성은 외부 파일까지 보장하지 않는다.
5. 승인된 운영자가 [PostgreSQL 백업 절차](postgresql-backup-restore.md)를 따른다. Compose 파일·project·외부 env를 명시하며 기본 개발 DB를 오선택하지 않는다. 파일 확보/전송은 별도 승인 도구로 수행하고 원본을 수정하지 않는다.
6. 공통 이전 세트 ID, 소스 SHA·이미지, 각 구성의 생성 시각·상대 경로·크기·스트리밍 SHA-256·누락/제외·쓰기 차단 증거를 기록한다. DB dump와 .dump.json을 함께 보관한다. 체크섬은 진본성·복구 성공의 증거가 아니다.
7. 링크·경로 이탈·특수 파일·하드 링크·복사 중 변경과 새 파일 추가/삭제를 검토한다. 원본과 복사본을 분리하고 접근 권한을 제한한다. 실패·부분 세트는 정상 복구본으로 등록하지 않는다.
8. 승인된 안전 전송 후 대상 복사본을 재검증한다. 비밀값·키는 별도 보안 채널을 사용하며 키 복구 가능성을 별도 확인한다. 검증 전 원본·기존 백업·기존 모델 캐시를 정리하지 않는다.

F19는 Lock·Manifest·경로 보호·복구 저널·합성 순서를 제공하지만 기본 create는 CONSISTENCY_ADAPTER_UNAVAILABLE, 외부 처리는 STORAGE_ADAPTER_UNAVAILABLE로 차단된다. 보관 계획은 executable=false, 스케줄 CLI는 blocked/2다. 이를 해제하거나 fake 증거로 운영 세트를 만들지 않는다. 기존 API 종료 유예 30s와 Spring 단계당 90s는 별도 예산이며 실제 drain·최악 시간 검증이 선행되어야 한다.

02:30·DB 14일/PDF 7일·월별 6개월·Drive·launchd는 다른 팀 의뢰사 Q&A 참고 기준이다. 우리 팀의 이전 중단 일정·RPO/RTO·보관/삭제 권한으로 자동 확정하지 않는다.

## 신규 장비의 격리 복구와 기동

### 복구 승인 관문

- 데이터가 없는 독립 경로·project·접근 제한 네트워크를 준비한다. 기존 장비의 DB/PDF와 같은 경로를 재사용하지 않는다.
- 먼저 신뢰할 수 있는 dump의 SHA·메타데이터를 확인하고 기존 도구의 **격리 복원 시험**을 수행한다. `postgres.py verify`는 DB 생성·복원·재생성·정지를 수행하므로 읽기 전용 검사가 아니다.
- 도구는 PostgreSQL 17 및 테스트 DB에 맞춰져 있다. **임의 운영 DB로 restore하는 CLI는 제공하지 않는다.** 검증된 테스트 DB를 바로 운영 DB로 승격시키지 않는다. 글로벌 역할·소유권·ACL·확장·운영 계정·DB 이름과 권한을 포함한 실제 신규 운영 DB 복원 계획을 DB 담당자가 별도 작성·승인해야 한다.
- custom dump는 pg_restore 대상이다. 운영 DB 덮어쓰기·Flyway clean·기존 디렉터리 덮어쓰기 명령은 이 가이드에서 제공하지 않는다. 승인된 PostgreSQL 17의 새 DB 복원, 참조/시퀀스/권한 검증을 마치기 전 API를 시작하지 않는다.
- PDF의 동일 세트와 과거 버전을 독립 경로에 복구하고 DB 참조·파일 해시·UID를 확인한다. 초기 재기동 시 스케줄러가 데이터를 변경할 수 있어 검수용 DB·파일도 운영본과 분리한다.
- NLP /data/docs와 /data/kb 전체를 복구하고 current.json의 대상 revision을 함께 검사한다. NLP revision이 DB보다 새로우면 조사한다. 비어 있거나 오래된 경우의 Spring 재전송은 별도 승인된 재생성 시험으로 확인한다. 포인터 삭제나 강제 revision 변경으로 맞추지 않는다.

### 캐시·이미지 준비

[정식 캐시 초기화·검증](../deployment/nlp-compose-draft.md)을 따른다. 새 캐시는 **독립** infra/compose/nlp-cache-init.yaml·profile nlp-cache-init의 initialize가 완료 Manifest를 만들고 check가 revision·실파일 SHA를 검증한다. 완료된 캐시를 이전했다면 승인된 offline check를 수행한다. 기존 캐시에 initialize를 다시 실행하지 않는다.

NLP README의 모델 다운로드만으로 완료 Manifest가 만들어지지 않는다. Manifest를 수동 생성하지 않으며 HF 토큰을 캐시와 함께 옮기지 않는다. 앱 overlay는 pull_policy=never, HF_HUB_OFFLINE=1이다. 캐시 검사 성공은 실제 모델 로딩·검색 성공과 별개다. API/Web/NLP 승인 이미지가 대상 장비에 준비돼 있어야 하며 아래 --no-build가 이미지를 만들어 주지 않는다.

### 공식 실행 예시

**향후 승인된 Linux/WSL 격리 환경용 템플릿이며 이번 작업에서 실행하지 않았다.** /approved 아래는 실제 존재하는 승인 경로로 모두 바꾼다. 저장소 루트에서 실행하며 env는 Git 밖에 둔다. COMPOSE_FILE·COMPOSE_ENV_FILES·COMPOSE_PROFILES·DOCKER_HOST·DOCKER_CONTEXT의 의도치 않은 override를 해제한다. config는 조용한 구성 검사만 하며 PDF 권한 검사를 대체하지 않는다.

격리 복원본을 처음 기동하기 전에 Git 밖 외부 env 파일에서 `DISCORD_WEBHOOK_URL`과 `SLACK_WEBHOOK_URL`을 빈 값으로 설정한다. 복구 검증과 운영 승인이 완료되기 전까지 운영 채널의 웹훅을 사용하지 않는다.

```sh
python3 -B infra/scripts/application_compose.py \
  --project-name ax-migration-check --env-file /approved/private/application.env \
  --nlp config
```

DB 복원·PDF/NLP 복구·권한 및 캐시 검증과 기동 승인이 완료된 뒤에만 다음 템플릿을 사용한다.

```sh
python3 -B infra/scripts/application_compose.py \
  --project-name ax-migration-check --env-file /approved/private/application.env \
  --allowed-root /approved/pdf-only \
  --protected-root /approved/backups --protected-root /approved/development \
  --nlp up db api web nlp --detach --no-build --wait --wait-timeout 300
```

--nlp는 command 앞에 둔다. 적용 순서는 compose.yaml → infra/compose/ci.yaml → infra/compose/application.yaml → infra/compose/nlp.yaml, profile nlp다. NLP 미사용 시 --nlp와 서비스 nlp를 함께 제외하고 NLP overlay를 로드하지 않는다. 보호 루트는 실제 모든 개발·백업 경로를 반복 지정한다. 루트 Compose만 실행하면 DB만 시작된다.

DB host port는 위 조합에서 제거된다. API는 db healthy, Web은 api healthy 이후 시작하며 API→NLP 시작 의존성은 없다. Web 기본 접속은 실행 장비의 http://localhost:18081, API는 명시 API_HOST_PORT다. 외부 접속·HTTPS는 [N07 절차](../deployment/base-path-https-n07.md)와 별도 승인된 Edge project로 구성한다. BASE_PATH·브라우저 Origin·SESSION_COOKIE_SECURE·인증서를 함께 맞춘다.

healthcheck는 상태 관측이다. restart: unless-stopped는 종료한 프로세스의 재시작 정책이며 unhealthy만으로 자동 재시작하지 않는다. 공식 실행기는 stop/ps/restart를 지원하지 않으므로 관리 명령은 기존 실행 가이드의 동일 project·파일 조합을 확인한다. 무조건 재시작하거나 PDF 사전 검사를 우회하지 않는다.

## 이전 완료 검수 및 접속 전환

| 확인 항목 | 확인 방법 | 기대 결과 | 실패 시 조치 |
| --- | --- | --- | --- |
| 버전·구성 | 승인 SHA·플랫폼·Digest·mount·env 이름 대조 | 승인한 조합과 일치 | 기동/전환 보류, 원본 기록 대조 |
| DB 스키마·데이터 | 격리 지문·업무 표본·시퀀스 비교 | 선택한 snapshot과 일치 | 백업/복원 원인 조사, 운영 덮어쓰기 금지 |
| Flyway | 이력 버전·checksum·API 기동 로그 검토 | 해당 이미지 migration과 일치 | [DB 이관 안내](../database/v2-migration.md), 백엔드 담당 검토 |
| PDF·문서 버전 | DB 참조·해시·파일 수·조회/뷰어 표본 | 현재/과거 문서 접근·권한 정상 | 같은 세트 여부 재확인, 새 업로드 보류 |
| 로그인·권한 | 역할별 승인된 시험 계정 | 허용/거부 정책과 일치 | 공개 전환 금지, API 담당 확인 |
| 과정·할 일·완료·확인 이력 | 실제 핵심 업무 시나리오와 DB 결과 | 누락·중복·잘못된 권한 없음 | DB/PDF 분기 여부 조사 |
| 물어보기 | 실제 모델 로딩·kb_revision·문서 권한·질의 표본 | 올바른 revision·출처·권한 | NLP/Backend 협의, 스텁 성공으로 대체 금지 |
| 공휴일·메신저 | 키 존재·일정·시간대 검토, 별도 승인된 연동 시험 | 의도한 대상·채널·중복 방지 | 기존·신규 장비 동시 스케줄 금지 |
| Health Check | [상태 도구](service-health-check.md)와 DB/HTTP/모델 점검 | 필수 서비스 healthy/0 및 업무 확인 | unknown/2·unhealthy/1·degraded/3을 구분해 조사 |
| 재시작·영속성 | 별도 승인된 격리 재기동 후 DB/PDF/NLP 대조 | 세트·데이터 유지 | 전환 중단, 원본 보존 |
| HTTPS·접속 경로 | 인증서·BASE_PATH·정적 파일·API·쿠키 검토 | 승인된 URL에서 전체 흐름 정상 | Edge·Origin·설정 복귀 |
| 로그·디스크 | [로그 진단](log-retention.md)·[디스크 진단](disk-monitor.md) 범위 확인 | 미확인/위험을 정상으로 승격하지 않음 | 자동 삭제/실제 알림 성공으로 간주하지 않음 |
| 전후 데이터 일치 | 공통 세트 ID·시각·해시·업무 결과·제외 목록 대조 | 승인된 복구 시점·손실 범위 만족 | 전환 보류, 담당자 승인 재확인 |

모든 검수 결과와 승인 후 접속 경로를 전환한다. 새 장비가 쓰기를 받기 전에 기존 장비의 쓰기·배치·메신저를 차단했다는 증거를 확보한다. 단순 DNS 전환은 기존 접속·백그라운드 작업을 차단하지 않는다. API 메모리 세션은 이전되지 않으므로 재로그인 영향을 안내한다.

## 이전 실패 시 복귀

1. 신규 전환과 외부 공개를 중단하고 신규 장비의 사용자/배치 쓰기를 차단한다. 실패 시점·작업 ID·변경/복구 세트·진단을 비밀값 없이 보존한다.
2. 기존 장비의 원본 데이터·이전 이미지·설정이 손상되지 않았는지 확인한다. 원본 정리나 신규 데이터를 원본에 덮어쓰지 않는다.
3. **신규 장비가 아직 쓰기를 받지 않았다면** 기존 장비를 유일한 writer로 복구할 수 있는지 승인받고 접속 경로·배치를 순서대로 되돌린다.
4. **신규 장비에서 쓰기가 발생했다면** DB/PDF/NLP 변경분을 별도 보존한다. 기존 장비를 즉시 재개하면 신규 이력 유실·분기가 생긴다. 업무/DB 담당자가 데이터 통합 또는 승인된 RPO의 시점 복구를 결정할 때까지 양쪽 쓰기를 막는다.
5. 한 장비만 쓰기 가능한 상태임을 확인하고 Health Check·로그인·업무·문서 검수 후 운영 재개한다. 메신저·공휴일 갱신·백업 스케줄도 중복 실행되지 않는지 확인한다.

## 빈 장비 복구 리허설 기록 양식

다음은 **미실행 양식**이다. 성공·소요 시간을 미리 채우지 않는다. 과거 CI의 DB 격리 복원 시간을 빈 장비 전체 복구 RTO로 사용하지 않는다.

| 항목 | 실제 실행 후 기록 |
| --- | --- |
| 실행 날짜·작업/세트 ID | 미실행 |
| 작업자·검수자·승인자 | 미실행 |
| 장비·OS·CPU 아키텍처·RAM·Docker/Compose/Python | 미실행 |
| 소스 SHA·이미지 ID/Digest·DB 버전 | 미실행 |
| 백업 크기·DB 행/테이블·PDF/NLP 수·제외 대상 | 미실행 |
| 복구 시점·승인 RPO/RTO·중단 허용 시간 | 미확정 |
| 시작·종료 시각·시간대 | 미실행 |
| 준비·전송·검사·DB·PDF·NLP·기동·검수별 시작/종료/소요 | 미실행 |
| 전체 복구 시간·실제 서비스 중단 시간 | 미실행 |
| 검수표 결과·증적 경로·에러·조치 | 미실행 |
| 전환/복귀 여부·신규 데이터 손실 여부·최종 승인 | 미실행 |

## 근거와 남은 검증

- CLI·데몬/PDF 보호: [application_compose.py](../../infra/scripts/application_compose.py), [PDF 사전 검사](../deployment/api-document-storage-preflight.md).
- Compose·변수: [application](../../infra/compose/application.yaml), [NLP](../../infra/compose/nlp.yaml), [env 예시](../../infra/compose/application.env.example), [NLP env 예시](../../infra/compose/nlp.env.example).
- 캐시: [initializer](../../infra/scripts/nlp_cache_init.py), [독립 Compose](../../infra/compose/nlp-cache-init.yaml), [소스 무결성](../deployment/nlp-source-integrity.md).
- 복원 범위: [postgres.py](../../ops/postgres.py), [DB 문서](../database/README.md), [NLP 저장 구조](../../nlp/docs/architecture.md).
- 과거 실제 CI: [Run 45740957921](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921), 2026-11-26 KST, PR #160 HEAD 4e68c45d…의 checkout ace08f02…에서 PostgreSQL·Flyway·격리 백업/복원·영속성 검증 성공. Backend 1,919 통과, 인프라 1,533 중 1 Skip. 운영 Mac·전체 이전 성공 증거가 아니다.
- [NLP CI Run 45740957909](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957909)는 같은 PR 통합 소스에서 모델 없는 60건 통과 기록이다. 실제 모델·이전 데이터 복구 검증으로 확대하지 않는다.

후속 작업은 운영 Mac 호환성, 모든 writer 통제, 신규 운영 DB 복원/권한 계획, 실제 모델·문서/지식 재생성, 키/이미지 전달, 접속 전환·복귀 리허설과 실측 시간 기록이다.
