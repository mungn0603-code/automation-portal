# Backend Gradle 해석 상태와 격리 실행 준비

기준 commit: `16dad3d68bc8276b52c7be392fdcd48ac912c75b`. 이 문서는 실제 실행 결과와 미실행 계획을 구분한다.

## 실제 프로젝트 구조

- 단일 Gradle root `apps/api`, `rootProject.name = 'portal'`. settings.gradle에 include된 하위 프로젝트는 없다.
- `build.gradle`은 Java 21 toolchain, Spring Boot 4.1.2, dependency-management 1.1.7, JaCoCo 0.8.15를 선언한다.
- Wrapper는 Gradle 9.9.1이며 의존성 lockfile·version catalog는 없다.
- Jackson BOM 버전은 2.21.8 및 3.1.8로 재정의한다. 단순 POM 재귀 순회가 Gradle의 버전 선택을 대체하지 못한다.

## 실행 환경 재확인

Windows PATH와 기본 WSL 경로에는 사용 가능한 java/gradle 명령을 찾지 못했지만, 기존 IDE의 번들 Java 21.0.6 및 21.0.7을 읽기 전용 `-version`으로 확인했다. 이전의 '실행 가능한 JDK 없음'은 정정한다. 시스템 JDK·PATH·캐시는 변경하지 않았다.

관측 시 호스트 RAM은 8,106MiB, 가용 RAM 1,072MiB, 디스크 여유 약 30GiB였다. 기존 서비스에 대한 영향을 피하려고 실제 Gradle 실행과 새 Wrapper/의존성 다운로드를 보류했다. 재개 기준 1,536MiB 가용 RAM은 이번 로컬 시험을 위한 보수적 운영 기준이며 Gradle의 실측 필요량이 아니다. 다른 PC/격리 CI에 충분한 자원이 있으면 해당 환경에서 이어갈 수 있다.

| 요청 configuration | 실제 Gradle 해석 | 선택 버전·전체 개수 |
| --- | --- | --- |
| runtimeClasspath | 미실행 | 미확인 |
| compileClasspath | 미실행 | 미확인 |
| testRuntimeClasspath | 미실행 | 미확인 |

기존 직접 선언 15개/고유 좌표 12개와 POM 관계 41개는 유지한다. 실제 해결 그래프를 얻지 않았으므로 기존 POM 조사와의 선택 버전 차이도 아직 비교할 수 없다. 이번 보완은 그 수치를 Gradle 결과로 승격하거나 전체 의존성 개수를 추정하지 않았다.

## 안전한 재개 방법 — 이번에는 미실행

1. 호스트 여유 메모리를 다시 관측한다. 기존 서비스를 종료하거나 Docker/WSL 한도를 바꾸지 않는다. 이 PC의 여유가 계속 부족하면 승인된 별도 빌드 환경을 사용한다.
2. `apps/api`의 변경 없는 사본을 새 임시 경로에 준비하고 모든 소스·설정 SHA-256을 비교한다. 기존 13개 문서의 백업도 별도 임시 경로에 보존했다.
3. 해당 프로세스에만 번들 JDK 또는 별도 준비된 JDK 21의 JAVA_HOME을 지정한다. 시스템 PATH/JAVA_HOME은 바꾸지 않는다.
4. GRADLE_USER_HOME과 project-cache-dir를 모두 새 임시 경로로 지정한다. 기존 Gradle 캐시는 읽거나 복사해 실행 캐시로 사용하지 않는다.
5. 실제 Wrapper 9.9.1을 사용한다. 다른 설치된 Gradle 9.4 등으로 대체해 결과를 확정하지 않는다. Wrapper가 다운로드되면 공식 배포 checksum을 확인한다.
6. 최초 실행은 병렬 작업·configuration cache·build cache를 끄고 worker 1, 작은 JVM 예산에서 시작한다. 메타데이터 분석만 실행하고 bootRun/build/test/DB 작업을 하지 않는다. OOM·부족한 자원·해석 실패 시 중단한다. 작은 JVM 값은 성공 보장값이 아니다.
7. 세 configuration 각각의 ResolutionResult에서 선택된 component와 요청→선택 edge, unresolved dependency를 저장한다. direct는 root dependency edge로 판단하고 BOM constraint/platform은 실행 JAR과 구분한다.
8. Gradle 보고에서 실제 선택된 버전으로 POM/LICENSE/NOTICE를 수집하고 기존 `backend-direct.csv`의 BOM 후보 버전과 차이를 기록한다. 모든 configuration이 성공하기 전 '전체 그래프 확보'로 표시하지 않는다.

구체적인 dependencies 명령은 [재검증 절차](regeneration.md)에 있다. bootJar 대조는 별도 승인된 빌드 산출물이 확보된 뒤 수행한다. 이 조사에서는 Wrapper·JDK 설치, Gradle 실행, Docker·DB 실행을 하지 않았다.
