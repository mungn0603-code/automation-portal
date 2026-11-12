package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.Course;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CourseRepository extends JpaRepository<Course, Long> {
    // 과정 변경과 업무 처리가 같은 순서로 잠금을 획득하도록 과정부터 직렬화
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Course c where c.id = :id")
    Optional<Course> findLockedById(@Param("id") Long id);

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

    // 사업·조직과 과정명·외부 키 부분 검색을 적용한 뒤 미보관 과정을 페이지로 조회한다.
    @EntityGraph(attributePaths = {"business", "orgUnit"})
    @Query("""
            select c from Course c
            where c.business.id = :businessId and c.deletedAt is null
                and (:orgUnitId is null or c.orgUnit.id = :orgUnitId)
                and (:q = '' or locate(lower(:q), lower(c.name)) > 0
                    or locate(lower(:q), lower(c.externalKey)) > 0)
            """)
    Page<Course> search(
            @Param("businessId") Long businessId, // 조회할 사업
            @Param("orgUnitId") Long orgUnitId, // 조직 필터, null이면 전체
            @Param("q") String q, // 앞뒤 공백을 제거한 검색어, 빈 값이면 전체
            Pageable pageable // ID 내림차순 정렬과 페이지 범위
    );

    // 관리용 활성 과정 상세 조회
    Optional<Course> findByIdAndDeletedAtIsNull(Long id);
}
