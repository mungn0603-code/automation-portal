package com.team1.portal.domain.template.repository;

import com.team1.portal.domain.template.entity.TaskTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TaskTemplateRepository extends JpaRepository<TaskTemplate, Long> {
    // 신규 과정 등록 시 해당 사업의 활성 템플릿 전체를 순서대로 조회
    java.util.List<TaskTemplate> findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(Long businessId);

    // 같은 사업 안에 동일한 템플릿 키가 있는지 확인
    boolean existsByBusiness_IdAndTemplateKey(
            Long businessId,
            String templateKey
    );

    // 활성 템플릿만 ID로 조회
    Optional<TaskTemplate> findByIdAndActiveTrue(Long id);

    // 사업별 활성 템플릿을 요청한 정렬·페이지 조건으로 조회
    Page<TaskTemplate> findAllByBusiness_IdAndActiveTrue(
            Long businessId,
            Pageable pageable
    );
}
