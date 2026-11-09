package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.CourseImportRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseImportRowRepository extends JpaRepository<CourseImportRow, Long> {

    // 원래 CSV 레코드 순서로 작업별 행과 전체 건수를 함께 조회
    Page<CourseImportRow> findByJob_IdOrderByRowNumberAsc(Long jobId, Pageable pageable);
}
