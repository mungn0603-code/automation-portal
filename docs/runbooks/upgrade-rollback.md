# 업그레이드·롤백 절차

## 목적과 검증 경계

Web/API/NLP 이미지, DB 스키마, 환경변수·Compose·프록시와 PostgreSQL 버전 변경 시 데이터를 보존하고 실패 시 복귀를 판단하는 절차다. **자동 업그레이드·무중단/Blue-Green 배포·운영 롤백은 구현·실증 완료가 아니다.** 운영 실행은 승인된 격리 리허설 이후 수행한다.

기준은 2026-11-26 조회 main `834f67a9d6de5a729318d7fdff1396d4b0dd5388`다. PR #162는 조회 당시 OPEN이며 문서 정정만 참고했다. 이 문서는 [인프라 README](../../infra/README.md), [장비 이전](equipment-migration.md), [백업 Runbook](postgresql-backup-restore.md)의 상세 계약을 대체하지 않는다.

## 변경 유형과 위험

위험도는 준비 우선순위이며 실제 운영 위험 승인 결과가 아니다. 여러 유형이 섞이면 가장 엄격한 데이터·호환성 조건을 적용한다.

| 변경 유형 | 주요 위험 | 필수 확인 | 현재 지원·검증 경계 |
| --- | --- | --- | --- |
| Web 단독 | 캐시·asset·BASE_PATH·API 계약 불일치 | 루트/접두사 빌드, nginx·프록시·API 호환성, 이전 산출물 | CI npm ci/lint/두 빌드 있음. 운영 버전 전환 미검증 |
| API | 인증·세션·worker·DB/PDF 쓰기 변경 | schema 호환성·정상 종료·이미지·환경변수·핵심 업무 | Java 21/Spring Boot 4.1.2, CI 및 격리 시험 있음. 운영 롤백 미검증 |
| NLP 서비스·모델 | 토큰·소스/모델 Manifest·revision·추출/임베딩 호환성 | 이미지·고정 모델·완료 캐시·docs/kb 포인터·검색 평가 | 캐시/소스 검사·모델 없는 CI와 스텁 시험. 실제 Mac 전체 모델 전환 미검증 |
| Flyway 스키마 | 기존 앱 역호환 불가·DB 변경·데이터 손실 | SQL checksum·적용 이력·기존 데이터 이관·복구 시점 | CI의 순방향 migration/격리 복원. 자동 down migration 없음 |
| Compose·env·프록시 | 잘못된 mount·포트·비밀값·자원·Origin | 파일 순서·보호 루트·config --quiet·쿠키/TLS | 공식 생성기의 제한 CLI만 지원. 운영 자동 배포 없음 |
| PostgreSQL 17 내 마이너 | 이미지·확장/클라이언트·재시작 영향 | release notes·실제 patch 버전·Digest·정상 정지·격리 복구 | postgres:17은 floating tag. 특정 patch 업그레이드 시험 없음 |
| PostgreSQL 메이저 | 저장 형식·SQL/확장·드라이버 호환성 변경 | 별도 새 cluster·이관 방식·복귀 DB·애플리케이션 회귀 | 기존 도구 PostgreSQL 17 고정 검증. pg_upgrade/다른 major 전환은 미구현·미검증 |

PostgreSQL은 pgvector를 사용하지 않는다. 같은 major의 minor는 저장 형식이 호환되지만 release notes와 실행 조합을 먼저 검증한다. major 변경은 새 cluster로 논리 이관 또는 별도 검증된 전용 절차가 필요하다. 본 프로젝트에 자동 major 업그레이드가 있는 것으로 해석하지 않는다([PostgreSQL 17 업그레이드 문서](https://www.postgresql.org/docs/17/upgrading.html)).

## 변경 전 준비

1. 변경 전후 Git SHA·API/Web/NLP 이미지 태그·플랫폼·실제 이미지 ID/Digest를 기록한다. Node 22·Nginx stable·postgres:17 등 floating tag는 동일 버전 보존 증거가 아니다. 로컬 빌드 이미지에 registry Digest가 없으면 이미지 ID·빌드 입력·전달 artifact 해시를 함께 보존한다.
2. 현재 DB의 실제 PostgreSQL 버전·Flyway 버전/checksum·업무 데이터 규모·문서/과거 버전·NLP kb_revision을 기록한다. 기존 승인 이미지·설정과 복구 세트를 보존한다.
3. 변경되는 env의 **이름·필수 여부·기본값·의미**를 비교한다. 실제 값은 Git 밖 별도 권한 파일에 관리한다. POSTGRES_DB/USER/PASSWORD 및 배포 시 생성되는 SPRING_DATASOURCE_URL/USERNAME/PASSWORD 관계를 대조한다.
4. API_DOCUMENTS_HOST_DIR·POSTGRES_DATA_DIR·NLP_MODELS_HOST_DIR·NLP_DATA_HOST_DIR·NLP_KB_HOST_DIR의 경로·권한·분리를 확인한다. 모델 캐시와 데이터 경로를 버전 전환 대상으로 혼동하지 않는다.
5. API·Web·NLP 인터페이스, Flyway SQL과 이전 앱의 DB 호환성, PDF 파일 형식·문서 버전 참조·NLP 추출/모델 호환성을 담당자와 검토한다. 새 API 시작은 Flyway와 background worker 실행을 유발할 수 있다.
6. [장비 이전의 일관된 세트 확보](equipment-migration.md#기존-장비에서-일관된-복구-세트-확보)에 따라 DB/PDF/NLP를 같은 기준 시점으로 확보한다. 체크섬과 격리 복원·업무 기능 검수는 별개다. 정상 백업도 원격 업로드·복구 검증 전 자동 삭제하지 않는다.
7. 메모리·디스크에 이전/신규 이미지·독립 DB/PDF/NLP 복사본·암호화 임시본·Drive 캐시 공간을 포함한다. 부족하면 작업을 보류하며 기존 백업/캐시를 무조건 정리하지 않는다.
8. 작업자·승인자·변경창·허용 중단·복귀 결정 시각·RPO/RTO·실패 기준을 확정한다. 업그레이드 이후 신규 쓰기를 허용할 시점과 이후 롤백 시 데이터 조정 책임자를 정한다.

현행 F19는 합성 제어·검증 기반이다. CONSISTENCY_ADAPTER_UNAVAILABLE·STORAGE_ADAPTER_UNAVAILABLE·스케줄 blocked/2를 우회해 운영 백업이 완료됐다고 기록하지 않는다. DB 14일/PDF 7일·월별 6개월·02:30·launchd·Drive는 다른 팀 Q&A 참고값이며 이번 작업의 운영 승인 기준이 아니다.

## 승인 후 업그레이드 순서

아래는 실제 운영 실행 이력이 없는 단계별 계획이다. Mac에서 공식 실행기의 socket·UID·이미지 ARM64 조건이 충족되지 않으면 진행하지 않는다.

1. 승인된 변경 대상·이전 버전·백업·복귀 경로를 검수한다. 실제 서비스 중단 권한과 writer 목록이 없으면 시작하지 않는다.
2. 격리 환경에서 신규 이미지·설정·복구 복사본으로 먼저 시험한다. API 시작 전 DB 초기 상태·기대 migration 목록을 확인한다. 다른 장비나 스케줄러가 운영 쓰기를 계속하지 않도록 통제한다.
3. 정상 종료 요청·HTTP drain·문서 처리·DB commit·비동기 삭제·지식 동기화 완료를 검증한다. API 종료 유예 30s와 Spring 단계당 90s의 차이는 해결된 것으로 가정하지 않는다. 강제 종료·timeout이면 일관성 성공을 인정하지 않는다.
4. PostgreSQL을 유지한 상태로 검증 가능한 DB dump와 PDF/NLP 세트를 확보한다. 기존 이미지·설정·원본을 보존하고 실패 시 변경을 중단한다.
5. 승인된 신규 이미지·env·Nginx/TLS 설정을 준비한다. Flyway 이력과 SQL이 충돌하면 원인을 조사하며 적용된 migration 파일을 수정하거나 clean/repair로 통과시키지 않는다.
6. [공식 실행기](../../infra/scripts/application_compose.py)로 구성을 조용히 확인한 뒤, [장비 이전의 공식 실행 예시](equipment-migration.md#공식-실행-예시)와 같은 인자/파일 순서로 승인된 기동을 수행한다. 명령을 중복해서 자동 반복하지 않는다.
7. API 시작 시 Flyway 순방향 적용·Hibernate validate 결과를 확인한다. API는 DB healthy, Web은 API healthy 이후 시작한다. NLP는 선택 profile이며 API 시작 의존성으로 보호되지 않는다.
8. 서비스별 Health Check, 인증·권한·문서/과거 버전·핵심 업무·NLP revision/질의를 검사한다. 재시작·데이터 영속성은 승인된 격리 환경에서 검증한다.
9. 검수 후 단일 writer와 접속 경로를 확정하고 운영을 재개한다. 관찰 기간·추가 백업·로그/디스크 점검 책임을 기록한다. API 재기동은 메모리 세션을 잃을 수 있어 재로그인을 안내한다.

공식 file 순서는 compose.yaml → infra/compose/ci.yaml → infra/compose/application.yaml → 선택 infra/compose/nlp.yaml이며 --nlp가 profile을 선택한다. config는 내부적으로 config --quiet를 사용한다. up에는 --no-build·--wait·--wait-timeout 300을 사용하는 기존 템플릿이 있지만 300초는 운영 성공 보장·확정 timeout이 아니다. 실행기는 stop/restart·임의 이미지 교체·DB 복원을 자동화하지 않는다. 이미지 빌드·태그·전달과 서비스 종료는 담당자가 승인된 기존 절차를 선택한다.

## 롤백 판단 관문

| 발생 상황 | 즉시 판단·조치 |
| --- | --- |
| 기동·Flyway·Hibernate 실패 | 운영 쓰기/전환 보류, 실패 SQL·적용 상태·최초 오류 기록. DB 변경 여부부터 조사 |
| Health unknown/2·unhealthy/1·degraded/3 | 서비스별 reason·필수/선택 범위 확인. 정상으로 승격하거나 timeout을 임의 증가하지 않음 |
| 주요 API·로그인·권한·과정·할 일 실패 | 업무 검수 실패로 전환 중단, API 담당 확인 |
| PDF 누락·버전/파일 참조 불일치 | 신규 업로드/교체/삭제 차단, 공통 세트와 DB/PDF 시점 조사 |
| NLP 소스/캐시·실제 모델·revision 실패 | offline/Manifest 검사 우회 금지, 토큰·모델·docs/kb·권한 흐름 분리 조사 |
| 데이터 유실·중복·신구 분기 | 양쪽 쓰기 차단, 변경 후 데이터 보존, 복구 시점·조정 계획 승인 |
| 자원 부족·외부 연동 실패 | 위험을 기록하고 서비스 전환 재평가. 전역 정리·무조건 재실행 금지 |

healthy/0은 설정된 검사 계약 통과일 뿐 전체 업무 정상 보장이 아니다. API의 정상 401은 DB 쿼리 성공을 증명하지 않으며 NLP /health도 검색 품질을 보장하지 않는다. restart: unless-stopped는 프로세스 종료 후 정책이며 unhealthy만으로 자동 복구하지 않는다.

## 상황별 롤백

### A. 스키마 변경이 없는 애플리케이션 복귀

- 실제로 DB·데이터 형식이 바뀌지 않았는지 이력과 코드로 확인한다. migration 파일이 없는 변경도 worker·PDF·NLP가 데이터를 바꿀 수 있다.
- 신규 버전 쓰기를 차단하고 **이전 이미지가 현재 DB/PDF/NLP 데이터와 호환됨을 검증한 경우에만** 이전 이미지 ID/Digest와 설정으로 복귀한다.
- 공식 실행기의 PDF 사전 검사를 유지한다. 태그가 같다는 이유로 이전 바이너리라고 단정하지 않는다.
- 승인된 Health·업무·문서 검수 후 유일한 운영 writer로 재개한다. 쓰기 이후 데이터 변경이 있으면 D 또는 B의 시점 복구 검토도 필요하다.

### B. Flyway 스키마 변경이 있는 복귀

- 현재 flyway_schema_history와 실제 객체·commit 결과를 확인한다. 실패했다고 모든 DDL/비트랜잭션 작업이 자동 원복됐다고 단정하지 않는다.
- **이전 이미지 재배포는 DB down migration이 아니다.** 자동 역실행·자동 rollback CLI를 가정하지 않는다. 이전 앱과 새 schema가 호환되면 그 조합을 격리 검증하고 승인받는다.
- 호환되지 않으면 백엔드가 검토한 forward fix 또는 검증된 변경 전 DB/PDF/NLP 세트의 시점 복구를 선택한다. 단순히 Flyway 이력을 삭제하거나 적용 SQL checksum을 바꾸지 않는다.
- 먼저 새 독립 PostgreSQL 17 테스트 DB에서 신뢰할 수 있는 dump를 격리 복원·업무 검수한다. [postgres.py](../../ops/postgres.py)의 verify는 이 목적이며 임의 운영 DB를 덮어쓰는 명령이 없다. 실제 운영 계정·역할/ACL·복원 및 전환 계획은 DB 담당자의 별도 승인 사항이다.
- 변경 후 신규 업무·PDF·지식 업데이트는 이전 백업에 없다. 손실량·조정/재입력 방법·기준 시점·업무 승인 없이 운영 복원을 결정하지 않는다.
- [V2 이관 문서](../database/v2-migration.md)는 V1→V2/V5 특정 데이터 조건 안내이며 범용 down migration/업그레이드 절차가 아니다.

### C. PostgreSQL 버전 변경 실패

- major가 다른 서버에 같은 POSTGRES_DATA_DIR를 직접 연결하지 않는다. 운영 원본을 새 major로 열어 본 뒤 이전 바이너리로 다시 여는 방법을 롤백으로 안내하지 않는다.
- 기존 cluster·이전 이미지·독립 백업을 보존하고 새 major는 별도 경로에서 이관한다. pg_upgrade·복제 이관은 현재 저장소의 검증 범위가 아니므로 별도 설계/도구 검토가 필요하다.
- 새 major에서 생성된 dump를 이전 major에 복원할 수 있다고 보장하지 않는다. 이전 cluster로 복귀할 때 새 환경에서 발생한 쓰기의 보존·조정과 허용 손실을 먼저 승인받는다.
- 같은 17 내 minor의 데이터 형식 호환성도 해당 release notes·확장·실제 patch 조합 검증을 대체하지 않는다. 운영 바이너리 교체/정상 종료는 별도 작업창에서 수행한다.
- 기존 백업 도구는 postgres:17과 PG_VERSION 17을 검사한다. 이미지 이름이나 검사 코드를 우회해 다른 major를 지원한다고 처리하지 않는다. 논리 dump는 글로벌 역할·tablespace를 포함하지 않는다([공식 dump 범위](https://www.postgresql.org/docs/17/backup-dump.html)).

### D. NLP 모델·색인 변경 실패

- 변경 전 모델 revision·서비스 이미지·source Manifest·캐시 완료 Manifest·docs/kb snapshot·DB revision을 같은 세트로 확보한다.
- 이전 캐시를 새 initializer로 덮어쓰지 않는다. 새 모델은 별도 캐시 경로에서 정식 initialize/check 후 실제 로딩·평가한다.
- 롤백 시 이전 이미지와 그 이미지가 기대하는 고정 revision·검증 캐시·설정의 호환성을 확인한다. **최신 DB/문서 권한·삭제 상태와 충돌하는 오래된 색인을 그대로 공개하지 않는다.**
- 저장 docs JSON은 다시 임베딩될 수 있지만 모델별 추출 형식·검색 품질·전체 재색인 완료는 별도 검증이다. /data/kb/current.json과 revision 디렉터리를 함께 복구하고 DB보다 새 revision이면 조사한다.
- 재생성/재전송이 필요한 범위·API·작업 완료 증거는 NLP/Backend 담당자가 정한다. 원본 PDF·현재/과거 문서·DB를 누락한 색인만으로 복구 완료를 선언하지 않는다.

### E. env·Compose·프록시 변경 실패

- 승인된 이전 설정을 복구하되 현재 장비의 경로·포트·권한·비밀값 rotation·유효 인증서를 재확인한다. 만료된 키나 폐기한 token을 단순 복구하지 않는다.
- BASE_PATH는 Web 빌드 산출물과 Nginx·Edge 경로가 일치해야 한다. Origin·SESSION_COOKIE_SECURE·신뢰 peer·TLS·쿠키 동작까지 검수한다.
- 변경된 DB bind를 이전 경로로 돌리는 것만으로 데이터 롤백이 완료되는 것은 아니다. 양쪽 데이터·writer를 먼저 통제한다.
- config --quiet로 구성을 확인하고 공식 생성기를 통해 재기동한다. 비밀값이 치환된 config·inspect env·Webhook URL을 로그나 PR에 노출하지 않는다.

## 업그레이드·롤백 공통 검수표

| 항목 | 확인 방법·기대 결과 | 실패 시 |
| --- | --- | --- |
| 버전·이미지 | SHA·플랫폼·실제 ID/Digest·설정 세트 일치 | 재개 보류 |
| DB schema·Flyway | 적용 이력·checksum·SQL·업무 데이터·시퀀스 일치 | Backend/DB 담당 조사 |
| PDF | 공통 세트·해시·현재/과거 DB 참조·조회 | 쓰기 중단 유지 |
| 인증·권한 | 역할별 허용·거부·세션 재로그인 | 공개 전환 금지 |
| 핵심 업무 | 과정·할 일·완료·확인 기록 시나리오 | 데이터 조정/복구 계획 검토 |
| NLP | source/cache Manifest·kb_revision·doc_id·실제 질의·출처/권한 | NLP/Backend 확인 |
| 재시작·영속성 | 승인된 격리 재기동 후 DB/PDF/NLP 보존 | 운영 시험 보류 |
| Health·로그·디스크 | 서비스별 상태·실제 오류·용량·위험 관측 | unknown을 정상으로 간주하지 않음 |
| HTTPS·접속 경로 | 도메인·체인·BASE_PATH·API·쿠키 | 이전 승인 구성 검토 |
| 외부 연동·스케줄 | 공휴일·메신저·백업 writer 중복 없음, 별도 발송 승인 | 기존/신규 동시 실행 차단 |
| 데이터 손실·최종 승인 | 신규 데이터 유무·승인 복구 시점·업무 검수 | 손실 승인 전 재개 금지 |

[Health Check](service-health-check.md), [디스크](disk-monitor.md), [로그](log-retention.md)는 진단 계약을 따른다. 로그 진단은 수집·회전·삭제가 아니며 디스크 이벤트 생성은 실제 알림 발송이 아니다. 자동화 기반의 존재를 운영 감시·보관 성공으로 기록하지 않는다.

## 변경·실행 기록 양식

**미실행 양식**이다. 각 업그레이드와 롤백 시도는 별도 기록으로 남기고 최초 오류·복구 실패를 모두 보존한다.

| 기록 항목 | 실제 실행 후 작성 |
| --- | --- |
| 작업 ID·날짜·시간대·작업자·검수자·승인자 | 미실행 |
| 유형·변경 목적·영향 서비스·작업창 | 미실행 |
| 변경 전후 SHA·이미지 태그/ID/Digest·플랫폼·DB 실제 버전 | 미실행 |
| env/Compose/Nginx 설정 버전·변경 키 이름 | 미실행, 실제 값 기록 금지 |
| Backup ID·세트 시각·크기·SHA·격리 복원 결과 | 미실행 |
| 쓰기 차단/drain 증거·초기 상태·종료/재기동 결과 | 미실행 |
| 시작·종료·단계별 시간·전체 시간·서비스 중단 시간 | 미실행 |
| Flyway 전후 이력·성공/실패·부분 변경 여부 | 미실행 |
| Health·업무·PDF·NLP·재시작 검수 결과·증적 | 미실행 |
| 롤백 결정 시각·근거·유형 A~E·실행 결과 | 미실행 |
| 신규 데이터·유실/중복/불일치·조정·승인 RPO | 미실행 |
| 최종 단일 writer·접속 경로·재개 승인·추가 과제 | 미실행 |

## 근거와 후속 작업

- [API Dockerfile](../../apps/api/Dockerfile), [Web Dockerfile](../../apps/web/Dockerfile), [NLP Dockerfile](../../nlp/Dockerfile), [application overlay](../../infra/compose/application.yaml), [NLP overlay](../../infra/compose/nlp.yaml).
- [API 설정](../../apps/api/src/main/resources/application.yaml), [DB migration](../../apps/api/src/main/resources/db/migration/), [DB 이관](../database/v2-migration.md), [N07](../deployment/base-path-https-n07.md).
- [캐시 정식 절차](../deployment/nlp-compose-draft.md), [NLP 구조](../../nlp/docs/architecture.md), [장비 이전의 CI 근거](equipment-migration.md#근거와-남은-검증).

기존 CI는 순방향 migration·격리 복원 및 합성 회귀를 검증했으며 운영 upgrade/downgrade 성공을 증명하지 않는다. 성공 CI에도 Scheduler Clock NPE가 기록된 이력이 있어 테스트 격리 문제가 해결됐다고 표현하지 않는다. 실제 Mac·ARM64 전체 모델·운영 DB/PDF 일관성·major 버전 이관·운영 rollback·빈 장비 RTO는 후속 리허설 대상이다.
