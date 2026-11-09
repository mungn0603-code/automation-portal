package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;

public interface OrgUnitRepository extends JpaRepository<OrgUnit, Long> {
    Optional<OrgUnit> findByName(String name);

    // 활성 조직을 표시 순서·ID 순으로 조회
    List<OrgUnit> findAllByActiveTrueOrderBySortOrderAscIdAsc();
}
