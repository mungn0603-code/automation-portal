package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.Area;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;

public interface AreaRepository extends JpaRepository<Area, Long> {
    Optional<Area> findByCode(String code);

    // 활성 영역을 표시 순서·ID 순으로 조회
    List<Area> findAllByActiveTrueOrderBySortOrderAscIdAsc();
}
