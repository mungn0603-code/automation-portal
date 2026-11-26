package com.team1.portal.acceptance.custom.nlp;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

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

    // 선택 알림은 일반 질문과 구분하고 빈 답변을 임의로 만들어 저장하지 않는다.
    // 되묻기 후보 선택 알림 기록 - 후보 선택을 CANDIDATE_SELECTED로 기록, 의도 키·답변 근거는 빈 값 유지
    @Test
    void T055_recordsCandidateNotificationWithoutInventingSelectedEvidence() {
        var repository = mock(QuestionLogRepository.class);
        var mapper = JsonMapper.builder().build();
        var service = new QuestionLogService(
                repository, mapper, Clock.systemUTC(), mock(AuditLogRepository.class), mock(UserRepository.class)
        );
        var conversationId = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");
        var result = new NlpAskResponse("answered", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("more", "더 물어보세요"), "가린 질문", false);
        var response = new QuestionResponse(conversationId, "answered", null, List.of(),
                new QuestionResponse.Guide("more", "더 물어보세요"), false);

        service.record(1L, 2L, conversationId, QuestionLogRepository.RequestType.CANDIDATE_SELECTED, result, response);
        var entry = ArgumentCaptor.forClass(QuestionLogRepository.Entry.class);
        verify(repository).save(entry.capture());

        assertEquals(QuestionLogRepository.RequestType.CANDIDATE_SELECTED, entry.getValue().requestType());
        assertNull(entry.getValue().confidence());
        assertNull(entry.getValue().intentKey());
        assertTrue(mapper.readTree(entry.getValue().responseSnapshot()).get("answer").isNull());
    }
}
