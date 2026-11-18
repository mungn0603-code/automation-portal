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

    // 사업 목록의 과정 수를 한 번에 집계하며 보관 과정도 참조로 포함한다.
    @Query("""
            select c.business.id as businessId, count(c) as courseCount
            from Course c where c.business.id in :ids group by c.business.id
            """)
    List<CourseCount> countCourses(@Param("ids") List<Long> ids);

    interface CourseCount {
        // 집계 대상 사업 ID를 반환한다.
        Long getBusinessId();

        // 해당 사업에 남아 있는 전체 과정 수를 반환한다.
        long getCourseCount();
    }
}
