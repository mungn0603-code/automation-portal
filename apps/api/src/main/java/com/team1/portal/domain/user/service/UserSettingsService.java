package com.team1.portal.domain.user.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.dto.UpdateUserSettingsRequest;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserManagementLock;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class UserSettingsService {
    private final UserRepository users;
    private final UserSettingsSupport settings;
    private final UserManagementService management;
    private final UserManagementLock lock;
    private final AuthUserService currentUsers;
    private final TaskReadPolicy policy;
    private final EntityManager em;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 관리자 권한·버전·마지막 관리자 조건을 재검사한 뒤 전체 설정과 감사를 함께 저장한다.
    @Transactional
    public UserManagementResponse update(
            AuthResponse.UserInfo actor, // 세션의 현재 사용자, 잠금 뒤 다시 확인
            String userId, // 변경할 기존 사용자
            UpdateUserSettingsRequest request // 변경 후 전체 상태·조직·영역·역할
    ) {
        requireAdmin(actor);
        long id = UserManagementQuery.parseId(userId, "userId");
        if (request.status() == UserStatus.PENDING) {
            throw UserSettingsSupport.invalid("status", "ACTIVE 또는 INACTIVE를 지정해 주세요.");
        }
        lock.acquire(Long.parseLong(actor.id()));
        actor = currentUsers.currentUser(Long.valueOf(actor.id())).user();
        requireAdmin(actor);
        var target = users.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (target.getStatus() == UserStatus.PENDING || target.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var prepared = settings.prepare(target, request.orgUnitId(), request.areaIds(), request.roles(), true);
        if (target.getStatus() == request.status() && settings.matches(target, prepared)) {
            return new UserManagementResponse(management.describe(target));
        }
        boolean wasAdministrator = target.getStatus() == UserStatus.ACTIVE
                && prepared.existingRoles().stream().anyMatch(role -> role.getRole() == UserRoleType.ADMIN);
        boolean remainsAdministrator = request.status() == UserStatus.ACTIVE
                && prepared.roles().stream().anyMatch(role -> role.getRole() == UserRoleType.ADMIN);
        if (wasAdministrator && !remainsAdministrator && users.countActiveAdministrators() <= 1) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = UserSettingsSupport.snapshot(management.describe(target));
        boolean baseChanged = target.getStatus() != request.status()
                || !Objects.equals(target.getOrgUnit() == null ? null : target.getOrgUnit().getId(),
                        prepared.organization() == null ? null : prepared.organization().getId());
        settings.replace(target, prepared);
        target.changeSettings(prepared.organization(), request.status());
        users.flush();
        if (!baseChanged) {
            if (users.incrementSettingsVersion(id, target.getVersion()) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            em.refresh(target);
        }
        var after = management.describe(target);
        audits.saveAndFlush(new AuditLog(users.getReferenceById(Long.valueOf(actor.id())),
                "USER_SETTINGS_UPDATE", "USER", id, mapper.writeValueAsString(before),
                mapper.writeValueAsString(Map.of("user", UserSettingsSupport.snapshot(after),
                        "actorRole", UserRoleType.ADMIN)), clock.instant()));
        return new UserManagementResponse(after);
    }

    // 역할 회수·소속 변경·비활성화는 현재 활성 관리자에게만 허용한다.
    private void requireAdmin(AuthResponse.UserInfo actor) {
        policy.requireActive(actor);
        if (actor.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }
}
