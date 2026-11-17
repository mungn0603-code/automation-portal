package com.team1.portal.domain.user.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import com.team1.portal.global.exception.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class UserSettingsSupport {
    private final UserAreaRepository userAreas;
    private final UserRoleRepository userRoles;
    private final OrgUnitRepository organizations;
    private final AreaRepository areas;

    // 승인·기존 계정 변경의 공통 입력을 검사하고 교체 전후의 영역·역할을 준비한다.
    Settings prepare(
            User target, // 변경할 사용자, 서비스에서 이미 잠금
            String orgUnitId, // 변경 후 소속 조직
            List<String> requestedAreas, // 변경 후 전체 담당·열람 영역
            List<ApproveUserRequest.Role> requestedRoles, // 변경 후 전체 역할
            boolean retainInactive // 기존 설정 변경은 사용 중인 비활성 참조의 유지 허용
    ) {
        if (requestedAreas.size() > 1) {
            throw invalid("areaIds", "담당·열람 영역은 최대 한 개만 지정할 수 있습니다.");
        }
        var existingAreas = userAreas.findAllByUser_Id(target.getId());
        var existingRoles = userRoles.findAllByUser_Id(target.getId());
        var oldAreaIds = existingAreas.stream().map(link -> link.getArea().getId()).collect(Collectors.toSet());
        var oldRoleKeys = existingRoles.stream().map(UserSettingsSupport::roleKey).collect(Collectors.toSet());
        var org = organization(orgUnitId, target, retainInactive);
        var areaIds = requestedAreas.stream().map(value -> UserManagementQuery.parseId(value, "areaIds")).toList();
        if (new HashSet<>(areaIds).size() != areaIds.size()) {
            throw invalid("areaIds", "영역을 중복 지정할 수 없습니다.");
        }
        requireUniqueRoles(requestedRoles);
        Set<Long> allAreaIds = new HashSet<>(areaIds);
        requestedRoles.stream().filter(role -> role.areaId() != null)
                .forEach(role -> allAreaIds.add(UserManagementQuery.parseId(role.areaId(), "roles.areaId")));
        var available = areas.findAllById(allAreaIds).stream().collect(Collectors.toMap(Area::getId, area -> area));
        if (available.size() != allAreaIds.size()) {
            throw invalid("areaIds", "존재하는 영역을 선택해 주세요.");
        }
        for (long areaId : areaIds) {
            if (!available.get(areaId).isActive() && !(retainInactive && oldAreaIds.contains(areaId))) {
                throw invalid("areaIds", "새로 지정하는 영역은 활성 상태여야 합니다.");
            }
        }
        boolean needsAreas = requestedRoles.stream().anyMatch(role -> role.role() == UserRoleType.ASSIGNEE
                || (role.role() == UserRoleType.VIEWER && role.viewerTargetRole() == ViewerTargetRole.ASSIGNEE));
        if (needsAreas && areaIds.isEmpty()) {
            throw invalid("areaIds", "담당자·담당자 열람 역할에는 영역이 필요합니다.");
        }
        var roles = requestedRoles.stream().map(input -> role(target, org, available, input)).toList();
        for (var role : roles) {
            boolean inactiveArea = role.getArea() != null && !role.getArea().isActive();
            boolean inactiveOrg = role.getOrgUnit() != null
                    && (!role.getOrgUnit().isActive() || role.getOrgUnit().isClosed());
            if ((inactiveArea || inactiveOrg) && !(retainInactive && oldRoleKeys.contains(roleKey(role)))) {
                throw invalid("roles", "비활성 영역·비활성 또는 폐쇄 조직에 새 역할을 부여할 수 없습니다.");
            }
        }
        return new Settings(org, areaIds, roles, existingAreas, existingRoles,
                areaIds.stream().map(available::get).toList());
    }

    // 현재 역할을 보존하며 새로 추가할 유효한 역할만 반환한다.
    List<UserRole> additions(User target, List<ApproveUserRequest.Role> inputs, List<UserRole> existing) {
        requireUniqueRoles(inputs);
        var ids = inputs.stream().filter(role -> role.areaId() != null)
                .map(role -> UserManagementQuery.parseId(role.areaId(), "roles.areaId"))
                .collect(Collectors.toSet());
        var available = areas.findAllById(ids).stream().collect(Collectors.toMap(Area::getId, area -> area));
        if (available.size() != ids.size()) {
            throw invalid("roles", "존재하는 리더 지정 영역을 선택해 주세요.");
        }
        var currentKeys = roleKeys(existing);
        var added = inputs.stream().map(input -> role(target, target.getOrgUnit(), available, input))
                .filter(role -> !currentKeys.contains(roleKey(role))).toList();
        if (!added.isEmpty() && existing.size() + added.size() > 20) {
            throw invalid("roles", "사용자 역할은 최대 20개까지 지정할 수 있습니다.");
        }
        for (var role : added) {
            if (role.getOrgUnit() != null && (!role.getOrgUnit().isActive() || role.getOrgUnit().isClosed())) {
                throw invalid("roles", "활성·미폐쇄 조직에만 새 역할을 부여할 수 있습니다.");
            }
            if (role.getArea() != null && !role.getArea().isActive()) {
                throw invalid("roles", "활성 영역에만 새 리더 역할을 부여할 수 있습니다.");
            }
        }
        boolean needsAreas = added.stream().anyMatch(role -> role.getRole() == UserRoleType.ASSIGNEE
                || (role.getRole() == UserRoleType.VIEWER && role.getViewerTargetRole() == ViewerTargetRole.ASSIGNEE));
        if (needsAreas) {
            var links = userAreas.findAllByUser_IdIn(List.of(target.getId()));
            if (links.size() != 1 || links.stream().anyMatch(link -> !link.getArea().isActive())) {
                throw invalid("roles", "담당자·담당자 열람 역할을 추가하려면 활성 담당 영역이 한 개 설정되어 있어야 합니다.");
            }
        }
        return added;
    }

    // 리더가 조직 밖 처리 권한을 만드는 영역 리더 역할을 위임하지 못하게 제한한다.
    static void requireLeaderGrantableRoles(List<ApproveUserRequest.Role> roles) {
        boolean allowed = roles.stream().allMatch(role ->
                (role.role() == UserRoleType.ASSIGNEE || role.role() == UserRoleType.LEADER)
                        && role.scopeType() == RoleScopeType.ORG_UNIT
                        && !(role.role() == UserRoleType.LEADER && role.leaderType() == LeaderType.AREA));
        if (!allowed) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 승인·설정 교체·역할 추가에서 같은 입력 역할 조합의 중복을 거부한다.
    private static void requireUniqueRoles(List<ApproveUserRequest.Role> roles) {
        if (new HashSet<>(roles).size() != roles.size()) {
            throw invalid("roles", "같은 역할 범위를 중복 지정할 수 없습니다.");
        }
    }

    // 소속·영역·역할의 실제 차이를 판정하며 배열 순서는 변경으로 취급하지 않는다.
    boolean matches(User target, Settings settings) {
        return Objects.equals(orgId(target.getOrgUnit()), orgId(settings.organization()))
                && areaIds(settings.existingAreas()).equals(new HashSet<>(settings.areaIds()))
                && roleKeys(settings.existingRoles()).equals(roleKeys(settings.roles()));
    }

    // 유지할 영역 연결·동일 역할은 보존하고 달라진 설정만 반영한다.
    void replace(User target, Settings settings) {
        var oldAreas = areaIds(settings.existingAreas());
        userAreas.deleteAll(settings.existingAreas().stream()
                .filter(link -> !settings.areaIds().contains(link.getArea().getId())).toList());
        userAreas.saveAll(settings.assignedAreas().stream().filter(area -> !oldAreas.contains(area.getId()))
                .map(area -> new UserArea(target, area)).toList());
        if (!roleKeys(settings.existingRoles()).equals(roleKeys(settings.roles()))) {
            userRoles.deleteAll(settings.existingRoles());
            userRoles.flush();
            userRoles.saveAll(settings.roles());
        }
    }

    // 새로 지정할 때는 활성·미폐쇄 조직만 허용하며 기존 조직의 유지 여부는 별도로 판정한다.
    OrgUnit organization(String id, User target, boolean retainInactive) {
        if (id == null) {
            return null;
        }
        long parsed = UserManagementQuery.parseId(id, "orgUnitId");
        boolean retained = retainInactive && Objects.equals(orgId(target.getOrgUnit()), parsed);
        return organizations.findById(parsed)
                .filter(org -> retained || (org.isActive() && !org.isClosed()))
                .orElseThrow(() -> invalid("orgUnitId", "활성·미폐쇄 조직을 선택해 주세요."));
    }

    // 역할 엔티티의 조합 검증을 승인·설정 변경에 동일하게 적용한다.
    private static UserRole role(
            User user, // 변경 대상 사용자
            OrgUnit org, // 조직 범위 역할에 적용할 소속
            Map<Long, Area> areas, // 존재 여부를 검사한 영역
            ApproveUserRequest.Role input // 검증할 역할 조합
    ) {
        try {
            var area = input.areaId() == null ? null
                    : areas.get(UserManagementQuery.parseId(input.areaId(), "roles.areaId"));
            return new UserRole(user, input.role(), input.scopeType(),
                    input.scopeType() == RoleScopeType.ORG_UNIT ? org : null,
                    input.leaderType(), input.viewerTargetRole(), area);
        } catch (IllegalArgumentException exception) {
            throw invalid("roles", "역할·범위·리더 유형·열람 대상·지정 영역의 조합을 확인해 주세요.");
        }
    }

    // 공통 영역의 ID 집합으로 순서와 무관하게 비교한다.
    private static Set<Long> areaIds(List<UserArea> links) {
        return links.stream().map(link -> link.getArea().getId()).collect(Collectors.toSet());
    }

    // 전체 역할의 의미를 저장 ID·배열 순서와 무관하게 비교한다.
    private static Set<RoleKey> roleKeys(List<UserRole> roles) {
        return roles.stream().map(UserSettingsSupport::roleKey).collect(Collectors.toSet());
    }

    // 조직·영역을 포함한 역할의 고유 조합을 반환한다.
    private static RoleKey roleKey(UserRole role) {
        return new RoleKey(role.getRole(), role.getScopeType(), orgId(role.getOrgUnit()), role.getLeaderType(),
                role.getViewerTargetRole(), role.getArea() == null ? null : role.getArea().getId());
    }

    // 소속 미지정은 null로 유지한다.
    private static Long orgId(OrgUnit org) {
        return org == null ? null : org.getId();
    }

    // 이름·이메일 중복 없이 전후 권한 설정을 감사 데이터로 만든다.
    static State snapshot(UserManagementResponse.Item user) {
        return new State(user.status(), user.version(), user.orgUnit() == null ? null : user.orgUnit().id(),
                user.areas().stream().map(AuthResponse.AreaInfo::id).toList(), user.roles());
    }

    // 입력 필드가 명시된 오류를 생성한다.
    static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }

    record Settings(
            OrgUnit organization, // 변경 후 소속 조직

            List<Long> areaIds, // 변경 후 전체 영역

            List<UserRole> roles, // 검증된 변경 후 역할

            List<UserArea> existingAreas, // 기존 연결, 동일 복합키 보존용

            List<UserRole> existingRoles, // 기존 역할, 무변경 판정용

            List<Area> assignedAreas // 활성 또는 기존 유지 조건을 검사한 공통 영역
    ) {
    }

    record State(
            UserStatus status, // 변경 전후 계정 상태

            long version, // 변경 전후 사용자 버전

            String orgUnitId, // 소속 조직, 없으면 null

            List<String> areaIds, // 지정 영역

            List<AuthResponse.RoleInfo> roles // 현재 역할·범위
    ) {
    }

    private record RoleKey(
            UserRoleType role, // 역할

            RoleScopeType scopeType, // 범위 종류

            Long orgUnitId, // 지정 조직

            LeaderType leaderType, // 리더 유형

            ViewerTargetRole viewerTargetRole, // 열람 대상

            Long areaId // 리더 지정 영역
    ) {
    }
}
