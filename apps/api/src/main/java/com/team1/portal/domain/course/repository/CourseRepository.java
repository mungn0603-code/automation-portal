package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.Course;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CourseRepository extends JpaRepository<Course, Long> {
    // 보관 여부나 사업에 관계없이 외부 키 전체 중복 검사
    boolean existsByExternalKey(String externalKey);

    // 관리용 기본 목록에서 삭제·보관된 과정을 제외
    Page<Course> findAllByBusiness_IdAndDeletedAtIsNull(Long businessId, Pageable pageable);

    // 관리용 활성 과정 상세 조회
    Optional<Course> findByIdAndDeletedAtIsNull(Long id);
}
