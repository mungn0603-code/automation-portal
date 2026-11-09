package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.CourseImportRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseImportRowRepository extends JpaRepository<CourseImportRow, Long> {

    // 적용 전 검증은 페이지와 무관하게 작업의 모든 행을 원래 순서로 조회
    java.util.List<CourseImportRow> findAllByJob_IdOrderByRowNumberAsc(Long jobId);

    // 원래 CSV 레코드 순서로 작업별 행과 전체 건수를 함께 조회
    Page<CourseImportRow> findByJob_IdOrderByRowNumberAsc(Long jobId, Pageable pageable);
}
