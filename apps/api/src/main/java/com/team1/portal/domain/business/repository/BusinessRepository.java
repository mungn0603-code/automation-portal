package com.team1.portal.domain.business.repository;

import com.team1.portal.domain.business.entity.Business;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface BusinessRepository extends JpaRepository<Business, Long> {
    // 기존 사업을 이름으로 찾아 시드 중복 입력 방지
    Optional<Business> findByName(String name);

    // 관리 지식에 새로 연결할 사업 중 활성 상태인 건수를 조회한다.
    long countByIdInAndActiveTrue(List<Long> ids);

    // 활성 사업을 표시 순서·ID 순으로 조회
    List<Business> findAllByActiveTrueOrderBySortOrderAscIdAsc();

    // 숨긴 사업을 포함해 관리 화면의 순서대로 조회한다.
    List<Business> findAllByOrderBySortOrderAscIdAsc();

    // 같은 사업의 변경은 현재 버전 확인과 함께 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Business b where b.id = :id")
    Optional<Business> findLockedById(@Param("id") Long id);

    // 보관·비활성·삭제 표시된 원본도 포함해 모든 직접 FK 참조를 한 번에 확인한다.
    @Query(value = """
            SELECT b.id AS "businessId",
                (SELECT count(*) FROM courses c WHERE c.business_id = b.id) AS "courseCount",
                (EXISTS (SELECT 1 FROM courses c WHERE c.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM task_templates t WHERE t.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM document_businesses d WHERE d.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM qa_businesses q WHERE q.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM nlp_intent_businesses n WHERE n.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM question_logs l WHERE l.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM course_import_jobs j WHERE j.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM tags t WHERE t.business_id = b.id)
                 OR EXISTS (SELECT 1 FROM api_client_businesses a WHERE a.business_id = b.id)) AS "inUse"
            FROM businesses b WHERE b.id IN (:ids)
            """, nativeQuery = true)
    List<Usage> findUsage(@Param("ids") List<Long> ids);

    interface Usage {
        // 집계 대상 사업 ID를 반환한다.
        Long getBusinessId();

        // 보관을 포함한 전체 과정 수를 반환한다.
        long getCourseCount();

        // 과정 수와 별개로 하나 이상의 직접 참조가 남아 있는지 반환한다.
        boolean getInUse();
    }
}
