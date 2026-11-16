package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.stereotype.Component;
import org.springframework.data.jpa.domain.Specification;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import java.util.ArrayList;

@Component
public class TaskReadPolicy {
    // 현재 DB에서 확인한 세션·배정으로 할 일 조회 가능 여부만 판정
    public boolean canRead(
            AuthResponse.UserInfo user, // 현재 계정·역할·사용자 영역
            Course course, // 조회 대상 과정과 조직
            Area area, // 조회 대상 업무 영역
            boolean assignedToCourse, // 현재 사용자가 해당 과정의 어느 영역에든 배정됐는지
            boolean assignedToArea // 현재 사용자가 해당 과정·영역에 배정됐는지
    ) {
        requireActive(user);
        if (hasRole(user, UserRoleType.ADMIN)) {
            return true;
        }
        if (course.getDeletedAt() != null) {
            return false;
        }
        if (course.getOrgUnit().isClosed()) {
            return hasRole(user, UserRoleType.LEADER);
        }
        String orgUnitId = course.getOrgUnit().getId().toString();
        String areaId = area.getId().toString();
        boolean userArea = user.areas().stream().anyMatch(value -> value.id().equals(areaId));
        for (var role : user.roles()) {
            if (role.role() == UserRoleType.LEADER) {
                if (role.leaderType() == LeaderType.ORG_UNIT && sameOrg(role.orgUnit(), orgUnitId)) {
                    return true;
                }
                if (role.leaderType() == LeaderType.AREA
                        && (sameOrg(user.orgUnit(), orgUnitId)
                        || (role.area() != null && role.area().id().equals(areaId)))) {
                    return true;
                }
            }
            if (role.role() == UserRoleType.ASSIGNEE && sameOrg(role.orgUnit(), orgUnitId)) {
                if (assignedToArea || (assignedToCourse && canViewOtherAreas(user))) {
                    return true;
                }
            }
            if (role.role() == UserRoleType.VIEWER && viewerScopeMatches(role, orgUnitId, userArea)) {
                return true;
            }
        }
        return false;
    }

    // 조회 권한과 mine 범위를 DB 조건에 포함해 페이지 건수도 같은 범위로 계산
    public Specification<Task> visibleTo(AuthResponse.UserInfo user, String scope) {
        requireActive(user);
        matchesScope(scope, true);
        return (root, query, cb) -> {
            var course = root.get("course");
            var orgUnit = course.get("orgUnit");
            var orgId = orgUnit.get("id");
            var area = root.get("area");
            var areaId = area.get("id");
            Predicate ownArea = assigned(root, query, cb, user.id(), true);
            var normal = new ArrayList<Predicate>();
            var areaIds = user.areas().stream().map(value -> Long.valueOf(value.id())).toList();
            Predicate userArea = areaIds.isEmpty() ? cb.disjunction() : areaId.in(areaIds);
            for (var role : user.roles()) {
                if (role.role() == UserRoleType.LEADER) {
                    if (role.leaderType() == LeaderType.ORG_UNIT && role.orgUnit() != null) {
                        normal.add(cb.equal(orgId, Long.valueOf(role.orgUnit().id())));
                    }
                    if (role.leaderType() == LeaderType.AREA) {
                        Predicate ownOrg = user.orgUnit() == null ? cb.disjunction()
                                : cb.equal(orgId, Long.valueOf(user.orgUnit().id()));
                        Predicate leaderArea = role.area() == null ? cb.disjunction()
                                : cb.equal(areaId, Long.valueOf(role.area().id()));
                        normal.add(cb.or(ownOrg, leaderArea));
                    }
                }
                if (role.role() == UserRoleType.ASSIGNEE && role.orgUnit() != null) {
                    normal.add(cb.and(
                            cb.equal(orgId, Long.valueOf(role.orgUnit().id())),
                            cb.or(ownArea, cb.and(
                                    assigned(root, query, cb, user.id(), false),
                                    canViewOtherAreas(user) ? cb.conjunction() : cb.disjunction()
                            ))
                    ));
                }
                if (role.role() == UserRoleType.VIEWER && role.viewerTargetRole() != null) {
                    Predicate viewerOrg = role.scopeType() == RoleScopeType.ALL ? cb.conjunction()
                            : role.orgUnit() == null ? cb.disjunction()
                            : cb.equal(orgId, Long.valueOf(role.orgUnit().id()));
                    normal.add(role.viewerTargetRole() == ViewerTargetRole.ASSIGNEE
                            ? cb.and(viewerOrg, userArea) : viewerOrg);
                }
            }
            Predicate allowed = hasRole(user, UserRoleType.ADMIN) ? cb.conjunction() : cb.and(
                    cb.isNull(course.get("deletedAt")),
                    cb.or(
                            cb.and(cb.isFalse(orgUnit.get("closed")), cb.or(normal.toArray(Predicate[]::new))),
                            cb.and(cb.isTrue(orgUnit.get("closed")),
                                    hasRole(user, UserRoleType.LEADER) ? cb.conjunction() : cb.disjunction())
                    )
            );
            return "mine".equals(scope) ? cb.and(allowed, ownArea) : allowed;
        };
    }

    // 담당 소속 영역이 정확히 하나일 때만 그 영역 설정으로 추가 열람 허용
    private static boolean canViewOtherAreas(AuthResponse.UserInfo user) {
        return user.areas().size() == 1 && user.areas().getFirst().allowCrossAreaView();
    }

    // 열람 범위와 별개로 리더의 처리 범위를 판정하며 폐쇄 조직은 모든 실제 리더에게 허용
    public boolean canProcessAsLeader(AuthResponse.UserInfo user, Task task) {
        return canProcessAsLeader(user, task.getCourse(), task.getArea());
    }

    // 업무가 없는 영역의 재배정도 같은 조직·영역 리더 처리 범위로 판정
    public boolean canProcessAsLeader(AuthResponse.UserInfo user, Course course, Area area) {
        String orgId = course.getOrgUnit().getId().toString();
        String areaId = area.getId().toString();
        boolean closed = course.getOrgUnit().isClosed();
        for (var role : user.roles()) {
            if (role.role() != UserRoleType.LEADER) {
                continue;
            }
            boolean organizationLeader = role.leaderType() == LeaderType.ORG_UNIT
                    && sameOrg(role.orgUnit(), orgId);
            boolean areaLeader = role.leaderType() == LeaderType.AREA
                    && role.area() != null && role.area().id().equals(areaId);
            if (closed || organizationLeader || areaLeader) {
                return true;
            }
        }
        return false;
    }

    // 홈 확인 대기 목록·전체 건수에 실제 리더 처리 범위를 같은 DB 조건으로 적용한다.
    public Specification<Task> processableByLeader(AuthResponse.UserInfo user) {
        requireActive(user);
        return (root, query, cb) -> {
            if (hasRole(user, UserRoleType.ADMIN)) {
                return cb.conjunction();
            }
            var allowed = new ArrayList<Predicate>();
            for (var role : user.roles()) {
                if (role.role() != UserRoleType.LEADER) {
                    continue;
                }
                allowed.add(cb.isTrue(root.get("course").get("orgUnit").get("closed")));
                if (role.leaderType() == LeaderType.ORG_UNIT && role.orgUnit() != null) {
                    allowed.add(cb.equal(root.get("course").get("orgUnit").get("id"),
                            Long.valueOf(role.orgUnit().id())));
                }
                if (role.leaderType() == LeaderType.AREA && role.area() != null) {
                    allowed.add(cb.equal(root.get("area").get("id"), Long.valueOf(role.area().id())));
                }
            }
            return cb.or(allowed.toArray(Predicate[]::new));
        };
    }

    // 업무 상태와 별개로 현재 사용자의 관리자·리더 확인 범위를 반환한다.
    public boolean canReviewInArea(AuthResponse.UserInfo user, Course course, Area area) {
        requireActive(user);
        return hasRole(user, UserRoleType.ADMIN) || canProcessAsLeader(user, course, area);
    }

    // 응답 표시용 확인 가능 여부를 실제 확인의 범위·상태·스냅샷 조건으로 계산한다.
    public boolean canReview(AuthResponse.UserInfo user, Task task) {
        boolean inScope = canReviewInArea(user, task.getCourse(), task.getArea());
        return inScope && task.getCourse().getDeletedAt() == null && !task.isSuperseded()
                && task.getReferenceTypeSnapshot() != ReferenceType.ALWAYS
                && task.isRequiresReviewSnapshot() && "DONE".equals(task.getStatus());
    }

    // 현재 과정 배정을 EXISTS로 검사해 복수 담당자 조인의 중복 행 방지
    private static Predicate assigned(
            Root<Task> root, // 조회 대상 할 일
            CriteriaQuery<?> query, // 목록 또는 count 쿼리
            CriteriaBuilder cb, // 조건 생성기
            String userId, // 현재 사용자
            boolean sameArea // true이면 현재 할 일 영역까지 일치
    ) {
        var subquery = query.subquery(Long.class);
        var assignment = subquery.from(CourseAssignee.class);
        var filters = new ArrayList<Predicate>();
        filters.add(cb.equal(assignment.get("course").get("id"), root.get("course").get("id")));
        filters.add(cb.equal(assignment.get("user").get("id"), Long.valueOf(userId)));
        if (sameArea) {
            filters.add(cb.equal(assignment.get("area").get("id"), root.get("area").get("id")));
        }
        subquery.select(assignment.get("id")).where(filters.toArray(Predicate[]::new));
        return cb.exists(subquery);
    }

    // mine은 별도 권한이 아니라 현재 배정 영역과 조회 가능 범위의 교집합
    public boolean matchesScope(String scope, boolean assignedToArea) {
        return switch (scope) {
            case "mine" -> assignedToArea;
            case "all" -> true;
            default -> throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        };
    }

    // 열람 전용의 실제 범위·영역을 검사하며 화면 종류만으로 전체 접근을 부여하지 않음
    private static boolean viewerScopeMatches(
            AuthResponse.RoleInfo role, // 열람 전용 역할과 지정 범위
            String orgUnitId, // 대상 과정 조직
            boolean userArea // 대상 영역이 사용자의 지정 영역인지
    ) {
        boolean allowedOrg = role.scopeType() == RoleScopeType.ALL || sameOrg(role.orgUnit(), orgUnitId);
        if (!allowedOrg || role.viewerTargetRole() == null) {
            return false;
        }
        return role.viewerTargetRole() != ViewerTargetRole.ASSIGNEE || userArea;
    }

    // 조직 미지정을 허용하되 대상 조직과 일치하는 경우만 참
    private static boolean sameOrg(AuthResponse.OrgUnitInfo orgUnit, String targetId) {
        return orgUnit != null && orgUnit.id().equals(targetId);
    }

    // 복수 역할 중 조회에 필요한 역할이 있는지 확인
    private static boolean hasRole(AuthResponse.UserInfo user, UserRoleType role) {
        return user.roles().stream().anyMatch(value -> value.role() == role);
    }

    // 비로그인·승인 대기·비활성 계정은 조회 판정 전에 공통 오류로 거부
    public void requireActive(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
    }
}
