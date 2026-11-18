package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.Area;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Optional;
import java.util.List;

public interface AreaRepository extends JpaRepository<Area, Long> {
    Optional<Area> findByCode(String code);

    // 원본 템플릿의 영역 이름을 실제 영역으로 연결
    Optional<Area> findByName(String name);

    // 활성 영역을 표시 순서·ID 순으로 조회
    List<Area> findAllByActiveTrueOrderBySortOrderAscIdAsc();

    // 숨긴 영역도 표시 순서대로 관리 목록에 제공한다.
    List<Area> findAllByOrderBySortOrderAscIdAsc();

    // 영역 설정 변경을 현재 버전 검사와 함께 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Area a where a.id = :id")
    Optional<Area> findLockedById(@Param("id") Long id);

    // 배정과 업무에 중복으로 등장한 과정은 한 번만 세며 모든 직접 참조를 사용 중으로 본다.
    @Query(value = """
            SELECT a.id AS "areaId",
                (SELECT count(*) FROM (
                    SELECT t.course_id FROM tasks t WHERE t.area_id = a.id
                    UNION
                    SELECT c.course_id FROM course_assignees c WHERE c.area_id = a.id
                ) linked_courses) AS "courseCount",
                (SELECT count(*) FROM user_areas u WHERE u.area_id = a.id) AS "userCount",
                (EXISTS (SELECT 1 FROM user_areas u WHERE u.area_id = a.id)
                 OR EXISTS (SELECT 1 FROM user_roles r WHERE r.area_id = a.id)
                 OR EXISTS (SELECT 1 FROM course_assignees c WHERE c.area_id = a.id)
                 OR EXISTS (SELECT 1 FROM task_templates t WHERE t.area_id = a.id)
                 OR EXISTS (SELECT 1 FROM tasks t WHERE t.area_id = a.id)) AS "inUse"
            FROM areas a WHERE a.id IN (:ids)
            """, nativeQuery = true)
    List<Usage> findUsage(@Param("ids") List<Long> ids);

    interface Usage {
        // 집계 대상 영역 ID를 반환한다.
        Long getAreaId();

        // 현재 배정·보존 업무에 연결된 중복 없는 과정 수를 반환한다.
        long getCourseCount();

        // 비활성 계정을 포함한 담당·열람 영역 지정 사용자 수를 반환한다.
        long getUserCount();

        // 사용자·리더 범위·배정·템플릿·업무 중 참조가 있는지 반환한다.
        boolean getInUse();
    }
}
