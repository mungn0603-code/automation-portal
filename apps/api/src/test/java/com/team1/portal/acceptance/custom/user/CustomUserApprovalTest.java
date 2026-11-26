package com.team1.portal.acceptance.custom.user;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.controller.UserApprovalController;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserManagementLock;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.service.UserApprovalService;
import com.team1.portal.domain.user.service.UserManagementService;
import com.team1.portal.domain.user.service.UserSettingsSupport;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomUserApprovalTest {
    // 영역 리더 단독 계정의 승인 정보 조회·승인 요청을 거부하고 사용자 상태를 유지한다.
    // 영역 리더 단독 계정으로 지정 영역 밖 신규 가입자 승인 요청 - 거부
    @Test
    void T025_rejectsAreaLeaderApprovalOutsideAssignedArea() throws Exception {
        var users = mock(UserRepository.class);
        var audits = mock(AuditLogRepository.class);
        var session = mock(AuthSession.class);
        var target = new User("pending@example.com", "가입자", UserStatus.PENDING, null);
        when(users.findLockedById(7L)).thenReturn(Optional.of(target));

        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        var assignedArea = new AuthResponse.AreaInfo("4", "지정 영역");
        var leader = new AuthResponse.UserInfo(
                "1", "leader@example.com", "리더", UserStatus.ACTIVE, org, List.of(),
                List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, org, assignedArea
                ))
        );
        when(session.currentUser(any())).thenReturn(new AuthResponse(leader));
        var approval = new UserApprovalService(
                users, mock(UserSettingsSupport.class), mock(UserManagementLock.class),
                mock(AuthUserService.class), mock(UserManagementService.class), new TaskReadPolicy(),
                audits, JsonMapper.builder().build(), Clock.systemUTC()
        );
        var mvc = MockMvcBuilders.standaloneSetup(new UserApprovalController(approval))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/api/users/7/approval-context").param("orgUnitId", "3"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("""
                                {
                                  "version": 0,
                                  "orgUnitId": "3",
                                  "areaIds": ["9"],
                                  "roles": [{"role": "ASSIGNEE", "scopeType": "ORG_UNIT"}]
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        assertEquals(UserStatus.PENDING, target.getStatus());
        verifyNoInteractions(users, audits);
    }
}
