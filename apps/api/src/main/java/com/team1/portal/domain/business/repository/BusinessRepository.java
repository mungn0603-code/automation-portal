package com.team1.portal.domain.business.repository;

import com.team1.portal.domain.business.entity.Business;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BusinessRepository extends JpaRepository<Business, Long> {
    // 기존 사업을 이름으로 찾아 시드 중복 입력 방지
    Optional<Business> findByName(String name);

    // 관리 지식에 새로 연결할 사업 중 활성 상태인 건수를 조회한다.
    long countByIdInAndActiveTrue(List<Long> ids);

    // 활성 사업을 표시 순서·ID 순으로 조회
    List<Business> findAllByActiveTrueOrderBySortOrderAscIdAsc();
}
