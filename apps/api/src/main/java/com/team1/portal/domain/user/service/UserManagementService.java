package com.team1.portal.domain.user.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserManagementService {
    private final UserRepository users;
    private final UserAreaRepository areas;
    private final UserRoleRepository roles;
    private final TaskReadPolicy policy;

    // 관리자 권한·입력을 검사하고 현재 페이지 사용자들의 영역·역할을 일괄 연결한다.
    public UserManagementResponse.UserPage list(AuthResponse.UserInfo current, UserManagementQuery input) {
        requireAdmin(current);
        input.validateFilters();
        return page(filters(input), input);
    }

    // 승인 대기·비활성 계정도 관리자는 현재 조직·영역·역할 전체를 조회한다.
    public UserManagementResponse detail(AuthResponse.UserInfo current, String userId) {
        requireAdmin(current);
        long id = UserManagementQuery.parseId(userId, "userId");
        var user = users.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return new UserManagementResponse(items(List.of(user)).getFirst());
    }

    // 승인 대기 목록은 전체에서 검색하고 일반 목록은 리더 실제 소속 조직으로 제한한다.
    public UserManagementResponse.UserPage managedList(AuthResponse.UserInfo current, UserManagementQuery input) {
        String organization = managedOrganization(current);
        input.validateFilters();
        if (organization != null && input.orgUnitId() != null && !organization.equals(input.orgUnitId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        Specification<User> filter = filters(input);
        if (organization != null && input.status() != UserStatus.PENDING) {
            filter = filter.and((root, query, cb) ->
                    cb.equal(root.get("orgUnit").get("id"), Long.valueOf(organization)));
        }
        return page(filter, input);
    }

    // 승인 대기 상세는 조직과 무관하게 제공하고 기존 사용자는 관리 조직을 검사한다.
    public UserManagementResponse managedDetail(AuthResponse.UserInfo current, String userId) {
        String organization = managedOrganization(current);
        long id = UserManagementQuery.parseId(userId, "userId");
        var target = users.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (target.getStatus() != UserStatus.PENDING) {
            requireManagedTarget(organization, target);
        }
        return new UserManagementResponse(describe(target));
    }

    // 관리자는 전체, 리더는 실제 소속 조직만 사용자 관리 범위로 반환한다.
    String managedOrganization(AuthResponse.UserInfo current) {
        policy.requireActive(current);
        if (current.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return null;
        }
        boolean leader = current.roles().stream().anyMatch(role ->
                role.role() == UserRoleType.LEADER && role.leaderType() == LeaderType.ORG_UNIT);
        if (!leader || current.orgUnit() == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return current.orgUnit().id();
    }

    // 영역 리더의 조직 간 업무 권한과 폐쇄 조직 예외를 사용자 관리에 확대하지 않는다.
    void requireManagedTarget(String organization, User target) {
        if (organization != null && (target.getOrgUnit() == null
                || !organization.equals(target.getOrgUnit().getId().toString()))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 조회 범위·검색 조건을 적용한 뒤 현재 페이지의 관계를 일괄 연결한다.
    private UserManagementResponse.UserPage page(Specification<User> filter, UserManagementQuery input) {
        var page = users.findAll(filter, PageRequest.of(input.page(), input.size(),
                Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        return new UserManagementResponse.UserPage(items(page.getContent()), input.page(), input.size(),
                page.getTotalElements(), page.getTotalPages());
    }

    // 승인 트랜잭션에서 권한 검사를 마친 사용자의 전후 설정과 응답을 생성한다.
    UserManagementResponse.Item describe(User user) {
        return items(List.of(user)).getFirst();
    }

    // 복수 역할은 EXISTS로 검색하고 이름·이메일 검색어는 와일드카드가 아닌 문자 그대로 적용한다.
    private static Specification<User> filters(UserManagementQuery input) {
        return (root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            if (input.status() != null) {
                predicates.add(cb.equal(root.get("status"), input.status()));
            }
            if (input.orgUnitId() != null) {
                predicates.add(cb.equal(root.get("orgUnit").get("id"), Long.valueOf(input.orgUnitId())));
            }
            if (input.role() != null) {
                var roleQuery = query.subquery(Long.class);
                var role = roleQuery.from(UserRole.class);
                roleQuery.select(role.get("id")).where(
                        cb.equal(role.get("user").get("id"), root.get("id")),
                        cb.equal(role.get("role"), input.role())
                );
                predicates.add(cb.exists(roleQuery));
            }
            if (!input.q().isEmpty()) {
                predicates.add(cb.or(cb.gt(cb.locate(cb.lower(root.get("name")), input.q()), 0),
                        cb.gt(cb.locate(cb.lower(root.get("email")), input.q()), 0)));
            }
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
    }

    // 빈 페이지는 추가 조회하지 않고 소속·영역·역할을 사용자별로 묶어 응답을 만든다.
    private List<UserManagementResponse.Item> items(List<User> selected) {
        if (selected.isEmpty()) {
            return List.of();
        }
        var ids = selected.stream().map(User::getId).toList();
        Map<Long, List<UserArea>> areaLinks = areas.findAllByUser_IdIn(ids).stream()
                .collect(Collectors.groupingBy(link -> link.getUser().getId()));
        Map<Long, List<UserRole>> roleLinks = roles.findAllByUser_IdIn(ids).stream()
                .collect(Collectors.groupingBy(role -> role.getUser().getId()));
        return selected.stream().map(user -> new UserManagementResponse.Item(
                user.getId().toString(), user.getEmail(), user.getName(),
                user.getStatus(), user.getVersion(), orgInfo(user.getOrgUnit()),
                areaLinks.getOrDefault(user.getId(), List.of()).stream()
                        .sorted(Comparator.comparing(link -> link.getArea().getId()))
                        .map(link -> new AuthResponse.AreaInfo(link.getArea().getId().toString(),
                                link.getArea().getName(), link.getArea().isAllowCrossAreaView())).toList(),
                roleLinks.getOrDefault(user.getId(), List.of()).stream().sorted(Comparator.comparing(UserRole::getId))
                        .map(role -> new AuthResponse.RoleInfo(role.getRole(), role.getScopeType(),
                                role.getLeaderType(), role.getViewerTargetRole(), orgInfo(role.getOrgUnit()),
                                role.getArea() == null ? null : new AuthResponse.AreaInfo(
                                        role.getArea().getId().toString(), role.getArea().getName(),
                                        role.getArea().isAllowCrossAreaView()))).toList(),
                user.getCreatedAt(), user.getUpdatedAt()
        )).toList();
    }

    // 미지정 조직은 null로 유지한다.
    private static AuthResponse.OrgUnitInfo orgInfo(OrgUnit org) {
        return org == null ? null : new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
    }

    // 사용자 개인정보의 전체 관리 조회는 승인된 활성 관리자에게만 허용한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }
}
