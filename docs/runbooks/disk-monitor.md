# 디스크 용량 감시 및 경고 계획

## 범위와 실행 상태

기준 main: e981522b64c65ffccfb46d2dc6e8a2c748f468fa (PR #144 병합).
Python 3.10 이상 표준 라이브러리만 사용한다. 실제 서비스·운영 저장소·Webhook은 이번 작업에서 접근하지 않았다.

구현은 명시한 경로의 **파일시스템 용량 관측**, 설정 임계값 판정, 경고 이벤트와 next_state 생성이다.
파일별 크기 계산·재귀 탐색·삭제·압축·백업·복구·자동 용량 확보·자동 발송·스케줄 등록은 없다.
기본 실행은 not_checked/2이며 config만 읽는다. 운영 도입이나 실제 알림 성공을 뜻하지 않는다.

## 저장소 조사와 감시 ID

| ID | 소스로 확인한 위치·설정 | 실제 운영 경로 |
| --- | --- | --- |
| db | POSTGRES_DATA_DIR → /var/lib/postgresql/data bind | 운영자가 별도 확인·승인 |
| pdf | API_DOCUMENTS_HOST_DIR → /data/documents bind | 운영자가 별도 확인·승인 |
| backup | main ops/postgres.py의 기본 infra/runtime/backups 및 --output-dir | 자동 사용하지 않음 |
| nlp_models | NLP_MODELS_HOST_DIR → /models, read_only는 NLP_MODELS_READ_ONLY | 별도 확인 |
| nlp_data | NLP_DATA_HOST_DIR → /data, docs·kb 영속 데이터 | 별도 확인 |
| nlp_kb | NLP_KB_HOST_DIR → /kb 읽기 전용 원본 CSV | /data/kb와 다른 bind이므로 분리 |
| nlp_cache | HF_HOME=/models, 모델과 같은 호스트 경로일 수 있음 | 별도 확인·중복 용량 합산 금지 |
| logs | main에 별도 운영 로그 archive 설정 없음 | 확정 경로 없음 |
| docker | daemon/VM 내부 또는 승인된 Linux 호스트 저장소 | 자동 탐색하지 않음 |

근거:

- [DB Compose](../../compose.yaml)
- [애플리케이션 Compose](../../infra/compose/application.yaml), [환경변수 이름 예시](../../infra/compose/application.env.example)
- [NLP Compose](../../infra/compose/nlp.yaml), [NLP 환경 예시](../../infra/compose/nlp.env.example)
- [기존 PostgreSQL 도구](../../ops/postgres.py), [백업 문서](postgresql-backup-restore.md)
- [N12 실행 보호 코드](../../infra/scripts/n12_bootjar_runner.py)

실제 env·Docker inspect·운영 파일은 조회하지 않았다. 위 변수나 repo 경로를 자동 감시 경로로 채우지 않는다.
읽기 전용 mount도 파일시스템 용량 확인은 가능하지만 해당 mount에 쓰기 가능한지까지 검증하지 않는다.
한 ID는 한 경로다. 백업 root/scratch/외부 copy 등 여러 단계가 다른 저장소라면 별도 monitor_id 설정으로 각각 관측한다.

## 미병합 기능과 재사용

로그 보관 브랜치 feat/infra/log-retention의 Commit 896cea08fefc96f860fa92b15f4c54c772ae30b0을 읽기 전용으로 검토했다.
ops/log_retention.py의 disk_result는 total/used/free의 정수·범위·예약 공간 검증, 사용률 및 가용 공간 판정, 고정 사유를 제공한다.
이번 capacity/thresholds는 그 검증 원칙을 재사용하되 warning/critical 두 단계와 명시적 정책 계약에 맞춰 독립 구현했다.
미병합 파일 import·복사 의존성·merge·cherry-pick은 없다. 로그 코드도 수정하지 않았다.
양쪽 병합 이후 별도 합의로 순수 capacity 검증·임계값 함수만 공통화할 수 있다.
현 시점에 공통 모듈까지 추가하면 세 파일 범위를 넘기고 독립 배포를 어렵게 하므로 분리하지 않았다.

Health Check PR #145의 명시적 opt-in, 고정 오류, 상태 집계를 참고했지만 import하지 않는다.
normal은 파일시스템 임계값 관측에 한정되며 서비스 healthy 또는 로그 14일 보관을 뜻하지 않는다.

F19 미병합 브랜치는 backup_root의 예상 DB/PDF+reserve 사전 검사, scratch 압축·암호화 임시 공간,
external_root 전송량+스트리밍 cache reserve를 검사한다. 이는 특정 작업을 시작할 수 있는 공간 예산이다.
본 모듈의 주기적 관측 임계값으로 그 사전 검사를 대체하면 안 된다.
N12는 시작 디스크 10GiB·실행 중 4GiB·scratch 상한 3GiB를 보호하며 본 모듈이 변경하거나 호출하지 않는다.

## 설정

다음은 **비운영 예시**다. 80/90%, 2GiB/1GiB, 1시간 재알림은 승인된 정책이 아니다.
모든 경로와 임계값·주기는 운영자가 결정해야 한다. 실제 env나 비밀값은 넣지 않는다.

```json
{
  "schema_version": 1,
  "monitor_id": "demo",
  "reminder_seconds": 3600,
  "deadline_seconds": 10,
  "targets": {
    "db": {
      "path": "/approved-storage/database",
      "required": true,
      "enabled": true,
      "scope": "host",
      "thresholds": {
        "warning_used_percent": 80,
        "critical_used_percent": 90,
        "warning_free_bytes": 2147483648,
        "critical_free_bytes": 1073741824
      }
    },
    "pdf": {"required": false, "enabled": false},
    "backup": {"required": false, "enabled": false}
  }
}
```

db/pdf/backup은 누락 시 기본 required/enabled=true이며 path·thresholds 미설정은 unknown이다.
각 대상의 required/enabled는 명시적으로 변경할 수 있다. required=true인 대상을 disabled로 설정할 수 없다.
NLP·logs·docker는 설정하지 않으면 not_checked/DISABLED이다. 활성 선택 대상 실패도 normal로 숨기지 않는다.
모든 대상이 비활성인 경우 전체 unknown이다. 알 수 없는 ID·필드·타입은 거부한다.

thresholds는 네 키 모두 필요하다. 사용률 두 키 또는 공간 두 키를 함께 null로 비활성화할 수 있으나 둘 다 비활성은 거부한다.
warning_used_percent < critical_used_percent, critical_free_bytes < warning_free_bytes를 요구한다.
백분율은 유한한 0~100, 공간은 정수 0~2^63−1이다. bool·NaN·Infinity·문자열·역전·누락은 거부한다.
reminder_seconds는 필수다. null은 재알림 비활성, 정수 60~604800초는 명시적 주기다.
deadline_seconds는 기본 10, 설정 범위 1~60초다. 경로는 로컬 절대 디렉터리, 최대 4096자·64구성요소다.

## 용량의 의미

POSIX fstatvfs를 승인된 디렉터리 fd에서 조회한다.

- total_bytes = f_blocks × f_frsize
- used_bytes = (f_blocks − f_bfree) × f_frsize
- free_bytes = f_bavail × f_frsize: 현재 사용자에게 사용 가능한 공간
- used_percent = used/total × 100; 판정은 바이트 정수와 설정된 십진 임계값을 정확한 유리수로 비교하고, 표시만 소수점 세 자리
- reserved 공간 때문에 used+available free가 total보다 작을 수 있다. total=0, 음수·과대·모순 값은 unknown이다.

파일 논리 크기·파일별 할당 블록·삭제 후 회수 가능량을 측정하지 않는다.
sparse/compressed/COW/APFS snapshot 공간을 분해하지 않으며 전체 파일을 읽거나 생성하지 않는다.

사용률 >= 각 상한, free <= 각 하한이면 해당 위험이다. **경계와 같아도 위험**이다.
두 조건은 OR이며 critical이 warning보다 우선한다.
로그 보관 도구의 free < 기준과 다르므로 경계 계약을 혼용하지 않는다.

## 파일시스템 식별 및 중복

동일 관측의 st_dev와 유효한 f_fsid 조합을 monitor_id와 함께 해시한 filesystem_id를 사용한다.
device만 같다는 이유로 합치지 않는다. 식별 불가능하면 null/unverified이며 다른 대상을 같은 파일시스템으로 단정하지 않는다.
이 경우 정상 용량 관측도 대상 상태는 unknown이다. 이미 관측한 warning/critical은 보존하고 IDENTITY_INVALID를 함께 기록한다.
filesystem_groups는 관측 ID별 대상 이름만 묶고 **capacity_total_bytes는 항상 null**이다.
여러 대상 또는 여러 그룹의 용량을 합산해 물리 디스크 총량을 만들지 않는다.
같은 파일시스템의 여러 관측 사이에도 사용량은 변할 수 있다.

이 ID는 암호학적 출처 인증이나 영구 mount UUID가 아니다. 재부팅·장치 번호 변경·inode 재사용도 고려해야 한다.
서로 다른 APFS 볼륨이 같은 컨테이너 여유 공간을 공유할 수 있고, 다른 ID여도 독립 물리 용량이라는 증거는 아니다.
동일 장치의 bind mount 구분, mount point 변경과 A→B→A 경합을 완전하게 배제하지 못한다.

scope=docker_vm은 항상 DOCKER_VM_UNVERIFIED/unknown이다. 호스트 조회값을 VM 내부 용량으로 사용하지 않는다.
Linux에서 승인한 Docker 저장소 디렉터리에 scope=host를 명시할 수 있지만 해당 호스트 파일시스템만 관측한다.
Docker 명령이나 관리 로그/volume 파일 접근은 없고, 내부 VM 측정 어댑터는 미구현이다.

## 상태·결과 계약

| 상태 | 종료 코드 | 의미 |
| --- | --- | --- |
| normal | 0 | 활성 대상의 명시 임계값 관측 통과. 물리 공간 독립성·서비스 정상 증거 아님 |
| warning | 1 | warning 위험 관측 |
| critical | 3 | critical 위험 관측 |
| unknown | 2 | 필수 누락·활성 검사 실패·불신 상태 등 |
| not_checked | 2 | 기본 실행으로 조회 미승인 |

집계는 critical → warning → unknown/not_checked → normal이며 대상별 실패를 함께 남긴다.
선택 대상을 disabled로 명시한 것은 실패와 다르다. 활성 선택 대상의 unknown도 전체 normal을 막는다.
로그 정책의 disk_risk=3, Health Check의 degraded=3과 의미가 다르므로 숫자만으로 통합하지 않는다.

JSON은 scope/status/exit_code/reason/observed_at, 고정 대상 ID별 enabled/required/scope/status/reasons,
thresholds/capacity/관측 시각/식별 신뢰도, 파일시스템 그룹, events/next_state/state_status를 제공한다.
observed_at은 검사 기준 UTC epoch 초이며 동시 snapshot을 의미하지 않는다.
notification_sent/cleanup_executed는 항상 false다. 사용자 경로·파일명·환경변수·예외 원문·Webhook은 출력하지 않는다.
프로젝트/설정 변경 판별용 digest는 경로 원문을 노출하지 않지만 암호화나 진본성 인증은 아니다.

## 경고 이벤트와 상태 전환

이벤트 소유 단위는 논리적 감시 ID다. 같은 파일시스템의 db/pdf가 다른 정책·업무 중요도를 가질 수 있으므로
용량 그룹과 경고 이력을 별도로 유지한다. 대상 간 알림을 임의 통합하지 않으며 외부 수신자는 같은 filesystem_id의
동시 경고를 표시상 묶는 정책을 후속 합의할 수 있다. 같은 대상·상태의 반복 이벤트는 억제한다.

- 최초 warning/critical: initial_risk
- warning→critical: escalated, critical→warning: eased
- 동일 위험 지속: 설정 주기 도달 시 reminder, 미도달 또는 주기 null이면 억제
- 위험→정상: 이전과 같은 식별 가능한 파일시스템에서만 recovered
- 검사 실패: inspection_failed; 주기 미도달의 반복 실패는 억제하고 last_risk를 보존. 설정 주기 도달 시 inspection_failed_reminder를 생성
- unknown→위험: risk_resumed, 과거 위험 없는 unknown→정상: inspection_resumed
- 정상처럼 관측돼도 이전 위험의 파일시스템 연관성을 확인할 수 없으면 recovery_unverified; 복구 완료로 발송하지 않음
- 다른 식별 가능한 볼륨으로 변경: storage_changed; 이전 볼륨 복구로 기록하지 않음

reminder는 생성 시각 기준이다. last_generated_at은 발송 시각이 아니다.
event_id는 대상·순번·이벤트 종류·현재 상태·파일시스템 ID·시각을 포함한다. 볼륨 변경에도 대상 순번을 유지한다.
같은 입력 상태·시각의 재평가에서 동일하며 외부 수신자의 idempotency에 활용할 수 있지만 exactly-once는 아니다.
event의 last_confirmed_risk는 마지막 위험을 보존하며 delivery_verified=false, plan=not_sent_no_sender를 유지한다.
재알림 주기가 null이면 생성 상태를 저장한 뒤 실제 발송에 실패해도 같은 위험의 후속 이벤트가 계속 억제될 수 있다.
현재 상태를 전송 완료 기록으로 사용하면 안 된다. 후속 발송기는 별도 outbox·발송 시도·성공 시각·ACK·재전송 정책을 가져야 한다.

## 상태 저장·재시작

```sh
# 절대 경로의 명시적 설정만 읽음. 운영 용량 조회·상태 파일 조회 없음
python -B ops/disk_monitor.py --config /approved-config/disk-policy.json

# 별도 운영 승인 이후의 사용법 예시. 이번에는 실행하지 않음
python -B ops/disk_monitor.py --config /approved-config/disk-policy.json --inspect-local
python -B ops/disk_monitor.py --config /approved-config/disk-policy.json --inspect-local --state /approved-state/disk-state.json
```

파일 저장 기능은 없다. 출력의 next_state를 후속 승인된 실행기가 안전하게 저장해 다음 --state 입력으로 전달해야 한다.
CLI에 상태 원문을 명령 인자로 넣거나 전체 보고서를 상태 파일로 저장하지 않는다.
state의 schema_version은 2다. 레코드는 기존 필드와 risk_filesystem_id/known_risks/unidentified_risk를 포함한다.\nlast_risk는 현재 관측 등급이 아닌 미해결 위험의 최고 등급이며 상세 계약은 아래 v2 절을 따른다.
최대 고정 대상 수만 허용하고 비밀·경로는 포함하지 않는다.

상태 파일 누락은 missing_initial로 새 baseline을 생성하므로 이미 발송한 이벤트와 중복될 수 있다.
동일 설정의 대상 레코드 누락·추가, 위험 이력이 있으나 생성 시각·순번이 없는 상태도 거부한다.
손상·스키마 불일치·시간 역행은 STATE_UNTRUSTED이며 events=[]/next_state=null이다. normal은 unknown으로 낮추되
관측된 warning/critical은 숨기지 않는다. 입력 상태를 자동 덮어쓰거나 초기화하지 않는다.
위험 없는 상태의 config_digest 변경은 config_reset으로 새 baseline을 만든다. 미해결 위험이 있으면 자동 초기화를 차단한다.
알 수 없는 identity에서의 복구는 미확인 위험 이력을 보존하며 운영자 검토가 필요하다.

원자적 저장·Lock·세대 비교·발송 outbox·성공 ACK·전송 재시도는 미구현이다.
여러 실행이 같은 상태를 읽거나 생성 후 저장 전에 중단되면 중복 이벤트가 가능하다.
장기 실행 전 후속 실행기가 배타 Lock, 임시 저장+원자적 교체, 이전 세대 확인, 별도 발송 ACK/실패 기록을 구현해야 한다.
경고 생성 기록만 갱신하고 실제 발송 성공으로 취급하면 안 된다.

## 안전한 조회와 제한

POSIX에서 루트부터 각 상위 디렉터리를 O_DIRECTORY/O_NOFOLLOW·dir_fd로 열고, 디렉터리 fd를 고정한다.
조회 후 상위 경로와 fd의 device/inode/mode 및 fstatvfs 식별·용량 구조를 재확인한다.
두 fstatvfs 관측 모두 블록 카운터의 정수형·범위·순서와 양수 fragment 크기를 곱셈 전에 검사한다.
symlink·상대/UNC/device 경로·경로 이탈·특수 파일과 감지된 교체는 거부한다. 디렉터리 외 대상을 열지 않는다.
Windows reparse 안전 순회가 보장되지 않아 native Windows에서는 실제 조회 전에 PATH_GUARD_UNAVAILABLE로 차단한다.
일반 로컬 경로로 보이는 NFS/원격 mount를 완전하게 판별하지는 못하므로 승인 단계에서 제외해야 한다.
config/state 읽기는 별도 명시적 입력이고 링크·일반 파일·개수·크기를 검사하지만 적대적인 경로 변경까지 인증하지 않는다.

입력은 32KiB·JSON 중첩 64단계, 대상은 고정 9개, 출력은 64KiB다.
협력적 monotonic deadline을 공유하며 stat/open/statvfs가 블로킹되면 OS 호출 자체를 강제 중단하지 못한다.
조회·재확인이 실패하면 normal로 바꾸지 않는다. 디렉터리 fd는 finally에서 닫고 재시도·병렬 worker·외부 명령은 없다.
운영 경로 자동 탐색, 실제 파일 정리, 디스크 채우기, Docker/DB·네트워크 호출은 없다.

## Messenger 연계와 운영 승인

[MessengerWebhookClient](../../apps/api/src/main/java/com/team1/portal/domain/messenger/client/MessengerWebhookClient.java)는
Spring 내부 send(String) 인터페이스로 Discord 또는 Slack 중 하나를 사용하고, SENT/RETRYABLE_FAILURE/REJECTED/UNCONFIRMED 등을 구분한다.
[MessengerDispatchService](../../apps/api/src/main/java/com/team1/portal/domain/messenger/service/MessengerDispatchService.java)는
업무 수신자·날짜별 DB claim/finish 계약으로 마감 알림을 묶는다.
현재 Python 운영 경고를 수용하는 공개 운영 API는 확인되지 않았으며 이 모듈이 Spring 내부 메서드를 호출할 수는 없다.
업무 알림의 claim 키를 운영 이벤트에 임의 재사용하면 안 된다.

백엔드 담당자와 고정 이벤트 payload, 인증·권한, event_id idempotency, 실제 발송 ACK/미확인 구분,
비밀값 관리와 최소 내용 정책을 합의한 별도 발송 경계가 필요하다.
실제 Webhook·토큰은 이 config나 state에 넣지 않는다. 백엔드 코드·API 추가·발송·채널 등록은 하지 않았다.
스케줄러·재알림 주기·디스크 임계값·로컬 저장 정책은 운영자 승인 후 활성화해야 한다.

## 검증과 미검증

합성 용량·상태 JSON과 직접 만든 임시 디렉터리만 사용한다.
Windows는 계약·안전 차단, WSL은 계약과 임시 디렉터리의 fd 기반 메타데이터 검사를 확인한다.
실제 Mac/ARM64/APFS, Docker Desktop VM, 원격 mount, 운영 경로 권한, mount 교체 경합,
OS 블로킹 호출의 시간 제한, 지속 관측과 실제 발송·상태 저장·동시 실행은 미검증이다.

```sh
python -B -m unittest discover -s tests/infra -p test_disk_monitor.py
```

## PR #147: 파일시스템 위험 귀속 보완

마지막으로 식별한 저장소와 위험이 발생한 저장소는 서로 다른 정보다.
식별 불가 warning/critical에 이전 filesystem_id를 귀속하지 않는다.
대상의 capacity 상태가 정상으로 돌아와도 식별 불가 위험의 해소가 증명된 것은 아니다.

### 상태 v2

설정 및 보고서의 schema_version=1은 유지하고 next_state만 schema_version=2로 변경한다.
레코드는 기존 status/last_generated_at/counter/filesystem_id 외에 다음을 포함한다.

- filesystem_id: 마지막으로 확인한 파일시스템 ID. 검사 실패·식별 불가 때 유지할 수 있으나 위험 귀속 근거가 아니다.
- known_risks: 식별된 파일시스템 ID별 미해결 warning/critical. 다른 볼륨의 정상 상태로 제거하지 않는다.
- unidentified_risk: 식별 불가 시 관측한 미해결 위험. critical은 이후 warning만으로 낮추지 않으며 자동 해제하지 않는다.
- last_risk: 위 미해결 위험들의 최고 등급. 현재 capacity status와 다를 수 있다.
- risk_filesystem_id: 최고 위험을 하나의 확인된 파일시스템에 귀속할 수 있을 때만 해당 ID.
  식별 불가 최고 위험 또는 같은 최고 등급의 복수 저장소가 있으면 null이다.

known_risks는 대상당 최대 16개다. 상한을 넘으면 부분 이벤트/일부 상태를 반환하지 않고
STATE_UNTRUSTED로 처리한다. 현재 관측한 warning/critical은 숨기지 않는다.
사용자 경로 원문, 실제 물리 디스크 독립성 및 영구 mount UUID를 기록하거나 보장하지 않는다.

v1 상태는 이전 코드가 식별 불가 위험에 ID를 승계했을 수 있어 안전한 자동 변환이 불가능하다.
v1/손상/필드 누락 상태는 events=[]/next_state=null 및 STATE_UNTRUSTED로 거부한다.
정상 관측은 unknown으로 낮추고 warning/critical 관측은 유지한다.
상태 파일을 삭제하거나 정상으로 초기화하는 기능은 추가하지 않는다.
운영 적용 전 기존 상태를 별도 보존하고 위험 이력과 외부 증거를 검토해 새 기준 수립을 승인해야 한다.

### 복구 범위와 전체 상태

recovered는 이번에 식별한 파일시스템에 known_risks가 있고 정상 관측이 확인된 경우에만 가능하다.
해당 파일시스템의 항목만 해제하며 unidentified_risk와 다른 파일시스템 위험은 유지한다.
이벤트의 recovery_filesystem_id는 복구 범위를 명시한다.
unresolved_unidentified_risk와 unresolved_known_risk_count로 남은 위험을 함께 제공한다.
이는 전체 저장소 복구·실제 메시지 발송 성공을 뜻하지 않는다.

예시:

- A normal → 식별 불가 critical/warning → A normal: recovered 없음, 식별 불가 위험 유지.
- A critical → 식별 불가 unknown → A normal: 검사 실패는 새로운 위험을 만들지 않으며 A의 확인된 위험은 복구 가능.
- A critical → B normal: storage_changed, A 위험 유지. B 정상은 A 복구가 아니다.
- 식별 불가 critical → A critical → A normal: A 위험만 recovered, 식별 불가 critical은 계속 미해결.
- A critical → 식별 불가 critical → A normal도 동일하게 A만 복구할 수 있다.

현재 관측이 모두 normal이더라도 미해결 위험이 남으면 전체 status=unknown,
reason=UNRESOLVED_STORAGE_RISK, exit_code=2로 반환한다. 확인된 warning/critical 집계 우선순위는 유지한다.
미해결 위험이 있는 상태에서 config_digest가 바뀌면 config_changed_with_unresolved_risk로
이벤트와 next_state 생성을 차단한다. 위험 없는 상태의 기존 config_reset 계약은 유지한다.

### 이벤트 및 후속 작업

식별 불가 위험의 최초 이벤트·중복 억제·reminder 주기는 유지한다.
식별 불가 critical 뒤 warning은 critical 해소나 eased로 표현하지 않는다.
대상 counter는 볼륨 변경에도 증가하며 event_id 계산과 동일 입력 재평가의 결정성은 유지한다.
last_generated_at은 발송 ACK가 아니다. notification_sent=false, delivery_verified=false를 유지한다.
운영 상태 영속화·Lock·outbox·ACK·스케줄·Messenger는 이번 수정에 포함하지 않는다.
macOS/ARM64/APFS·원격 mount·실제 mount 경합 및 블로킹 호출은 미검증이다.
