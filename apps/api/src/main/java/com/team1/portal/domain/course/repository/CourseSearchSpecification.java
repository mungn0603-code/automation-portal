package com.team1.portal.domain.course.repository;

import com.team1.portal.domain.course.dto.CourseListFilter;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class CourseSearchSpecification {
    // 검색 조건 생성 전용 클래스의 인스턴스 생성을 막는다.
    private CourseSearchSpecification() {
    }

    // 검색·조직·진행·배정 조건을 동일한 목록·건수 쿼리에 적용한다.
    public static Specification<Course> of(
            long businessId, // 조회할 사업
            Long orgUnitId, // 조직 필터, null이면 전체
            String keyword, // 공백을 제거한 검색어, 빈 값이면 전체
            CourseListFilter filter, // 진행 상태와 선택적 배정 조건
            LocalDate today, // 한 요청에 고정한 KST 오늘
            boolean archived // true면 보관, false면 미보관 과정
    ) {
        return (course, query, builder) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(builder.equal(course.get("business").get("id"), businessId));
            predicates.add(archived ? builder.isNotNull(course.get("deletedAt"))
                    : builder.isNull(course.get("deletedAt")));
            if (orgUnitId != null) {
                predicates.add(builder.equal(course.get("orgUnit").get("id"), orgUnitId));
            }
            if (!keyword.isEmpty()) {
                var term = builder.lower(builder.literal(keyword));
                predicates.add(builder.or(
                        builder.greaterThan(builder.locate(builder.lower(course.get("name")), term), 0),
                        builder.greaterThan(builder.locate(builder.lower(course.get("externalKey")), term), 0)
                ));
            }
            if (filter.progressStatus() != null) {
                predicates.add(switch (filter.progressStatus()) {
                    case UPCOMING -> builder.greaterThan(course.get("startDate"), today);
                    case ONGOING -> builder.and(builder.lessThanOrEqualTo(course.get("startDate"), today),
                            builder.greaterThanOrEqualTo(course.get("endDate"), today));
                    case ENDED -> builder.lessThan(course.get("endDate"), today);
                });
            }
            Predicate unassigned = null;
            if (filter.hasUnassignedArea() != null || filter.needsAssignmentReview() != null) {
                // 현재 배정된 영역은 이미 비어 있지 않으므로 활성 템플릿 영역의 배정 부재만 검사한다.
                var missing = query.subquery(Integer.class);
                var template = missing.from(TaskTemplate.class);
                var assigned = missing.subquery(Integer.class);
                var assignment = assigned.from(CourseAssignee.class);
                assigned.select(builder.literal(1)).where(
                        builder.equal(assignment.get("course"), course),
                        builder.equal(assignment.get("area"), template.get("area"))
                );
                missing.select(builder.literal(1)).where(
                        builder.equal(template.get("business").get("id"), businessId),
                        builder.isTrue(template.get("active")), builder.isTrue(template.get("area").get("active")),
                        builder.not(builder.exists(assigned))
                );
                unassigned = builder.exists(missing);
                addBoolean(predicates, filter.hasUnassignedArea(), unassigned, builder);
            }
            Predicate inactive = null;
            if (filter.hasInactiveAssignee() != null || filter.needsAssignmentReview() != null) {
                var assigned = query.subquery(Integer.class);
                var assignment = assigned.from(CourseAssignee.class);
                assigned.select(builder.literal(1)).where(
                        builder.equal(assignment.get("course"), course),
                        builder.equal(assignment.get("user").get("status"), UserStatus.INACTIVE)
                );
                inactive = builder.exists(assigned);
                addBoolean(predicates, filter.hasInactiveAssignee(), inactive, builder);
            }
            if (filter.needsAssignmentReview() != null) {
                addBoolean(predicates, filter.needsAssignmentReview(), builder.or(unassigned, inactive), builder);
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
    }

    // 생략은 제한하지 않고 true·false는 각각 존재·부재 조건으로 적용한다.
    private static void addBoolean(
            List<Predicate> predicates, // 결합할 검색 조건
            Boolean requested, // 요청한 존재 여부, null이면 생략
            Predicate exists, // 실제 존재 판정
            CriteriaBuilder builder // 부정 조건을 생성할 빌더
    ) {
        if (requested != null) {
            predicates.add(requested ? exists : builder.not(exists));
        }
    }
}
