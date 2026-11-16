package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.controller.OptionController;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.organization.repository.ReadableOptionRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomOptionControllerTest {

    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final OrgUnitRepository orgUnits = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;
    private Business business;

    // 실제 서비스와 인증 인터셉터를 연결하고 저장소만 대체
    @BeforeEach
    void setUp() {
        business = new Business("사업 1", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.ACTIVE));
        var service = new OptionService(businesses, orgUnits, areas,
                mock(ReadableOptionRepository.class),
                new TaskReadPolicy());
        mvc = MockMvcBuilders.standaloneSetup(new OptionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // T023: 승인 대기는 업무 목록에 접근할 수 없음
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_pendingAccountIsRejected() throws Exception {
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.PENDING));
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        verifyNoInteractions(businesses);
    }

    // 테스트 사용자의 현재 역할과 계정 상태 구성
    private static AuthResponse user(UserRoleType role, UserStatus status) {
        return new AuthResponse(
                new AuthResponse.UserInfo(
                        "3", "test@example.com", "사용자", status, null, List.of(),
                        List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))
                )
        );
    }
}
