package com.team1.portal.domain.user.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.dto.UserManagementResponse.ApprovalContext;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.*;

@Service
@RequiredArgsConstructor
public class UserApprovalService {
    private final UserRepository users;
    private final UserSettingsSupport settings;
    private final UserManagementLock lock;
    private final AuthUserService currentUsers;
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
            settings.organization(orgUnitId, target, false);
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
        lock.acquire(Long.parseLong(actor.id()));
        actor = currentUsers.currentUser(Long.valueOf(actor.id())).user();
        admin = requireManager(actor);
        var target = users.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        requireScope(actor, admin, target, request);
        if (target.getStatus() != UserStatus.PENDING || target.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var prepared = settings.prepare(target, request.orgUnitId(), request.areaIds(), request.roles(), false);
        var before = UserSettingsSupport.snapshot(management.describe(target));
        settings.replace(target, prepared);
        target.approve(prepared.organization());
        users.flush();
        var after = management.describe(target);
        var actorReference = users.getReferenceById(Long.valueOf(actor.id()));
        audits.saveAndFlush(new AuditLog(actorReference, "USER_APPROVE", "USER", id,
                mapper.writeValueAsString(before), mapper.writeValueAsString(Map.of(
                        "user", UserSettingsSupport.snapshot(after), "actorRole", admin ? UserRoleType.ADMIN : UserRoleType.LEADER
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
        boolean rolesInScope = request.roles().stream().allMatch(role -> (role.role() == UserRoleType.ASSIGNEE || role.role() == UserRoleType.LEADER)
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

}
