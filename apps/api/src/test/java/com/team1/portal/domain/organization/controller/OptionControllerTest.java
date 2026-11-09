package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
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

class OptionControllerTest {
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
        var service = new OptionService(businesses, orgUnits, areas);
        mvc = MockMvcBuilders.standaloneSetup(new OptionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // 사업 목록은 문자열 ID와 표시 이름만 제공
    @Test
    void returnsBusinessOptions() throws Exception {
        when(businesses.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(business));
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("1"))
                .andExpect(jsonPath("$.items[0].name").value("사업 1"));
        verify(businesses).findAllByActiveTrueOrderBySortOrderAscIdAsc();
    }

    // 조직은 사업별 소속을 새로 가정하지 않고 전역 설정에서 조회
    @Test
    void returnsGlobalOrgUnitsForActiveBusiness() throws Exception {
        var org = new OrgUnit("조직 1", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 2L);
        when(orgUnits.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(org));
        mvc.perform(get("/api/options/org-units").param("businessId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("2"))
                .andExpect(jsonPath("$.items[0].name").value("조직 1"));
    }

    // 활성 조직 중 폐쇄 조직은 신규 등록 선택 목록에서 제외
    @Test
    void excludesClosedOrganizationsFromRegistrationOptions() throws Exception {
        var open = new OrgUnit("운영 조직", 0, true, false);
        var closed = new OrgUnit("폐쇄 조직", 1, true, true);
        ReflectionTestUtils.setField(open, "id", 2L);
        ReflectionTestUtils.setField(closed, "id", 3L);
        when(orgUnits.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(open, closed));
        mvc.perform(get("/api/options/org-units").param("businessId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value("2"));
        when(orgUnits.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(closed));
        mvc.perform(get("/api/options/org-units").param("businessId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    // 영역 목록은 활성 사업을 확인한 후 조회
    @Test
    void returnsAreaOptions() throws Exception {
        var area = new Area("AREA1", "영역 1", 0, true, false);
        ReflectionTestUtils.setField(area, "id", 3L);
        when(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(area));
        mvc.perform(get("/api/options/areas").param("businessId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("3"));
    }

    // 비어 있는 설정 목록은 오류 대신 빈 배열 반환
    @Test
    void emptyOptionsAreEmptyArray() throws Exception {
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    // 형식 오류·범위 초과·없는 사업은 목록 조회 전에 차단
    @Test
    void rejectsInvalidBusinessIds() throws Exception {
        for (String id : List.of("0", "-1", "abc", "9999999999999999999999", "99")) {
            mvc.perform(get("/api/options/org-units").param("businessId", id))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("businessId"));
        }
        verifyNoInteractions(orgUnits, areas);
    }

    // 비활성 사업으로 조직·영역 목록을 요청할 수 없음
    @Test
    void inactiveBusinessIsRejected() throws Exception {
        ReflectionTestUtils.setField(business, "active", false);
        for (String path : List.of("org-units", "areas")) {
            mvc.perform(get("/api/options/" + path).param("businessId", "1"))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(orgUnits, areas);
    }

    // 일반 사용자에게 전체 설정 목록이 노출되지 않도록 역할 검사
    @Test
    void rejectsNonAdminBeforeRepositoryAccess() throws Exception {
        for (var role : List.of(UserRoleType.ASSIGNEE, UserRoleType.LEADER, UserRoleType.VIEWER)) {
            when(session.currentUser(any())).thenReturn(user(role, UserStatus.ACTIVE));
            for (String path : List.of("businesses", "org-units", "areas")) {
                mvc.perform(get("/api/options/" + path).param("businessId", "1"))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            }
        }
        verifyNoInteractions(businesses, orgUnits, areas);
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

    // 비로그인은 기존 세션 오류를 유지
    @Test
    void missingSessionIsRejected() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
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
