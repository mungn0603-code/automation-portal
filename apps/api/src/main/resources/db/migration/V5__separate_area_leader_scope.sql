-- 영역 리더의 지정 영역을 담당·열람 영역과 분리한다.
ALTER TABLE user_roles ADD COLUMN area_id bigint REFERENCES areas(id);

-- 원본 user_roles.csv에 명시된 역할만 이관한다. user_areas 전체를 리더 권한으로 복사하지 않는다.
UPDATE user_roles r
SET area_id = a.id
FROM users u, areas a
WHERE r.user_id = u.id AND r.role = 'LEADER' AND r.leader_type = 'AREA'
  AND u.email = 'lead01@example.com' AND a.name = '영역 2';

-- 원본 밖의 기존 영역 리더는 지정 영역을 확인한 명시적 이관이 필요하다.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM user_roles
               WHERE role = 'LEADER' AND leader_type = 'AREA' AND area_id IS NULL) THEN
        RAISE EXCEPTION '영역 리더의 지정 영역을 명시적으로 이관해야 합니다. user_areas에서 추정할 수 없습니다.';
    END IF;
END $$;

ALTER TABLE user_roles ADD CONSTRAINT chk_role_area CHECK (
    (role = 'LEADER' AND leader_type = 'AREA' AND area_id IS NOT NULL)
    OR ((role <> 'LEADER' OR leader_type <> 'AREA') AND area_id IS NULL)
);

ALTER TABLE user_roles DROP CONSTRAINT uq_user_roles_assignment;
ALTER TABLE user_roles ADD CONSTRAINT uq_user_roles_assignment UNIQUE NULLS NOT DISTINCT
    (user_id, role, scope_type, org_unit_id, leader_type, viewer_target_role, area_id);
