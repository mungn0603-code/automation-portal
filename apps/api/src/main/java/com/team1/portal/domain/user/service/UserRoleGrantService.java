package com.team1.portal.domain.user.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.user.dto.GrantUserRolesRequest;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.global.exception.*;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class UserRoleGrantService {
    private final UserRepository users;
    private final UserRoleRepository roles;
    private final UserSettingsSupport settings;
    private final UserManagementService management;
    private final UserManagementLock lock;
    private final AuthUserService currentUsers;
    private final EntityManager em;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 현재 관리 범위·버전을 검사하고 기존 역할·배정을 보존한 채 새 역할만 추가한다.
    @Transactional
    public UserManagementResponse grant(
            AuthResponse.UserInfo actor, // 잠금 뒤 실제 상태·역할을 재확인할 요청 사용자
            String userId, // 역할을 추가할 기존 사용자
            GrantUserRolesRequest request // 현재 버전과 추가할 역할
    ) {
        management.managedOrganization(actor);
        long id = UserManagementQuery.parseId(userId, "userId");
        lock.acquire(Long.parseLong(actor.id()));
        actor = currentUsers.currentUser(Long.valueOf(actor.id())).user();
        String organization = management.managedOrganization(actor);
        var target = users.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        management.requireManagedTarget(organization, target);
        if (organization != null && request.roles().stream().anyMatch(role ->
                (role.role() != UserRoleType.ASSIGNEE && role.role() != UserRoleType.LEADER)
                        || role.scopeType() != RoleScopeType.ORG_UNIT)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (target.getStatus() == UserStatus.PENDING || target.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var existing = roles.findAllByUser_Id(id);
        var additions = settings.additions(target, request.roles(), existing);
        if (additions.isEmpty()) {
            return new UserManagementResponse(management.describe(target));
        }
        var before = UserSettingsSupport.snapshot(management.describe(target));
        roles.saveAll(additions);
        users.flush();
        if (users.incrementSettingsVersion(id, target.getVersion()) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        em.refresh(target);
        var after = management.describe(target);
        audits.saveAndFlush(new AuditLog(users.getReferenceById(Long.valueOf(actor.id())),
                "USER_ROLES_GRANT", "USER", id, mapper.writeValueAsString(before),
                mapper.writeValueAsString(Map.of("user", UserSettingsSupport.snapshot(after),
                        "actorRole", organization == null ? UserRoleType.ADMIN : UserRoleType.LEADER)), clock.instant()));
        return new UserManagementResponse(after);
    }
}
