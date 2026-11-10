package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.entity.CourseAssignee;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface CourseAssigneeRepository extends JpaRepository<CourseAssignee, Long> {
    // 일정 수정 권한에 필요한 현재 과정 배정 존재 여부만 조회
    boolean existsByCourse_IdAndUser_Id(Long courseId, Long userId);

    // 과정·영역·사용자의 현재 배정 존재 여부만 조회
    boolean existsByCourse_IdAndArea_IdAndUser_Id(Long courseId, Long areaId, Long userId);

    // 페이지 내 과정들의 배정을 일괄 조회해 과정별 추가 쿼리 방지
    @EntityGraph(attributePaths = {"course", "area", "user"})
    List<CourseAssignee> findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
            Collection<Long> courseIds // 현재 페이지의 과정 ID
    );
}
