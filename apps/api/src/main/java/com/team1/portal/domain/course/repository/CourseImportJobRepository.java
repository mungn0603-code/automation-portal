package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.CourseImportJob;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CourseImportJobRepository extends JpaRepository<CourseImportJob, Long> {

    // 적용·취소를 같은 작업 잠금으로 직렬화하고 현재 상태·version 확인
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from CourseImportJob j where j.id = :id")
    Optional<CourseImportJob> findLockedById(@Param("id") Long id);
}
