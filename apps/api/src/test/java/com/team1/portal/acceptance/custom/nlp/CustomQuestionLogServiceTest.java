package com.team1.portal.acceptance.custom.nlp;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomQuestionLogServiceTest {
    // T048 리더의 기록 삭제를 거부하며 담당자·열람 전용과 처리 권한 제한도 함께 보존한다.
    // 리더가 질문 기록 삭제 시도 - 거부
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void T048_rejectsNonAdminQuestionLogChanges(UserRoleType role) {
        var repository = mock(QuestionLogRepository.class);
        var audits = mock(AuditLogRepository.class);
        var users = mock(UserRepository.class);
        var service = new QuestionLogService(
                repository, JsonMapper.builder().build(), Clock.systemUTC(), audits, users
        );
        var user = new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );

        var handling = assertThrows(BusinessException.class, () -> service.handle(user, "10"));
        assertEquals(ErrorCode.ACCESS_DENIED, handling.getErrorCode());
        var deletion = assertThrows(BusinessException.class, () -> service.delete(user, "10"));
        assertEquals(ErrorCode.ACCESS_DENIED, deletion.getErrorCode());
        verifyNoInteractions(repository, audits, users);
    }
}
