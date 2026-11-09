# V2 적용 전 확인

V2는 조직 코드 제거, 과정 외부 키 전체 고유화, 시드 생성 행 기록 테이블,
리더 유형·열람 대상 화면 구분을 추가한다. V1은 변경하지 않는다.

실제 PostgreSQL에 적용하기 전에 대상 DB와 Flyway 이력을 확인하고 다음 읽기 전용 SQL로 데이터를 확인한다.

```sql
-- 결과가 있으면 외부 키 충돌 해소가 필요. 다른 사업의 과정을 자동 병합하지 않는다.
SELECT external_key, count(*) FROM courses
GROUP BY external_key HAVING count(*) > 1;

-- 결과가 있으면 리더 유형·열람 대상에 대한 명시적인 이관값을 정해야 한다.
SELECT id, user_id, role, scope_type, org_unit_id
FROM user_roles WHERE role IN ('LEADER', 'VIEWER');

-- V1에서 생성된 제약 이름과 정의가 일치하는지 확인한다.
SELECT conrelid::regclass, conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid IN ('org_units'::regclass, 'courses'::regclass, 'user_roles'::regclass);
```

기존 LEADER·VIEWER 행이 있으면 현재 V2의 필수값 제약 검사가 실패한다.
유형을 추측해서 채우지 말고, 실제 값에 합의한 후 V2의 컬럼 추가와 제약 추가 사이에
확정한 ID별 데이터 이관을 반영한다. 기존 행을 임의 삭제해서 통과시키지 않는다.
빈 DB는 이관값 없이 V1→V2로 진행할 수 있다.

조직 code 및 교체하는 고유 제약의 의존 객체도 확인한다. V2는 CASCADE를 사용하지 않으므로
의존 객체가 있으면 자동 삭제하지 않고 실패한다. PostgreSQL의 트랜잭션 마이그레이션으로 실행하며,
오류 발생 시 Flyway 결과와 롤백 여부를 확인한다. 적용된 V2 파일은 이후 수정하지 않는다.

리더 유형은 기록용이며 두 유형 모두 조직 범위로 동작한다.
열람 대상은 화면 종류이며 VIEWER에 실제 담당자·리더·관리자 쓰기 권한을 부여하지 않는다.
기존 접근 범위와 폐쇄 조직 비공개 정책은 별개로 적용한다.
V2는 저장 구조와 응답 계약 변경이며, 실제 인증·권한 검사는 후속 작업이다.
로그인 테스트용 최소 입력은 [실행 안내](development-seed.md)를 참고한다.
전체 예시 데이터 입력·삭제는 N06의 별도 작업이며, 로그인 최소 입력은 생성 기록을 저장하지 않는다.
`seed_records`에는 기존 시드 행을 소급 등록하지 않는다.
