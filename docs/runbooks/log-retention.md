# 운영 로그 14일 보관·디스크 보호 기반

## 현재 범위

기준 main: `5868c32c041e539bfd036a89e4f716aa3fddd927`.

이번 구현은 **명시적으로 허용한 별도 로그 아카이브의 메타데이터 진단과 삭제 제안**이다. 수집기·회전기·삭제기·스케줄러·알림·Docker 호출은 없다. 실제 운영 로그를 수집하거나 14일 보관을 적용하지 않았다. Python 3.10 이상 표준 라이브러리만 사용한다.

기존 서비스·Compose·Workflow는 변경하지 않았다. daemon 설정, Docker Desktop 저장 위치, 기존 컨테이너 logging driver, logrotate 설치·실행 여부는 **미확인**이다. 저장소에 logging 설정이 없다는 사실을 실제 daemon에 용량 제한이 없다는 결론으로 확대하지 않는다.

## 서비스별 조사

| 서비스 | 소스로 확인한 출력·저장 구조 | 필요한 운영 로그 / 선택 로그 | 현재 보관·회전 |
| --- | --- | --- | --- |
| DB | Compose postgres:17, PGDATA bind만 지정. PostgreSQL 기본 stderr 경로가 있으나 운영 DB의 유효 설정은 미조회 | 시작·종료·복구·오류 필수, SQL 원문·성공 쿼리 상세는 개인정보 검토 후 선택 | Compose logging·14일 정책 미지정. 실제 driver·collector·파일 위치 unknown |
| API | Boot 4.1.2 JAR 실행. 저장소에 logging.file/logback 설정과 로그 mount 없음. 기본 console 구성에 의존하는 소스 상태이며 운영 외부 override는 미확인 | 시작·종료·예외·연동 실패 필수, request/response 본문 상세는 기본 제외 | 날짜 기반 운영 로그 보관 미구현 |
| Web | Nginx error_log /dev/stderr warn, access_log off | error 필수, access는 선택이며 현재 의도적으로 비활성 | 별도 파일 mount·날짜 보관 없음 |
| NLP | logging.basicConfig(INFO), Uvicorn 실행. 질의 상태·intent·소요 시간과 시작 fingerprint 등을 운영 로거에 출력 | 시작·모델 준비·오류·실패 필수, 질문 원문은 수집 대상에서 제외 | stdout/stderr 수집 주체·보관 경로 unknown |
| Edge | N07 생성 설정의 error_log /dev/stderr warn, access_log off. 별도 Compose project, read-only container와 /tmp tmpfs | error/TLS·프록시 장애 필수, access는 선택이며 꺼진 상태 유지 | 로그 영속 mount·날짜 보관 없음 |

필수/선택 구분은 운영 적용 제안이며 현재 모든 필수 로그의 수집 완료를 뜻하지 않는다. Web/Edge access 로그를 이번에 활성화하지 않는다.

근거:
- [DB Compose](../../compose.yaml), [애플리케이션 Compose](../../infra/compose/application.yaml), [NLP Compose](../../infra/compose/nlp.yaml)
- [Edge Compose](../../infra/proxy/edge-compose.yaml), [N07 설정 생성기](../../infra/proxy/render_n07.py)
- [API 설정](../../apps/api/src/main/resources/application.yaml), [API Dockerfile](../../apps/api/Dockerfile)
- [Web Nginx](../../apps/web/nginx.conf), [Web Dockerfile](../../apps/web/Dockerfile)
- [NLP 실행·로그](../../nlp/app/main.py), [NLP Dockerfile](../../nlp/Dockerfile)

Docker daemon/호스트 시스템 로그는 서비스 운영 로그 아카이브와 별개다. Docker Desktop VM 내부 로그 크기를 호스트 아카이브 디렉터리 크기로 추정하지 않는다. 실제 이미지·컨테이너·환경 override에 따른 경로는 별도 승인된 운영 점검이 필요하다.

## 세 가지 정책의 차이

1. **14일 보관**: 로그 이벤트의 시간 범위와 수집 연속성, 닫힌 파일의 회전·만료 절차가 필요하다.
2. **파일 크기·개수 제한**: 순간적인 디스크 급증을 제한한다. max-size/max-file만으로 14일 기록을 보장하지 않는다. 고빈도 로그는 기간 전에 밀려날 수 있다.
3. **파일시스템 디스크 경고**: 전체 사용률과 잔여 공간의 위험을 보고한다. 로그가 차지한 공간이나 14일 충족 여부와 다른 지표다.

Docker가 관리하는 json-file/local 내부 파일을 외부 도구로 직접 읽어 관리하거나 truncate·삭제하지 않는다. Docker 변경이 필요하면 향후 서비스별 설정과 컨테이너 재생성 영향을 검토한다. daemon 기본값 변경도 기존 컨테이너에 자동 적용되지 않는다.

공식 근거:
- [Docker logging 구성·기존 컨테이너 적용 범위](https://docs.docker.com/engine/logging/configure/)
- [Docker json-file 외부 파일 조작 주의 및 크기 회전 옵션](https://docs.docker.com/engine/logging/drivers/json-file/)
- [PostgreSQL 17 로그 목적지·collector](https://www.postgresql.org/docs/17/runtime-config-logging.html)
- [Spring Boot 4.1 계열 console/file logging](https://docs.spring.io/spring-boot/4.1/reference/features/logging.html)

공식 문서의 기본값은 현재 운영 장비에서 측정한 유효 설정이 아니다.

## 업무 기록과 구분

DB의 audit_logs·task_action_logs·question_logs는 운영 stdout/stderr 로그가 아니다. 질문 기록의 V13 초기 retention_days는 NULL이며 업무 정책에 따라 별도 관리된다. 이를 운영 로그 14일 정책으로 덮어쓰지 않는다.

- [감사·처리 이력 스키마](../../apps/api/src/main/resources/db/migration/V1__core_schema.sql)
- [질문 기록 스키마](../../apps/api/src/main/resources/db/migration/V11__add_question_logs.sql)
- [질문 기록 보관 설정](../../apps/api/src/main/resources/db/migration/V13__add_question_retention_settings.sql)

DB·PDF·모델 캐시·벡터 색인·백업·TLS·비밀값은 본 도구의 순회 대상이 아니다.

## 명시적인 로컬 아카이브 계약

운영자가 별도 승인 후 전용 루트를 준비해야 한다. 도구는 디렉터리나 marker를 만들지 않는다.

```text
approved-log-archive/
  .ax-log-archive.json
  db/
    service-20261124.log
  api/
    service-20261124.log
  web/
    service-20261124.log
  nlp/                  # 활성화한 경우
  edge/                 # 활성화한 경우
```

marker 내용:

```json
{"schema_version":1,"purpose":"automation-portal-operational-log-archive","project":"ax-demo"}
```

marker는 전용 용도·project 오선택 방지용 자기 선언이다. 접근 승인·소유권·실제 수집 출처를 암호학적으로 증명하지 않는다. ACL과 운영자 검토가 별도로 필요하다.

루트에는 marker와 고정 서비스명 디렉터리만 허용한다. 재귀 순회하지 않으며 서비스 폴더 안의 하위 디렉터리는 거부한다. 파일명은 ASCII 영숫자로 시작하며 영숫자/점/밑줄/하이픈과 .log 또는 .jsonl, 선택적인 숫자 회전 suffix와 .gz만 허용한다. 비정상 이름은 출력하거나 조용히 제외하지 않고 unknown으로 처리한다.

절대 로컬 경로만 검사한다. UNC·네트워크/장치 네임스페이스·경로 이탈, symlink·junction/reparse point·hardlink·특수 파일·다른 device는 거부한다. Docker 관리·모델·문서·백업 등 보호 용도를 나타내는 경로 구성요소도 거부한다. 이름을 바꿔 보호 경로 검사를 우회하지 말고 별도 수집 아카이브를 사용한다. 외부 네트워크 mount가 로컬 경로로 보이는 경우까지 완전하게 판별하는 기능은 없다.

## 설정과 실행

다음은 **합성 사용 예시**다. 경로·프로젝트·크기·개수·디스크 임계값은 운영 확정값이 아니다. 운영 확정 기간은 14일이며 나머지 예시 수치는 측정과 담당자 승인 후 결정한다.

```json
{
  "schema_version": 1,
  "project": "ax-demo",
  "max_entries": 10000,
  "deadline_seconds": 10,
  "disk": {"max_used_percent": 85, "min_free_bytes": 2147483648},
  "services": {
    "db": {"storage":"archive","date_rotation":"daily","retention_days":14,"max_file_bytes":52428800,"max_files":100},
    "api": {"storage":"archive","date_rotation":"daily","retention_days":14,"max_file_bytes":52428800,"max_files":100},
    "web": {"storage":"archive","date_rotation":"daily","retention_days":14,"max_file_bytes":52428800,"max_files":100},
    "nlp": {"enabled":false},
    "edge": {"enabled":false}
  }
}
```

max_file_bytes/max_files는 **선언된 관측 상한**이며 실제 서비스나 Docker의 회전 설정을 적용하지 않는다. 선언이 daily/14라도 설정만으로 실제 시간 기반 회전을 증명하지 않는다.

storage는 unknown/docker/archive다. unknown 또는 docker는 실제 위치/driver를 확인하지 않았다는 unknown 결과이며 Docker를 호출하거나 관리 파일을 순회하지 않는다. driver는 unknown/json-file/local/external 중 운영자가 선언할 수 있으나 driver_verified는 항상 false다.

DB/API/Web은 필수이며 비활성화할 수 없다. NLP/Edge만 enabled/required를 명시할 수 있고 기본은 disabled다. 서비스가 없다는 이유로 자동 disabled 판정하지 않는다. archive로 설정한 서비스 폴더가 없으면 unknown이다.

```sh
# 설정만 읽음. 아카이브 검사 미실행, not_checked/2
python -B ops/log_retention.py --config /approved/ops/log-policy.json

# 별도 승인된 아카이브만 검사하는 사용법 예시. 이번 운영 장비에서 실행하지 않음
python -B ops/log_retention.py --config /approved/ops/log-policy.json --archive-root /approved/log-archive --inspect-local
python -B ops/log_retention.py --config /approved/ops/log-policy.json --archive-root /approved/log-archive --inspect-local --format text
```

설정 파일은 외부 보호 경로에서 관리하고 비밀번호·토큰·웹훅·env 원문을 넣지 않는다. 설정 JSON은 32KiB·중첩 64단계 제한, 중복 키·잘못된 UTF-8을 거부한다. 실제 아카이브 접근은 --inspect-local이 있을 때만 한다.

## 진단 결과와 종료 코드

| 상태 | 코드 | 의미 |
| --- | --- | --- |
| ok | 0 | 선언된 정책과 관측 메타데이터/디스크 계약에서 문제를 찾지 못함. 운영 14일 보관 완료가 아님 |
| policy_gap | 1 | 날짜·기간·크기 설정 미충족 또는 만료 mtime·용량/개수 상한 초과 |
| unknown | 2 | 위치·접근·경로 고정·시간·디스크 측정·수집 증거를 신뢰할 수 없음 |
| not_checked | 2 | 명시적 검사 옵션이 없어 미실행 |
| disk_risk | 3 | 설정한 디스크 위험 임계값 도달 |
| disabled | 개별 상태 | 명시적으로 비활성인 NLP/Edge |

루트 신뢰 실패가 있으면 unknown이 우선이다. 그 외 disk_risk → policy_gap → unknown/not_checked → ok 순으로 집계한다. 일부 검사가 실패해도 해당 서비스의 unknown을 숨기지 않는다. 선택 서비스가 활성 상태면 그 검사 오류도 전체 정상 판정을 막는다.

JSON 최상위는 schema_version/scope/project/시각·소요 시간/status/exit_code/reason/services/disk와 적용·회전·삭제 미실행 플래그 및 unverified 목록이다. scope는 metadata_and_declared_policy_only다. 설정·검사 실패에도 같은 최상위 구조를 사용하며 고정 오류 코드만 출력한다.

서비스 결과는 선언 정책, file_count, logical_bytes, allocated_hint_bytes, oldest_mtime_utc, expired_mtime_count, confidence, 제안 정보를 포함한다. 파일명·절대 경로·로그 내용·예외 원문은 출력하지 않는다. declared_driver와 driver_verified를 분리한다.

**retention_verified, collection_verified, policy_applied, rotation_executed, deletion_executed는 현재 항상 false다.** 빈 아카이브는 로그가 잘 보관됐다는 증거가 아니므로 unknown이다.

mtime은 파일 최종 수정 시각일 뿐 가장 오래된 로그 행의 시각이 아니다. oldest_log_timestamp는 unknown이다. gzip도 풀거나 읽지 않는다. 논리 크기와 st_blocks 기반 할당 힌트는 실제 물리 디스크 점유·압축·COW 공간과 일치한다고 보장하지 않는다.

## 보관·삭제 제안

UTC 경과 시간으로 cutoff=관측 시각−14×86400초를 사용한다. mtime < cutoff만 후보이며 정확히 경계인 파일은 보존한다. 달력 날짜/KST 자정 회전 스케줄과는 다른 기준이다. 미래 mtime은 unknown이다.

제안은 개수·논리 크기·일회성 익명 ID 최대 20개만 기록한다. ID는 실행마다 달라지며 파일 경로나 삭제 권한 토큰이 아니다. candidate_ids 제한은 진단 실패를 숨기는 잘림이 아니며 ids_truncated로 명시한다.

모든 제안은 executable=false다. 닫힌 파일·활성 writer·수집 연속성·법적/장애 보존·재검증이 미확인이라 실행할 수 없다. incident_hold=true면 후보를 발행하지 않는다. false 설정만으로 보존 의무가 없다고 증명하지도 않는다. 실제 삭제 CLI·apply 옵션·파일 조작 기능은 없다.

루트/marker 교체 또는 소실(PATH_MISSING)이 감지되거나 최종 경로·deadline 검증에 실패하면 관련 제안을 폐기한다. 후보 개수·논리 용량·익명 ID 목록·잘림 표시를 함께 초기화하며 executable=false를 유지한다. 관측한 전체 로그 개수·용량·만료 개수는 진단 자료로 보존한다. 이미 얻은 디스크 관측은 disk.unverified_observation에 남기되 최종 결과는 unknown/종료 코드 2이며 유효한 삭제 계획이나 정상 디스크 상태로 해석하지 않는다. 디렉터리·파일 변경은 unknown으로 남기며 강제로 다시 검사하거나 삭제하지 않는다.

## 경로·경합·한도

POSIX에서는 승인된 루트와 서비스 디렉터리를 fd로 고정하고 O_NOFOLLOW·dir_fd를 사용한다. 파일은 메타데이터만 조사하며 재열거·재stat로 추가·삭제·교체·append와 디렉터리 변화를 검사한다. marker만 최대 4KiB 읽는다.

native Windows는 안전한 디렉터리 fd 계약이 없으므로 **실제 순회를 시작하기 전에 PATH_RACE_GUARD_UNAVAILABLE/unknown으로 차단**한다. Windows 합성 테스트 통과는 native Windows의 실제 운영 경로 검사 지원을 뜻하지 않는다. WSL은 POSIX 경로에서 테스트한다. macOS fd API와 실제 권한·파일시스템 동작은 미검증이다.

기본 entry 상한 10,000, deadline 10초이며 설정 범위는 각각 1~10,000 / 1~60초다. 루트 항목도 entry 예산에 포함한다. 출력은 64KiB로 제한하며 초과 시 성공 보고를 잘라 출력하지 않는다. 자동 재시도·병렬 실행·자식 프로세스가 없다.

deadline은 동기 파일시스템 호출 사이에 확인하는 협력적 한도다. OS에서 막힌 stat/scandir/statvfs를 강제로 중단하는 hard timeout은 아니다. 네트워크/응답 불량 파일시스템은 운영 승인 대상에서 제외해야 한다.

이 검사는 잠금이나 원자적인 전체 스냅샷이 아니다. 검사 직후 변경, inode 재사용, 적대적인 상위 경로 변경을 완전히 차단하지 못한다. 상태·제안은 관측 시점의 참고 자료이며 다른 삭제 도구에 곧바로 전달하면 안 된다.

## 디스크 위험 진단

아카이브가 위치한 파일시스템의 total/used/available free와 used_percent를 보고한다. 사용률 >= max_used_percent, free < min_free_bytes이면 위험이다. 잔여 공간이 정확히 임계값이면 그 조건은 통과다. 둘 다 미설정이면 unknown이며 임의의 운영 임계값을 적용하지 않는다.

성공적인 디스크 측정이 로그 수집 또는 기간 보관을 증명하지 않는다. Docker Desktop VM 내부·호스트 전체·다른 볼륨의 디스크 감시가 아니며 growth_bytes_per_day는 null이다. 알림과 자동 정리는 없다.

로그 증가량은 별도 승인된 수집기에서 서비스별 하루 유입량과 peak, 회전 손실, 압축 전후 크기를 측정해야 한다. 관측 기간·재기동·시작 수집 시각·누락 구간을 함께 기록한다. 14일×유입량에 안전 여유와 일시 압축/회전 공간을 더해 예산을 합의한다. 현재는 증가율과 충분한 최대 용량을 확정하지 않았다.

## 운영 적용 후속안

1. 승인된 장비에서 driver·옵션·서비스별 실제 출력·수집 손실·경로·권한을 확인한다.
2. Docker 관리 파일 직접 접근 대신 지원되는 로그 API 또는 별도 수집 경로로 전용 아카이브에 저장한다. 수집기는 이번에 구현하지 않았다.
3. 닫힌 파일과 이벤트 시간 범위를 확인하는 일별 회전·수집 Manifest를 설계한다. 14일 최소 이력과 용량 상한 충돌 시 이력을 조용히 삭제하지 말고 위험을 보고한다.
4. 크기 폭주 방어는 서비스별 Docker logging 변경안으로 검토한다. 수치는 로그량을 측정해 정하며 기존 컨테이너 재생성이 필요할 수 있다. 이번에는 적용하지 않았다.
5. Spring 파일 appender, PostgreSQL collector, Nginx/Uvicorn 파일 출력으로 전환한다면 UID·볼륨·읽기 전용 컨테이너·재시작·중복 수집을 각 담당자와 검토한다. Web/Edge access는 임의로 켜지 않는다.
6. 운영 Mac의 승인된 스케줄러·권한·디스크 기준·장애 보존·실패 알림을 합의한 뒤 별도 적용한다. 이번에는 등록·전송하지 않는다.
7. 삭제 자동화는 명시적 별도 승인과 경로·닫힘·보존·수집 연속성 재검증을 전제로 새로 검토한다.

건강 상태 점검과 연결할 수 있는 것은 status/exit_code/reason과 디스크 관측 결과다. Health Check 또는 F19 도구를 호출하지 않으며 두 작업의 파일을 가져오거나 변경하지 않았다. 운영 로그 아카이브와 DB·PDF 백업 정책은 분리한다. 장애 시 incident hold를 우선하고 원본을 보존하며 로그 내용 유출 없는 진단 메타데이터만 전달한다.

## 개인정보 및 검증 범위

NLP는 원문 질문 대신 상태·intent·소요 시간을 로그에 남긴다. 그러나 Uvicorn·Nginx 오류의 URL/query string, 예외 stack, 제3자 라이브러리 메시지에는 민감정보가 포함될 수 있다. Spring의 제한된 고정 진단 사례를 전체 로그 마스킹 완료로 확대하지 않는다. 운영 샘플 검토·최소 권한·전송 암호화·접근 기록은 후속 검증이다.

```sh
python -B -m unittest discover -s tests/infra -p test_log_retention.py
```

합성 어댑터와 임시 로그만 사용한다. 실제 서비스·운영 로그·Docker·DB·HTTP·NLP·Edge는 실행하거나 접근하지 않는다. Windows는 합성 계약과 실제 순회 차단, WSL은 합성 계약과 임시 디렉터리 메타데이터 경로를 검증한다. 실제 macOS 운영, 지속 수집, 재부팅, 장기 보관, 권한 실패, 디스크 가득 참, 강제 중단 시나리오는 미검증이다.

기존 CI의 Infrastructure syntax는 ops/tests/infra AST 범위에 새 파일을 포함할 수 있고 main PR의 전체 인프라 unittest 수집 대상에도 들어간다. 이번 작업에서는 Workflow를 추가·수정하거나 실제 CI를 실행하지 않는다.

### 최종 검토 보완

순회 전 open/stat의 dir_fd, stat의 follow_symlinks, scandir의 fd, O_DIRECTORY/O_NOFOLLOW/fstat/fstatvfs 지원을 확인한다. 하나라도 없으면 실제 순회 전에 unknown으로 차단한다. macOS M1/APFS의 실제 동작은 별도 검증 대상이다.

디스크 측정 이후 최종 경로 검사나 deadline 검사에 실패하면 disk는 unknown이다. 이미 얻은 용량·위험 판정은 unverified_observation으로 보존하며 유효한 최신 측정으로 재해석하지 않는다. 최종 deadline 초과 시 기존 후보도 폐기한다. 경로 신뢰 실패가 없는 disk_risk와 다른 서비스 unknown이 함께 있으면 위험 종료 코드 3을 유지한다.

fstatvfs의 used는 전체 블록에서 free 블록을 뺀 값이고 free_bytes는 현재 권한에서 사용 가능한 bavail이다. 예약 블록 때문에 둘의 합이 전체 용량보다 작을 수 있다. APFS 공유 공간·snapshot 및 Docker VM 점유량을 정확히 분해하는 지표는 아니다.
