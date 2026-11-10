package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.service.CourseAssignmentPolicy;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.controller.AssigneeCandidateController;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.service.AssigneeCandidateService;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomAssigneeCandidateControllerTest {

    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final OrgUnitRepository orgUnits = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository userAreas = mock(UserAreaRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final CourseAssignmentPolicy policy = mock(CourseAssignmentPolicy.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-09T15:00:00Z"), ZoneOffset.UTC);
    private MockMvc mvc;
    private Business business;
    private OrgUnit org;
    private Area area;

    // 인증 인터셉터·실제 서비스·요청 검증을 연결하고 DB 저장소만 대체
    @BeforeEach
    void setUp() {
        business = new Business("사업 1", 0, true);
        org = new OrgUnit("조직 1", 0, true, false);
        area = new Area("area1", "영역 1", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(org, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(orgUnits.findById(1L)).thenReturn(Optional.of(org));
        when(areas.findById(1L)).thenReturn(Optional.of(area));
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.ACTIVE));
        when(users.findAssigneeCandidates(anyLong(), anyLong(), any(), any(), anyString(), any()))
                .thenAnswer(invocation -> Page.empty(invocation.getArgument(5)));
        var service = new AssigneeCandidateService(businesses, orgUnits, areas, users, userAreas,
                courses, assignments, policy, clock);
        mvc = MockMvcBuilders.standaloneSetup(new AssigneeCandidateController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // T023: 승인 대기는 기존 업무 승인 검사에서 차단
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_pendingAccountIsDenied() throws Exception {
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.PENDING));
        mvc.perform(request()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        verifyNoInteractions(users);
    }

    // 정상 참조를 가진 공통 후보 조회 요청 구성
    private static MockHttpServletRequestBuilder request() {
        return get("/api/admin/assignee-candidates")
                .param("businessId", "1").param("orgUnitId", "1").param("areaId", "1");
    }

    // 현재 사용자 역할·상태를 응답 형태로 구성
    private static AuthResponse user(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo(
                "3", "test@example.com", "사용자", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))
        ));
    }
}
