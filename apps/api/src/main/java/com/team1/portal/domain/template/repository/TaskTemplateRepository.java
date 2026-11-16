package com.team1.portal.domain.template.repository;

import com.team1.portal.domain.template.entity.TaskTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskTemplateRepository extends JpaRepository<TaskTemplate, Long> {
    // 신규 과정 등록 시 해당 사업의 활성 템플릿 전체를 순서대로 조회
    java.util.List<TaskTemplate> findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(Long businessId);

    // 같은 사업 안에 동일한 템플릿 키가 있는지 확인
    boolean existsByBusiness_IdAndTemplateKey(
            Long businessId,
            String templateKey
    );

    // 사업별 활성 템플릿을 요청한 정렬·페이지 조건으로 조회
    Page<TaskTemplate> findAllByBusiness_IdAndActiveTrue(
            Long businessId,
            Pageable pageable
    );

    // 관리자가 비활성 템플릿을 다시 찾아 활성화할 수 있도록 조회
    Page<TaskTemplate> findAllByBusiness_IdAndActiveFalse(Long businessId, Pageable pageable);

    // 관리 화면에서 활성 여부와 관계없이 사업의 템플릿을 조회
    Page<TaskTemplate> findAllByBusiness_Id(Long businessId, Pageable pageable);
}
