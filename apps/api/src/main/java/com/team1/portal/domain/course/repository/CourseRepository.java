package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.Course;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CourseRepository extends JpaRepository<Course, Long>, JpaSpecificationExecutor<Course> {
    // 과정 변경과 업무 처리가 같은 순서로 잠금을 획득하도록 과정부터 직렬화
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Course c where c.id = :id")
    Optional<Course> findLockedById(@Param("id") Long id);

    // 템플릿 변경은 종료일과 관계없이 같은 사업의 비보관 과정을 ID 순서로 먼저 잠금
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Course c where c.business.id = :businessId and c.deletedAt is null order by c.id")
    List<Course> findAllLockedByBusinessId(@Param("businessId") Long businessId);

    // 배정만 변경해도 현재 버전이 일치하는 과정의 버전을 정확히 한 번 증가
    @Modifying(flushAutomatically = true)
    @Query("update Course c set c.version = c.version + 1 where c.id = :id and c.version = :version")
    int incrementAssignmentVersion(
            @Param("id") Long id, // 이미 잠근 변경 대상 과정
            @Param("version") long version // 재검사한 현재 과정 버전
    );

    // 보관 여부나 사업에 관계없이 외부 키 전체 중복 검사
    boolean existsByExternalKey(String externalKey);

    // CSV 외부 키를 다른 사업·보관 과정까지 포함해 일괄 대조
    @EntityGraph(attributePaths = {"business", "orgUnit"})
    List<Course> findAllByExternalKeyIn(Collection<String> externalKeys);

    // CSV에 없는 과정 안내를 ID 순서로 만들기 위한 같은 사업 목록
    List<Course> findAllByBusiness_IdAndDeletedAtIsNullOrderByIdAsc(Long businessId);

    // 같은 검색 조건을 목록·건수에 적용하고 조직·사업은 페이지 단위로 함께 읽는다.
    @Override
    @EntityGraph(attributePaths = {"business", "orgUnit"})
    Page<Course> findAll(Specification<Course> specification, Pageable pageable);

    // 관리용 활성 과정 상세 조회
    Optional<Course> findByIdAndDeletedAtIsNull(Long id);
}
