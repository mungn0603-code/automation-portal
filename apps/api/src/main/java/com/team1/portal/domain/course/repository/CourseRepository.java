package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.Course;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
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

    // 자식 배정만 바뀌는 경우에도 실제 변경일 때 과정 버전을 즉시 증가
    @Lock(LockModeType.PESSIMISTIC_FORCE_INCREMENT)
    @Query("select c from Course c where c.id = :id")
    Optional<Course> findLockedForAssignmentChange(@Param("id") Long id);

    // 보관 여부나 사업에 관계없이 외부 키 전체 중복 검사
    boolean existsByExternalKey(String externalKey);

    // CSV 외부 키를 다른 사업·보관 과정까지 포함해 일괄 대조
    @EntityGraph(attributePaths = {"business", "orgUnit"})
    List<Course> findAllByExternalKeyIn(Collection<String> externalKeys);

    // CSV에 없는 과정 안내를 ID 순서로 만들기 위한 같은 사업 목록
    List<Course> findAllByBusiness_IdAndDeletedAtIsNullOrderByIdAsc(Long businessId);

    // 관리용 기본 목록에서 삭제·보관된 과정을 제외
    Page<Course> findAllByBusiness_IdAndDeletedAtIsNull(Long businessId, Pageable pageable);

    // 관리용 활성 과정 상세 조회
    Optional<Course> findByIdAndDeletedAtIsNull(Long id);
}
