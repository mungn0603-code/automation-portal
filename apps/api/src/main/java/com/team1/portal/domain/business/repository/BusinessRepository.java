package com.team1.portal.domain.business.repository;

import com.team1.portal.domain.business.entity.Business;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BusinessRepository extends JpaRepository<Business, Long> {
    // 활성 사업을 표시 순서·ID 순으로 조회
    List<Business> findAllByActiveTrueOrderBySortOrderAscIdAsc();
}
