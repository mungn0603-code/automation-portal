package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class ReadableOptionRepository {
    private final EntityManager em;

    // 업무·배정이 없는 과정도 포함해 선택 사업의 비보관 과정과 조직을 함께 읽는다.
    public List<Course> courses(long businessId) {
        return em.createQuery("""
                select c from Course c join fetch c.orgUnit
                where c.business.id = :businessId and c.deletedAt is null
                order by c.orgUnit.sortOrder, c.orgUnit.id, c.id
                """, Course.class).setParameter("businessId", businessId).getResultList();
    }

    // 기존 업무의 비활성 영역도 조회 선택에서 누락하지 않도록 전체 설정을 읽는다.
    public List<Area> areas() {
        return em.createQuery("select a from Area a order by a.sortOrder, a.id", Area.class).getResultList();
    }

    // 사용자 자신의 현재 과정·영역 배정만 일괄 조회한다.
    public List<CourseAssignee> assignments(long userId, long businessId) {
        return em.createQuery("""
                select a from CourseAssignee a join fetch a.course c join fetch a.area
                where a.user.id = :userId and c.business.id = :businessId and c.deletedAt is null
                """, CourseAssignee.class).setParameter("userId", userId)
                .setParameter("businessId", businessId).getResultList();
    }
}
