package com.team1.portal.domain.audit.service;

import com.team1.portal.domain.audit.dto.AuditLogQuery;
import com.team1.portal.domain.audit.dto.AuditLogResponse;
import com.team1.portal.domain.audit.repository.AuditLogReadRepository;
import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuditLogReadService {
    private final TaskReadPolicy policy;
    private final AuditLogReadRepository repository;

    // 실제 관리자의 조회만 허용하고 전체 건수와 목록을 같은 스냅샷에서 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuditLogResponse list(UserInfo user, AuditLogQuery query) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        query.validateFilters();
        return repository.findPage(query);
    }
}
