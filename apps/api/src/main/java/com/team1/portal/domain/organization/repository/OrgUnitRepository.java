package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrgUnitRepository extends JpaRepository<OrgUnit, Long> {
    Optional<OrgUnit> findByName(String name);

    // 기존 소속 유지와 신규 목적지 검사를 구분하기 위해 비활성 조직도 조회
    List<OrgUnit> findAllByNameIn(Collection<String> names);

    // 활성 조직을 표시 순서·ID 순으로 조회
    List<OrgUnit> findAllByActiveTrueOrderBySortOrderAscIdAsc();

    // 숨긴 항목과 폐쇄 조직도 관리 목록에서 표시한다.
    List<OrgUnit> findAllByOrderBySortOrderAscIdAsc();

    // 현재 버전을 확인하고 조직 표시 설정 변경을 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrgUnit o where o.id = :id")
    Optional<OrgUnit> findLockedById(@Param("id") Long id);

    // 보관 과정·모든 상태의 사용자·역할 참조를 관리 목록에 일괄 집계한다.
    @Query(value = """
            SELECT o.id AS "orgUnitId",
                (SELECT count(*) FROM courses c WHERE c.org_unit_id = o.id) AS "courseCount",
                (SELECT count(*) FROM users u WHERE u.org_unit_id = o.id) AS "userCount",
                (EXISTS (SELECT 1 FROM courses c WHERE c.org_unit_id = o.id)
                 OR EXISTS (SELECT 1 FROM users u WHERE u.org_unit_id = o.id)
                 OR EXISTS (SELECT 1 FROM user_roles r WHERE r.org_unit_id = o.id)) AS "inUse"
            FROM org_units o WHERE o.id IN (:ids)
            """, nativeQuery = true)
    List<Usage> findUsage(@Param("ids") List<Long> ids);

    interface Usage {
        // 집계 대상 조직 ID를 반환한다.
        Long getOrgUnitId();

        // 보관을 포함한 전체 과정 수를 반환한다.
        long getCourseCount();

        // 비활성·대기 계정을 포함한 현재 소속 사용자 수를 반환한다.
        long getUserCount();

        // 다른 소속 사용자의 역할 참조도 사용 중으로 본다.
        boolean getInUse();
    }
}
