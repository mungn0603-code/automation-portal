package com.team1.portal.domain.template.repository;

import com.team1.portal.domain.template.entity.TaskTemplate;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface TaskTemplateRepository extends JpaRepository<TaskTemplate, Long> {
    // 템플릿을 미리 로딩하지 않고 대상 과정 잠금에 필요한 사업 ID만 조회
    @Query("select t.business.id from TaskTemplate t where t.id = :id")
    Optional<Long> findBusinessId(@Param("id") Long id);

    // 과정 잠금 뒤 최신 템플릿 버전을 읽고 변경을 직렬화
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TaskTemplate t where t.id = :id")
    Optional<TaskTemplate> findLockedById(@Param("id") Long id);

    // 신규 과정 등록 시 해당 사업의 활성 템플릿 전체를 순서대로 조회
    java.util.List<TaskTemplate> findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(Long businessId);

    // 이관 대상 템플릿을 사업과 파일의 키로 확인한다.
    Optional<TaskTemplate> findByBusiness_IdAndTemplateKey(Long businessId, String templateKey);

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
