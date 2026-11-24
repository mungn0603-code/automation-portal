# N12 bootJar 실행 제어 도구와 증적 계약

이 문서는 구현 및 합성 테스트 결과와 향후 실행 계약이다. 실제 Gradle, runtime artifact 다운로드,
bootJar 생성, Actions 실행 또는 라이선스 감사 완료 기록이 아니다.

## 기준과 승인 경계

작업 HEAD: 3fefa267feae4735d2448797234a47b1127af2ec.
source_commit 후보 70005dc690f7302cdca17984b2540057f6f3c157과 tool_commit 후보
3fefa267feae4735d2448797234a47b1127af2ec는 배포 승인값으로 확정하지 않았다.

infra/scripts/n12_bootjar_runner.py는 --source-commit과 --tool-commit을 독립적으로 요구한다.
main, 브랜치 이름, 축약 SHA, 대문자 SHA 및 태그 객체 대신 정확한 40자리 소문자 commit SHA만 허용한다.
자동 최신 main 선택·fetch·checkout·merge는 없다. 객체가 없으면 GIT_INPUT_UNAVAILABLE로 중단한다.
--repository와 선택적인 --tool-repository는 이미 준비된 별도 Git 저장소를 읽을 수 있다.
git rev-parse로 실제 commit 객체를 확인한 후 ls-tree/cat-file로 해당 commit의 blob만 읽는다.
개발 worktree 파일을 복사하지 않으며 replace object와 글로벌 Git 설정을 사용하지 않는다.

실제 CLI는 기본 비실행이며 --execute가 없으면 EXECUTION_DISABLED다. 실행은 Linux만 지원한다.
독립 관리자가 준비한 승인 파일과 별도의 고정 --approval-sha256이 필요하다.
승인 파일은 소스/도구 저장소 밖에 있어야 한다. 승인 파일과 해시를 PR 작성자가 함께 바꿀 수 있다면
승인 통제가 아니므로, 일반 PR 입력이나 PR 소스에서 이 두 값을 가져오면 안 된다.

승인 파일 schema 1의 필수 필드는 다음과 같다. 실제 승인 파일은 이번에 생성하지 않았다.

| 필드 | 내용 |
| --- | --- |
| source_commit | 실행할 API 소스 전체 SHA |
| tool_commit | 재사용할 N12 도구의 전체 SHA |
| tool_sha256 | init.gradle, n12_audit.py, n12-graph.schema.json의 Git blob 바이트 SHA-256 |
| controller_sha256 | 실제 실행할 제어 스크립트 바이트의 승인된 SHA-256 |
| build_review_sha256 | 검토한 Gradle 파일·Wrapper 입력의 정규화 경로→해시 맵 SHA-256 |
| schema | 정확한 정수 1 |

tool_commit 후보 3fefa267에는 이번 신규 제어 코드가 없다. 기존 세 도구는 이 커밋에서 읽을 수 있으나,
제어 코드는 별도로 승인된 controller_sha256으로 배포해야 한다. 또는 추후 제어 코드가 포함된
새 tool_commit을 승인한다. controller 해시는 source_commit과 혼동하지 않는다.

## 빌드 로직과 task 통제

현재 PR의 build.gradle에는 developmentSeed(JavaExec)가 있으나 bootJar 연결 설정은 없다.
check는 테스트/커버리지 작업과 연결돼 있다. build/check/test/bootRun/developmentSeed를 실행하지 않는다.
build_review는 직접 exec, javaexec 호출, ProcessBuilder, JDBC 실행 구문, 외부 apply,
includeBuild, 평가 후 hook, bootJar 변경 등 의심 구문을 발견하면 거부한다.
buildSrc/build-logic도 검토 범위를 벗어나므로 거부한다.

이 정규식 검사는 Gradle DSL이나 플러그인 코드를 샌드박싱하지 않는다. 승인된 빌드 입력의 수동 리뷰와
네트워크 정책이 필수다. 다른 plugin/우회 구문까지 DB 접근 불가를 증명한 것으로 표현하지 않는다.

단계별 명령은 고정 argv로 생성하며 shell=True나 임의 명령 입력을 제공하지 않는다.
init script의 taskGraph.whenReady guard가 실제 task 실행 전에 전체 의존 task를 검사한다.

| 단계 | 허용 task |
| --- | --- |
| graphs | :n12ExportGraphs |
| artifacts | :n12RuntimeArtifacts |
| bootjar | :compileJava, :processResources, :classes, :resolveMainClassName, :bootJar |

예상 밖 task는 TASK_NOT_ALLOWED로 실패한다. 허용된 컴파일 등 하위 task도 validation-result.json에 기록한다.
새로운 정상 task가 필요해도 자동 허용하지 않고 별도 리뷰한다. task graph 검사 전의 configuration-time
코드는 이미 실행될 수 있으므로 승인 파일 해시와 수동 정적 검토를 대체할 수 없다.

## 격리·자원·프로세스·정리

승인 입력 확인 후 전용 scratch와 evidence 디렉터리를 각각 생성한다. 기존 디렉터리는 재사용하지 않는다.
전용 source, tools, HOME, GRADLE_USER_HOME, project cache, TMPDIR, private 로그를 사용한다.
원본 Git worktree 및 캐시는 수정하지 않는다. 모든 경로는 Git worktree 밖이어야 한다.
Gradle 자식 환경은 지정 PATH/JAVA_HOME과 위 전용 경로, locale, Wrapper JVM 옵션만 전달한다.
토큰·DB·웹훅·전체 기존 환경변수는 전달하지 않는다.

다음 값은 설계 후보이며 실측된 안전 보장이 아니다. 낮추는 CLI 옵션은 없다.

| 항목 | 현재 코드 값 |
| --- | --- |
| 시작 가용 RAM / 디스크 | 4GiB / 10GiB |
| 실행 중 가용 RAM / 디스크 하한 | 2GiB / 4GiB |
| scratch 파일 합계 상한 | 3GiB |
| Gradle heap / Metaspace | 768MiB / 384MiB |
| Wrapper heap / worker | 128MiB / 1 |
| Java / graph / artifact / bootJar timeout | 30 / 360 / 600 / 900초 |
| Python graph / map / metadata / 비교 timeout | 120 / 60 / 120 / 120초 |
| 모니터링 시작 후 전체 제한 | 1800초 |
| 비공개 단계 로그 상한 | 16MiB |

메모리는 호스트 MemAvailable과 현재 cgroup 및 모든 상위 유효 제한의 잔여량 중 최솟값이다.
proc/self/cgroup과 mountinfo의 mount root를 함께 해석해 cgroup v1/v2를 지원한다.
v1 unlimited sentinel 및 v2 max를 RAM으로 더하지 않는다. swap도 가용 RAM에 더하지 않는다.
root v2에 memory 파일이 모두 없는 경우와, 실제 제한/사용량 파일의 일부만 누락된 경우를 구분한다.
알 수 없는 membership·제한은 실패다. 부모 제한, 호스트 제한, 디스크 부족은 각각 원인 코드로 남긴다.
실행 중 자원은 주기적으로 검사하며 Python schema/hash/ZIP 단계도 Linux signal watchdog으로 감시한다.
JVM 수치는 전체 RSS/cgroup hard limit이 아니다. 다른 CI와의 공유 자원 경합을 막는 예약 기능도 아니다.

실제 프로세스 backend는 전용 Python 프로세스의 Linux subreaper 및 pidfd 기능을 요구한다.
기존 자식이 있는 공용 Python daemon에 내장해서 사용하지 않는다. 분리된 Gradle 후손도 자기 자식 트리로
회수하고 pidfd와 start-time을 대조해 PID 재사용에 따른 타 프로세스 종료를 피한다.
기능이 없으면 OWNERSHIP_ISOLATION_UNAVAILABLE로 시작 전에 거부한다.
이 Linux OS 경로는 모의 검증만 수행했으며 실제 fork/daemon 복구 검증은 별도 승인 후 필요하다.
관련 API 근거: https://docs.python.org/3.12/library/os.html#os.pidfd_open ,
https://docs.python.org/3.12/library/signal.html#signal.pidfd_send_signal ,
https://man7.org/linux/man-pages/man2/PR_SET_CHILD_SUBREAPER.2const.html .

정리 시 parent, 디렉터리 inode/device, symlink 여부, 생성한 .owner 값을 확인한다.
자기 디렉터리만 rmtree하며 공유 캐시/시스템/Docker 정리는 없다. evidence는 삭제하지 않는다.
후손 종료나 소유권을 확인하지 못하면 scratch를 보존하고 실패한다. 자동 재시도는 없다.
강제 SIGKILL·러너 장애·동일 UID의 악의적 동시 조작에 대한 완전 격리나 정리 보장은 아니다.

## 실행 흐름과 변경 감지

1. 독립 승인 파일 해시·source/tool SHA·제어 코드 해시 확인.
2. 자원 검사, immutable blob 로드, 빌드 리뷰 해시·Wrapper 9.9.1 URL 확인.
3. 독립 사본 생성, Java 21 판정, task guard 설치.
4. n12ExportGraphs, 세 그래프 JSON Schema 및 기존 의미 검증.
5. 원본 runtimeClasspath 바이트 해시와 graph-scope.json 생성.
6. n12RuntimeArtifacts 및 schema 2 map/component/출처 검사.
7. bootJar, 유일한 build/libs JAR 선택, 파일명·크기·SHA-256 기록.
8. bootjar-scope.json 생성 후 기존 n12_audit.inspect_bootjar로 대조.
9. 허용 필드의 JSON만 보존, validation-result.json 기록, 소유 scratch 정리.

시작 전후와 모니터 샘플 시 source/tools/guard/controller 해시를 확인한다.
source의 build/.gradle 생성물은 입력 해시에서 제외하되 symlink는 거부한다.
graph/map/scope도 bootJar 후 재검사한다. 중간 변경은 SOURCE_CHANGED 또는 EVIDENCE_CHANGED로 실패한다.
이는 샘플링과 경계 검사이며 같은 UID의 공격자가 변경 후 즉시 복원하는 상황의 암호학적 방지는 아니다.

## JSON 데이터 계약

모든 출력은 UTF-8이며 전체 JAR, 설정 원문, private 로그, 환경변수를 내보내지 않는다.
top-level 및 알려진 nested 객체의 필드는 허용 목록으로 제한한다. URL·절대 경로·키/토큰 패턴은 거부한다.
license_review_complete 필드가 있는 출력은 반드시 false다. CSV 생성 기능은 추가하지 않았다.

| 파일 | 계약 |
| --- | --- |
| scope.json | schema=1, source/tool commit, 도구/제어 코드/소스/빌드 리뷰 SHA-256, Java/Gradle/Python/검증기 버전, Run·Attempt, 자원 후보값 |
| runtimeClasspath.json | 기존 graph schema=1 그대로. 원본 바이트 보존. 출처는 graph-scope의 파일 해시로 연결 |
| graph-scope.json | commit/source_commit은 API 소스 SHA, tool_commit은 도구 SHA, runtime_graph_sha256 |
| runtime-artifacts.json | 기존 map schema=2 그대로. component·개별 파일·해시·variant 및 provenance.commit/graph hash/Gradle 버전. 원본 바이트 보존 |
| bootjar-metadata.json | source/tool SHA, 파일 basename, size, sha256. JAR 내용은 포함하지 않음 |
| bootjar-scope.json | 동일 source/tool SHA, graph/map/bootJar 바이트 해시 |
| bootjar-comparison.json | artifact/component/배포 JAR 개수, 라이브러리별 좌표·해시 상태, 중복·누락·추가·unknown 및 파일 없는 component |
| validation-result.json | passed, stage, 고정 error_code, 단계 종료 코드·소요 시간·실제 task 목록, 자원 관측값, cleanup 상태 |

scope가 없는 과거 ZIP에 새 commit을 붙이지 않는다. graph/map을 재직렬화해 해시를 바꾸지도 않는다.
파일별 해시·좌표·출처가 모두 확인된 경우만 verified다. unknown/unverified와 잔여 artifact는 성공이 아니다.
기존 143 module 집계는 실제 artifact/JAR 개수가 아니다.

사전 승인 자체가 잘못됐으면 CLI stdout에 경로 없는 실패 JSON만 남고 실행 디렉터리를 만들지 않는다.
승인 후의 실패는 새 evidence 디렉터리에 가능한 안전한 부분 결과와 validation-result.json을 남긴다.
업로드는 .owner를 포함한 폴더 전체가 아니라 명시된 JSON 파일만 허용한다.
CLI는 랜덤 절대 경로를 출력하지 않는다. 호출자는 독립 evidence-parent의 단일 생성 디렉터리를
소유권 확인 후 수집하거나 Python API가 반환한 evidence.path를 비공개 내부 변수로 사용한다.

주요 원인 코드: INVALID_SOURCE_COMMIT, UNAPPROVED_SOURCE_COMMIT, UNAPPROVED_TOOL_COMMIT,
TOOL_HASH_MISMATCH, BUILD_REVIEW_MISMATCH, SUSPICIOUS_BUILD_LOGIC, SOURCE_CHANGED,
GRAPH_SCOPE_MISSING, GRAPH_HASH_MISMATCH, RUNTIME_ARTIFACT_MAP_MISSING,
MAP_SOURCE_MISMATCH, BOOTJAR_HASH_MISMATCH, COMPARISON_UNVERIFIED,
HOST_MEMORY_LOW, CGROUP_MEMORY_LOW, DISK_LOW, TIMEOUT, TASK_NOT_ALLOWED,
AUTOMATIC_RETRY_REFUSED, OUTPUT_FIELDS_REFUSED, CLEANUP_REFUSED.
기타 입력·실행 예외는 원문을 출력하지 않고 INPUT_OR_EXECUTION_ERROR로 기록한다.

## 실제 실행 전 잔여 사항

실제 배포 SHA와 승인 파일은 팀/운영자가 확정해야 한다. 이번에는 유효한 승인 정책을 만들지 않았다.
Gradle 9.9.1에서 새 task graph guard와 runtime API를 실제 실행하지 않았다.
JSON Schema 단위 검증은 기존 설치 엔진을 사용하며 패키지를 설치하지 않는다.
합성 파이프라인은 fake process/Git/metrics를 사용한다. 실제 자원 피크·다운로드량·종료 보장은 미검증이다.
소스·Wrapper·플러그인의 신뢰 검토, 공유 러너 실행 시간 조율 및 네트워크 허용 범위 검토가 필요하다.
LICENSE/NOTICE 원문 및 최종 배포물 전체 감사는 별도 작업이다.
