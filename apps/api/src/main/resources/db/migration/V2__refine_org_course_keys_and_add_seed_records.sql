-- 조직 CSV에 없는 불필요한 code 컬럼을 제거하고, 고유한 이름으로 조직을 조회하기 위해 변경.
ALTER TABLE org_units DROP COLUMN code;

-- CSV 재가져오기 시 사업 구분 없이 같은 과정을 식별하도록 외부 키의 전체 중복을 방지.
ALTER TABLE courses ADD CONSTRAINT uq_courses_external_key UNIQUE (external_key);
-- 외부 키 단독 고유 제약이 기존 사업별 고유 제약을 포함하므로 중복 제약을 제거.
ALTER TABLE courses DROP CONSTRAINT courses_business_id_external_key_key;

-- 시연 후 시드가 생성한 데이터만 삭제할 수 있도록 테이블명과 행 ID를 기록할 공간을 마련.
CREATE TABLE seed_records (
    table_name varchar(100) NOT NULL,
    row_id bigint NOT NULL,
    PRIMARY KEY (table_name, row_id)
);

-- 실제 접근 범위와 별개로 리더 유형 및 열람할 화면 종류를 보존.
ALTER TABLE user_roles
    ADD COLUMN leader_type varchar(20),
    ADD COLUMN viewer_target_role varchar(20);

-- 기존 유형은 추측하지 않음. 미분류 리더·열람 계정이 있으면 명시적인 데이터 이관이 필요.
-- 리더만 유형을 필수로 갖고, 나머지 역할에는 리더 유형을 지정하지 못하도록 제한.
ALTER TABLE user_roles ADD CONSTRAINT chk_role_leader_type CHECK (
    (role = 'LEADER' AND leader_type IS NOT NULL AND leader_type IN ('ORG_UNIT', 'AREA'))
    OR (role <> 'LEADER' AND leader_type IS NULL)
);

-- 열람 전용만 대상 화면을 필수로 갖고, 실제 쓰기 역할과 구분되도록 제한.
ALTER TABLE user_roles ADD CONSTRAINT chk_role_viewer_target CHECK (
    (role = 'VIEWER' AND viewer_target_role IS NOT NULL
        AND viewer_target_role IN ('ASSIGNEE', 'LEADER', 'ADMIN'))
    OR (role <> 'VIEWER' AND viewer_target_role IS NULL)
);

-- 같은 사용자에게 화면 종류·리더 유형별 역할을 부여할 수 있도록 중복 기준을 확장.
ALTER TABLE user_roles
    DROP CONSTRAINT user_roles_user_id_role_scope_type_org_unit_id_key,
    ADD CONSTRAINT uq_user_roles_assignment UNIQUE NULLS NOT DISTINCT
        (user_id, role, scope_type, org_unit_id, leader_type, viewer_target_role);
