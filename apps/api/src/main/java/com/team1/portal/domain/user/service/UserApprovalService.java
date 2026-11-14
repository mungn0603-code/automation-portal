package com.team1.portal.domain.user.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.dto.UserManagementResponse.ApprovalContext;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserApprovalService {
    private final UserRepository users;
    private final UserAreaRepository userAreas;
    private final UserRoleRepository userRoles;
    private final OrgUnitRepository organizations;
    private final AreaRepository areas;
    private final UserManagementService management;
    private final TaskReadPolicy policy;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 승인할 조직 범위를 검사한 뒤 승인 대기 사용자의 최소 정보와 현재 버전을 제공한다.
    @Transactional(readOnly = true)
    public ApprovalContext context(AuthResponse.UserInfo actor, String userId, String orgUnitId) {
        boolean admin = requireManager(actor);
        long id = UserManagementQuery.parseId(userId, "userId");
        if (orgUnitId != null) {
            UserManagementQuery.parseId(orgUnitId, "orgUnitId");
        }
        var target = users.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        requireOrganizationScope(actor, admin, target, orgUnitId);
        if (orgUnitId != null) {
            organization(orgUnitId);
        }
        if (target.getStatus() != UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return new ApprovalContext(target.getId().toString(), target.getEmail(), target.getName(),
                target.getVersion(), orgUnitId);
    }

    // 승인 대기 계정의 상태·버전을 잠금 안에서 검사하고 설정·승인·감사를 함께 저장한다.
    @Transactional
    public UserManagementResponse approve(
            AuthResponse.UserInfo actor, // 세션에서 확인한 현재 승인자
            String userId, // 승인할 사용자 ID
            ApproveUserRequest request // 승인 후 소속·영역·전체 역할과 조회 버전
    ) {
        boolean admin = requireManager(actor);
        long id = UserManagementQuery.parseId(userId, "userId");
        if (request.orgUnitId() != null) {
            UserManagementQuery.parseId(request.orgUnitId(), "orgUnitId");
        }
        if (actor.id().equals(userId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        var target = users.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        requireScope(actor, admin, target, request);
        if (target.getStatus() != UserStatus.PENDING || target.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        OrgUnit organization = organization(request.orgUnitId());
        var areaIds = request.areaIds().stream().map(value -> UserManagementQuery.parseId(value, "areaIds")).toList();
        if (new HashSet<>(areaIds).size() != areaIds.size()) {
            throw invalid("areaIds", "영역을 중복 지정할 수 없습니다.");
        }
        if (new HashSet<>(request.roles()).size() != request.roles().size()) {
            throw invalid("roles", "같은 역할 범위를 중복 지정할 수 없습니다.");
        }
        Set<Long> allAreaIds = new HashSet<>(areaIds);
        request.roles().stream().filter(role -> role.areaId() != null)
                .forEach(role -> allAreaIds.add(UserManagementQuery.parseId(role.areaId(), "roles.areaId")));
        Map<Long, Area> availableAreas = areas.findAllById(allAreaIds).stream()
                .filter(Area::isActive).collect(Collectors.toMap(Area::getId, area -> area));
        if (availableAreas.size() != allAreaIds.size()) {
            throw invalid("areaIds", "활성 영역을 선택해 주세요.");
        }
        boolean needsAreas = request.roles().stream().anyMatch(role -> role.role() == UserRoleType.ASSIGNEE
                || (role.role() == UserRoleType.VIEWER && role.viewerTargetRole() == ViewerTargetRole.ASSIGNEE));
        if (needsAreas && areaIds.isEmpty()) {
            throw invalid("areaIds", "담당자·담당자 열람 역할에는 영역이 필요합니다.");
        }
        var newRoles = request.roles().stream()
                .map(role -> role(target, organization, availableAreas, role)).toList();
        var before = snapshot(management.describe(target));
        var existingAreas = userAreas.findAllByUser_Id(id);
        Set<Long> retainedAreaIds = existingAreas.stream().map(link -> link.getArea().getId())
                .filter(areaIds::contains).collect(Collectors.toSet());
        userAreas.deleteAll(existingAreas.stream().filter(link -> !areaIds.contains(link.getArea().getId())).toList());
        userRoles.deleteAll(userRoles.findAllByUser_Id(id));
        userRoles.flush();
        userAreas.saveAll(areaIds.stream().filter(areaId -> !retainedAreaIds.contains(areaId))
                .map(areaId -> new UserArea(target, availableAreas.get(areaId))).toList());
        userRoles.saveAll(newRoles);
        target.approve(organization);
        users.flush();
        var after = management.describe(target);
        var actorReference = users.getReferenceById(Long.valueOf(actor.id()));
        audits.saveAndFlush(new AuditLog(actorReference, "USER_APPROVE", "USER", id,
                mapper.writeValueAsString(before), mapper.writeValueAsString(Map.of(
                        "user", snapshot(after), "actorRole", admin ? UserRoleType.ADMIN : UserRoleType.LEADER
                )), clock.instant()));
        return new UserManagementResponse(after);
    }

    // 리더의 업무 확인 범위와 별개로 승인 전후 소속·부여 역할을 자기 조직 안으로 제한한다.
    private static void requireScope(
            AuthResponse.UserInfo actor, // 승인자의 실제 소속 조직 기준
            boolean admin, // 관리자는 전체 조직·역할 승인 가능
            User target, // 기존 소속이 있으면 타 조직 이동을 통한 우회 금지
            ApproveUserRequest request // 승인할 소속·역할
    ) {
        if (admin) {
            return;
        }
        requireOrganizationScope(actor, false, target, request.orgUnitId());
        boolean rolesInScope = request.roles().stream().allMatch(role -> role.role() != UserRoleType.ADMIN
                && role.scopeType() == RoleScopeType.ORG_UNIT);
        if (!rolesInScope) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 영역 리더의 타 조직 업무 권한을 사용자 승인 범위로 확대하지 않는다.
    private static void requireOrganizationScope(
            AuthResponse.UserInfo actor, // 실제 소속 조직 기준
            boolean admin, // 관리자는 모든 승인 조직 허용
            User target, // 기존 소속을 가진 대상
            String orgUnitId // 승인하려는 조직, 관리자만 미지정 가능
    ) {
        if (admin) {
            return;
        }
        String ownOrg = actor.orgUnit() == null ? null : actor.orgUnit().id();
        boolean existingScope = target.getOrgUnit() == null
                || target.getOrgUnit().getId().toString().equals(ownOrg);
        if (ownOrg == null || !ownOrg.equals(orgUnitId) || !existingScope) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 현재 활성 관리자·리더인지 검사하고 관리자 전체 범위 여부를 반환한다.
    private boolean requireManager(AuthResponse.UserInfo actor) {
        policy.requireActive(actor);
        boolean admin = actor.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN);
        boolean leader = actor.roles().stream().anyMatch(role -> role.role() == UserRoleType.LEADER);
        if (!admin && !leader) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return admin;
    }

    // 승인에 새로 지정하는 조직은 활성·미폐쇄 상태인지 검사한다.
    private OrgUnit organization(String id) {
        if (id == null) {
            return null;
        }
        return organizations.findById(UserManagementQuery.parseId(id, "orgUnitId"))
                .filter(value -> value.isActive() && !value.isClosed())
                .orElseThrow(() -> invalid("orgUnitId", "활성·미폐쇄 조직을 선택해 주세요."));
    }

    // 기존 역할 엔티티의 조합 검증을 재사용하고 입력 오류를400으로 변환한다.
    private static UserRole role(
            User user, // 승인 대상
            OrgUnit organization, // 승인 후 사용자 소속, 조직 범위 역할에도 동일 적용
            Map<Long, Area> areas, // 이미 활성 여부를 검사한 영역
            ApproveUserRequest.Role input // 저장할 역할 조합
    ) {
        try {
            var area = input.areaId() == null ? null
                    : areas.get(UserManagementQuery.parseId(input.areaId(), "roles.areaId"));
            return new UserRole(user, input.role(), input.scopeType(),
                    input.scopeType() == RoleScopeType.ORG_UNIT ? organization : null,
                    input.leaderType(), input.viewerTargetRole(), area);
        } catch (IllegalArgumentException exception) {
            throw invalid("roles", "역할·범위·리더 유형·열람 대상·지정 영역의 조합을 확인해 주세요.");
        }
    }

    // 이름·이메일을 중복 보관하지 않고 승인 전후 권한 설정만 감사에 남긴다.
    private static ApprovalState snapshot(UserManagementResponse.Item user) {
        return new ApprovalState(user.status(), user.version(), user.orgUnit() == null ? null : user.orgUnit().id(),
                user.areas().stream().map(AuthResponse.AreaInfo::id).toList(), user.roles());
    }

    // 잘못된 승인 설정의 필드를 명시한 입력 오류를 생성한다.
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record ApprovalState(
            UserStatus status, // 승인 전후 상태

            long version, // 승인 전후 사용자 버전

            String orgUnitId, // 소속 조직, 미지정이면 null

            List<String> areaIds, // 지정 영역

            List<AuthResponse.RoleInfo> roles // 부여 역할·범위
    ) {
    }
}
