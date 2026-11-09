package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrgUnitRepository extends JpaRepository<OrgUnit, Long> {
    Optional<OrgUnit> findByName(String name);

    // 기존 소속 유지와 신규 목적지 검사를 구분하기 위해 비활성 조직도 조회
    List<OrgUnit> findAllByNameIn(Collection<String> names);

    // 활성 조직을 표시 순서·ID 순으로 조회
    List<OrgUnit> findAllByActiveTrueOrderBySortOrderAscIdAsc();
}
