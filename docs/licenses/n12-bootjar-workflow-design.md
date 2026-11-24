# N12 bootJar 임시 Workflow — 비활성 설계

이 파일은 Markdown 설계 문서다. .github/workflows/에 실행 가능한 파일을 추가하지 않았다.
PR 생성/Push로 bootJar를 실행하는 이벤트를 추가하지 않는다. 등록·실행은 각각 별도 승인한다.
기존 PostgreSQL/NLP/ResolutionResult Workflow는 변경하지 않는다.

## 미래 인터페이스 초안

아래 YAML은 실행 구현이 아니며 step은 의도적으로 종료하도록 되어 있다.
별도 승인 없이 복사·등록하지 않는다. Actions는 등록 시 공식 commit SHA를 확인해 고정한다.

~~~yaml
name: N12 bootJar verification - design only
on:
  workflow_dispatch:
    inputs:
      source_commit:
        type: string
        required: true
      tool_commit:
        type: string
        required: true
permissions:
  contents: read
concurrency:
  group: n12-bootjar-approved
  cancel-in-progress: false
jobs:
  audit:
    runs-on: [self-hosted, linux, automation]
    environment: n12-bootjar-approved
    timeout-minutes: 40
    steps:
      - name: Inactive design - implementation approval required
        shell: bash
        run: |
          set -euo pipefail
          exit 78
~~~

이 Workflow의 concurrency는 PostgreSQL/NLP Job과의 상호 배제를 보장하지 않는다.
실행 시간 조율이나 전용 러너가 필요하며 자원 사전 검사는 예약 기능이 아니다.

## 승인·checkout·실행 설계

1. 운영자가 API source SHA, N12 tool SHA, 제어 코드 해시, 검토한 build 입력 해시를 확정한다.
   승인 JSON과 고정 해시는 PR 작성자가 수정할 수 없는 별도 경로/설정에서 제공한다.
   workflow_dispatch 입력을 그대로 승인 값으로 취급하지 않는다.
2. 환경 승인 기능을 사용할 수 있는지 저장소 요금제·관리자 정책을 확인한다.
   승인 기능이 없으면 자동 강제로 표현하지 않고 관리자 수동 승인과 외부 정책 파일을 사용한다.
3. source/tool을 각각 지정 SHA로 job 전용 경로에 checkout한다.
   persist-credentials:false, submodules:false를 유지한다. 기존 개발 worktree를 사용하지 않는다.
4. tool SHA가 3fefa267 후보인 경우 이번 신규 controller가 없으므로 별도로 승인된 controller를 확보해야 한다.
   가장 단순한 후속안은 이번 코드가 Commit된 뒤 그 새 tool SHA를 승인하는 것이다.
5. Java 21과 Python을 준비하고 기존 검증기 패키지를 job 전용 venv에 고정 버전으로 설치한다.
   다운로드가 필요하면 범위·버전/해시·디스크 예산을 먼저 승인한다. 공유 패키지 캐시를 수정하지 않는다.
6. 전용 scratch-parent/evidence-parent를 생성하고 소유권을 기록한다.
   source/tool repository, 두 SHA, 승인 파일/해시, JAVA_HOME, Run/Attempt를 controller에 전달한다.
   source/tool은 동일 저장소 객체를 공유하지 않아도 --tool-repository로 구분할 수 있다.
7. n12_bootjar_runner.py의 --execute 호출은 별도 실행 승인 후에만 추가한다.
   DB/NLP/웹훅 비밀값은 전달하지 않는다. Gradle 자식 환경은 controller가 허용 목록으로 재구성한다.
8. job 40분과 주 step timeout을 두고 controller의 30분 모니터·단계 제한 및 정리 여유를 함께 검토한다.
   자원 부족·검증 실패·업로드 실패 시 Job 실패. 자동 retry/re-run은 추가하지 않는다.
9. 항상 실행되는 증적 수집 step은 새 evidence-parent 안의 단일 owned 디렉터리만 확인한다.
   n12-bootjar-controller.md의 8개 JSON 이름을 명시적으로 수집하고 크기·내용·완전성을 검사한다.
   폴더 전체 glob, private 로그, .owner, 설정 원문, 전체 bootJar 업로드는 금지한다.
10. cleanup은 controller의 소유 디렉터리/후손에 한정한다.
    러너 장애로 남은 자원은 소유권을 확인하고 별도 처리한다. 광범위 rm/prune/캐시 정리는 금지한다.

## 실제 실행 전 승인 체크리스트

- 배포 source SHA와 tool/controller 기준 확정
- source build.gradle/settings/Wrapper/플러그인의 정적 검토와 승인 해시
- Linux subreaper/pidfd, cgroup 계층, Python signal watchdog 지원 확인
- 가용 RAM 4GiB·디스크 10GiB 후보의 승인과 공유 CI 동시 실행 회피
- 네트워크: Gradle 배포/Plugin Portal/Maven Central/PyPI 및 실제 redirect 목적지 검토
- DB·특일 API·메신저·모델 외부 호출 금지
- 최소 권한, 고정 Actions SHA, artifact 보관 기간, JSON 허용 목록 검토
- Gradle API/task guard와 실제 종료·자원 감시의 첫 실행 결과 검토
- LICENSE/NOTICE 감사 미완료 상태 유지
