package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.CourseAssignee;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface CourseAssigneeRepository extends JpaRepository<CourseAssignee, Long> {
    // 페이지 내 과정들의 배정을 일괄 조회해 과정별 추가 쿼리 방지
    @EntityGraph(attributePaths = {"course", "area", "user"})
    List<CourseAssignee> findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
            Collection<Long> courseIds // 현재 페이지의 과정 ID
    );
}
