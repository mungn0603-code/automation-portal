# NLP 권한 관리 도구: 사전 점검·승인된 적용·복원 후 재적용

현재 실제 개발 DB에는 적용하지 않았다. 모든 적용 검증은 독립 컨테이너에서 수행한다.
이 도구는 Docker 시작·중지·재생성, 데이터 초기화, 기존 비밀번호·소유권 변경을 하지 않는다.

## 정책

- `public` 스키마의 PUBLIC USAGE만 회수한다. PUBLIC CREATE가 이미 있으면 자동 회수하지 않고 중단한다.
- 기존 Spring 계정 `automation_portal`에 public USAGE를 명시적으로 보존한 뒤 공용 권한을 회수한다.
  기존 CREATE 등 다른 권한은 추가하거나 제거하지 않는다. Flyway의 스키마 변경 권한은 사전에 갖고 있어야 한다.
- NLP 런타임 역할은 LOGIN/NOINHERIT/NOSUPERUSER/NOCREATEDB/NOCREATEROLE/NOREPLICATION/NOBYPASSRLS이다.
  역할 멤버십과 객체 소유권을 허용하지 않는다.
- `nlp` 스키마 USAGE와 명시적으로 승인된 테이블 CRUD, 그 테이블에 연결된 시퀀스 USAGE만 부여한다.
- `nlp` 스키마 CREATE는 NOLOGIN 객체 생성 역할에만 부여한다. 런타임에는 DDL·TRUNCATE·setval을 주지 않는다.
- PUBLIC CONNECT/TEMPORARY, pg_catalog·information_schema는 유지한다. 다른 DB 접속이나 임시 객체 생성 금지를 의미하지 않는다.
- 현재 NLP 앱의 DB 전환이나 pgvector 설치는 포함하지 않는다.

## 기본 실행은 읽기 전용

다음은 **향후 실제 DB 적용 전 검토용 예시**이며 이번 작업에서 실행하지 않는다.
프로젝트 루트에서 실행하면 현재 Compose의 실행 중인 `db`에 접속한다.

```powershell
python -B ops/nlp_permissions.py --expect-database automation_portal_dev --expect-admin automation_portal --backend-role automation_portal
```

기본값은 `BEGIN READ ONLY`이다. 필요한 새 비밀번호를 요구하거나 전송하지 않고 역할·스키마를 만들지 않는다.
접속 DB/관리 계정이 기대값과 다르면 실패한다. 관리자 접속에는 기존 컨테이너의 POSTGRES 설정을 사용한다.
`--compose-file`, `--env-file`, `--project-name`으로 대상을 명시할 수 있지만 대상 확인은 생략할 수 없다.
DB명과 관리자명이 같아도 서로 다른 클러스터일 수 있다. 이 검사는 클러스터의 고유 신원을 보장하지 않는다.
적용 전에 `docker compose ls`와 대상 프로젝트의 `ps`로 컨테이너·환경·마운트 경로를 확인한다.
CLI 적용은 `--project-name`을 반드시 명시해야 하며, 부모 셸의 COMPOSE/POSTGRES 환경변수도 확인한다.
프로젝트 이름도 환경 간 같을 수 있으므로 Docker context까지 확인하고, 실제 환경 적용은 별도 승인한다.

## 별도 승인 이후의 적용 예시 — 현재 실행 금지

```powershell
python -B ops/nlp_permissions.py --expect-database automation_portal_dev --expect-admin automation_portal --backend-role automation_portal --project-name automation-portal --apply --allow-public-usage-revoke
```

`--apply`와 `--allow-public-usage-revoke`를 모두 지정해야 한다. 적용 직전 읽기 전용 점검을 다시 실행한다.
전체 변경은 한 트랜잭션이며 사후 조건 실패도 롤백한다.
관리 세션은 트랜잭션 안에서만 pg_catalog 검색 경로와 5초 잠금·60초 SQL/유휴 트랜잭션 제한을 사용한다.
다른 서비스 세션이나 서버 전역 설정은 바꾸지 않는다.
새 역할 비밀번호를 전송하는 트랜잭션에서는 오류 SQL/CONTEXT가 DB 로그에 남지 않도록
`log_min_error_statement=panic`, `log_error_verbosity=terse`를 세션 내에서만 설정한다.
클라이언트 오류는 원문뿐 아니라 SQL/JSON 이스케이프된 비밀번호도 마스킹한다.

- 새 NLP 역할을 만들 때만 `NLP_DB_PASSWORD` 프로세스 환경변수에 32자 이상 비밀번호를 안전하게 공급한다.
  값은 SQL 파일·명령 인자·문서·출력에 넣지 않는다. 실행 후 환경변수를 제거한다.
- 기존 NLP 역할이 있으면 supplied password를 DB로 보내지도 않고, 비밀번호를 변경하지 않는다.
- 새 비밀번호 공급 시 SQL 본문/시간 기반 로깅이나 알려진 감사 로깅이 감지되면 중단한다.
  로깅·감사 설정을 자동으로 끄지 않는다. 별도 감사/프록시 로깅도 운영자가 먼저 점검해야 한다.
- 기본 역할 이름은 `automation_portal_nlp`, `automation_portal_nlp_owner`이며 옵션으로 지정할 수 있다.
- 테이블이 없다면 역할·스키마 기반만 준비한다. 테이블 생성이나 운영 시 자동 시딩을 하지 않는다.
- 실제 NLP 테이블이 생긴 뒤 `--table <확정된_이름>`을 반복해 승인된 기존 테이블을 명시한다.
  목록에 없는 NLP 테이블/뷰 등이 있으면 자동으로 권한을 확장하지 않고 중단한다.
- `--grant-future`는 선택 사항이며 기본 비활성이다. 켜면 NOLOGIN 생성 역할이 nlp에서 만드는
  미래 객체에도 CRUD/시퀀스 USAGE를 부여한다. 실제 객체 생성자가 그 역할인지 먼저 합의해야 한다.
  이전 미래 권한이 남아 있는데 이 옵션을 생략하면 조용히 정책을 바꾸지 않고 중단한다.

## 기존 상태를 안전하게 처리하는 조건

이 도구는 예상과 다른 상태를 고치려고 기존 계정을 강등하거나 권한을 무차별 회수하지 않는다.
다음은 사전 점검 실패 대상으로, 먼저 원인과 영향 범위를 검토해야 한다.

- 잘못된 DB/관리 계정, 관리 권한 부족, 기존 backend LOGIN 역할 없음
- 정책 역할 이름 충돌, 관리자 속성, 예상하지 않은 역할 멤버십·전역 설정·객체 소유권
- NLP의 기존 public 직접 권한 또는 허용 범위를 넘는 객체/열 권한·권한 위임
- 예상하지 않은 nlp 스키마 소유자, SECURITY DEFINER 루틴, 미승인 객체
- PUBLIC CREATE 또는 다른 애플리케이션 스키마의 공개 접근
- 다른 비관리자 사용자 정의 역할(LOGIN/NOLOGIN)의 public 의존성

다른 서비스 역할이 public을 사용한다면 팀에서 확인한 역할만 `--public-role <이름>`으로 명시한다.
명시된 역할에 USAGE를 보존한 뒤 PUBLIC USAGE를 회수한다. 모든 역할을 자동 허용하지 않는다.
PUBLIC은 모든 계정이 받는 공통 권한이다. 여기에 의존하던 서비스·배치·운영 도구는
테이블 SELECT 권한이 있어도 public 객체 조회에서 `42501` 오류가 발생할 수 있다.
LOGIN 계정뿐 아니라 SET ROLE 및 SECURITY DEFINER에서 쓰는 NOLOGIN 역할도 사전에 조사한다.
도구는 미승인 사용자 정의 비관리자 역할이 public에 접근 가능하면 보수적으로 중단한다.
`--public-role`은 ACL을 보존할 역할을 승인하는 옵션이며, 이름만 보고 모든 역할을 추가해서는 안 된다.
슈퍼유저는 스키마 권한 검사를 우회하므로 슈퍼유저 조회 성공만으로 서비스 권한을 판정하지 않는다.
DB 내 공유 ACL 변경은 해당 DB 전체 서비스에 영향을 줄 수 있고, 새 역할은 클러스터 전체에 생성된다.
실제 적용 전에는 다른 DB에서 같은 역할 이름을 사용하는지도 확인한다.
도구는 간단한 소문자·숫자·밑줄 식별자를 지원한다. 특수문자 식별자 환경은 별도 검토한다.

## 반복 실행과 기존 서비스

같은 승인 목록으로 반복 실행하면 역할을 중복 생성하지 않고 같은 GRANT/REVOKE 정책을 유지한다.
기존 비밀번호·데이터·스키마/테이블 소유권을 ALTER하지 않는다. Compose, 볼륨, Spring 설정도 바꾸지 않는다.
기존 세션이 권한 조회 결과를 캐시할 수 있으므로 검증은 항상 새 TCP 연결로 한다.
실제 적용 일정에는 연결풀 재연결을 조율하되 도구가 세션을 강제로 종료하지는 않는다.
적용 전에는 실제 Spring 실행 계정·다른 서비스 역할·Flyway 권한·백업·복구 절차를 확인해야 한다.

## 백업·복원 이후 재적용

현재 dump/restore는 `--no-owner --no-privileges`를 유지한다. dump는 클러스터 역할도 저장하지 않는다.
따라서 새 클러스터의 public은 기본 ACL로 생성되며 PUBLIC USAGE 회수도 다시 적용해야 한다.

1. 복원 대상 DB·기존 관리/백엔드 역할·비밀번호를 승인된 복구 절차로 먼저 준비한다.
   이 도구는 backend 역할을 생성하거나 비밀번호를 맞추지 않는다.
2. 기존 절차로 스키마·데이터를 복원한다. 복원 객체는 기존 restore 방식에 따라 복원 관리자 소유이다.
3. 관리 도구의 읽기 전용 점검을 실행한다. 복원 관리자·DB·backend 이름과 승인 객체 목록을 맞춘다.
4. 별도 승인된 **동일 적용 명령**으로 NLP 역할·ACL·PUBLIC USAGE 회수를 재적용한다.
5. 새 NLP TCP 연결에서 nlp CRUD 허용, public 스키마·업무 객체 접근 42501을 확인한다.
6. 기존 backend 계정으로 Flyway 검증·재기동을 확인한다.

**일반 복원 절차에서는 별도 수동 명령이다.** `ops/postgres.py`와 기존 CI 복원 검증은 변경하지 않았다.
`tests/infra/d03_permissions.py`의 격리 통합 검증에서만 복원 직후 관리 도구를 자동 호출한다.
소유권 원복이나 다른 서비스 ACL 전체 복구를 이 도구가 대신하지 않는다.

## 격리 검증 실행

```powershell
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal/tests/infra/d03_permissions.py
```

테스트는 실제 관리 도구와 같은 SQL 엔진을 사용한다. 테스트 역할 이름과 DB만 다르다.
원본에서는 `automation_portal`로 Flyway V1을 적용하며, 복원에서는 새 비관리자 `automation_portal` fixture 계정으로
Spring Boot/Flyway를 검증해 superuser 우회에 기대지 않는 public USAGE 보존을 확인한다.
이 fixture 계정 생성·기본 업무 ACL 준비는 격리 테스트에만 존재한다.

현재 파일들은 기존 개발 DB에 적용하지 않은 상태이며, 운영·개발 적용은 별도 승인 대상이다.
