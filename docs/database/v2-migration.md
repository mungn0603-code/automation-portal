# 기존 DB의 V2 이관 확인

이 문서는 **V1에 사용자·과정 데이터가 있는 DB**를 V2로 올릴 때만 사용한다.
새 개발 DB는 [실행 안내](../development/backend-local.md)대로 시작하면 전체 Flyway 마이그레이션이 순서대로 적용된다.
현재 스키마와 권한 설명은 [DB 안내](README.md)를 따른다.

## 읽기 전용 사전 확인

대상 DB·백업·Flyway 적용 버전을 먼저 확인한다. 아래 SQL은 데이터를 변경하지 않는다.

```sql
-- V2는 external_key를 시스템 전체 고유로 바꾼다.
SELECT external_key, count(*) FROM courses
GROUP BY external_key HAVING count(*) > 1;

-- V2에서 LEADER는 leader_type, VIEWER는 viewer_target_role이 필수가 된다.
SELECT id, user_id, role, scope_type, org_unit_id
FROM user_roles WHERE role IN ('LEADER', 'VIEWER');

-- 조직 code와 교체 대상 제약의 실제 정의·의존성을 확인한다.
SELECT conrelid::regclass, conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid IN ('org_units'::regclass, 'courses'::regclass, 'user_roles'::regclass);
```

중복 외부 키나 기존 LEADER/VIEWER가 있으면 자동 이관되지 않을 수 있다. 다른 사업의 과정을 병합하거나 역할을 추정해 채우지 않는다.
백엔드 담당자와 실제 데이터 이관값·적용 절차를 정한 뒤 진행한다. 이미 적용된 V2 파일을 수정하거나 기존 행을 삭제해 통과시키지 않는다.
V2는 의존 객체를 CASCADE로 지우지 않으며 실패 시 Flyway 로그와 롤백 여부를 확인한다.

## 이후 V5에서 멈추는 경우

V5는 영역 리더의 지정 영역을 user_roles.area_id로 분리한다.
원본의 lead01@example.com 역할만 이름이 `영역 2`인 영역으로 이관하고, 지정 영역을 알 수 없는 다른 기존 영역 리더가 있으면 중단한다.
user_areas를 리더 범위로 복사하지 말고 실제 지정 근거로 이관 절차를 준비한다. 기존 user_areas는 V5에서 일괄 삭제하지 않는다.

개발 데이터가 필요하면 마이그레이션 성공 후 [통합 시드](development-seed.md)를 실행한다.
