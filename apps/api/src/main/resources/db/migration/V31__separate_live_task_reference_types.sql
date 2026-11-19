-- 기준 종류가 다른 완료 스냅샷과 새 발생분을 함께 보존한다.
-- 같은 과정·템플릿·단일 기준 종류의 현재 업무는 여전히 한 건만 허용한다.
DROP INDEX uq_task_live_single;

CREATE UNIQUE INDEX uq_task_live_single
    ON tasks (course_id, template_id, reference_type_snapshot)
    WHERE NOT is_superseded AND reference_type_snapshot <> 'MONTH_END';
