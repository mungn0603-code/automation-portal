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
import com.team1.portal.domain.organization.repository.ReadableOptionRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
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
    private final ReadableOptionRepository readable = mock(ReadableOptionRepository.class);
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
                readable,
                new TaskReadPolicy());
        mvc = MockMvcBuilders.standaloneSetup(new OptionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // 역할에 관계없이 활성 사용자의 사업 목록은 문자열 ID·이름만 제공하고 캐시하지 않는다.
    @ParameterizedTest
    @EnumSource(UserRoleType.class)
    void returnsBusinessOptions(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(user(role, UserStatus.ACTIVE));
        when(businesses.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(business));
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value("1"))
                .andExpect(jsonPath("$.items[0].name").value("사업 1"));
        verify(businesses).findAllByActiveTrueOrderBySortOrderAscIdAsc();
    }


    // 전역 활성 조직의 ID·이름을 반환하고 폐쇄 조직은 등록 선택 목록에서 제외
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

    // 관리자·리더는 사업·과정 조회 없이 사용자 관리용 활성 영역을 받고 빈 목록도 허용한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,false", "LEADER,false", "ADMIN,true", "LEADER,true"})
    void returnsUserAreaOptionsWithoutCourses(UserRoleType role, boolean withAreaLeader) throws Exception {
        var actor = user(role, UserStatus.ACTIVE).user();
        if (withAreaLeader) {
            var combined = new java.util.ArrayList<>(actor.roles());
            combined.add(user(UserRoleType.LEADER, UserStatus.ACTIVE, LeaderType.AREA).user().roles().getFirst());
            actor = new AuthResponse.UserInfo(actor.id(), actor.email(), actor.name(), actor.status(),
                    actor.orgUnit(), actor.areas(), combined);
        }
        when(session.currentUser(any())).thenReturn(new AuthResponse(actor));
        var area = new Area("A", "담당 영역", 0, true, false);
        ReflectionTestUtils.setField(area, "id", 4L);
        when(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(area));
        mvc.perform(get("/api/options/user-areas"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value("4"))
                .andExpect(jsonPath("$.items[0].name").value("담당 영역"));
        when(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of());
        mvc.perform(get("/api/options/user-areas"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        verifyNoInteractions(businesses, orgUnits, readable);
    }

    // 일반 사용자·열람자·소속 없는 리더·승인 대기·비활성 계정은 영역 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,ACTIVE,false,,ACCESS_DENIED", "VIEWER,ACTIVE,false,,ACCESS_DENIED",
            "LEADER,ACTIVE,true,ORG_UNIT,ACCESS_DENIED", "LEADER,ACTIVE,false,AREA,ACCESS_DENIED",
            "LEADER,PENDING,false,ORG_UNIT,APPROVAL_REQUIRED", "ADMIN,INACTIVE,false,,ACCOUNT_INACTIVE"})
    void rejectsUnauthorizedUserAreaOptions(
            UserRoleType role,
            UserStatus state,
            boolean withoutOrganization,
            LeaderType leaderType,
            String code
    ) throws Exception {
        var current = user(role, state, leaderType).user();
        if (withoutOrganization) {
            current = new AuthResponse.UserInfo(current.id(), current.email(), current.name(), state,
                    null, current.areas(), current.roles());
        }
        when(session.currentUser(any())).thenReturn(new AuthResponse(current));
        mvc.perform(get("/api/options/user-areas"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(code));
        verifyNoInteractions(businesses, orgUnits, areas, readable);
    }

    // 비어 있는 설정 목록은 오류 대신 빈 배열 반환
    @Test
    void emptyOptionsAreEmptyArray() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "3", "test@example.com", "사용자", UserStatus.ACTIVE, null, List.of(), List.of()
        )));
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

    // 일반 사용자는 신규 등록용 조직·영역 전체 설정을 조회할 수 없다.
    @Test
    void rejectsNonAdminBeforeRepositoryAccess() throws Exception {
        for (var role : List.of(UserRoleType.ASSIGNEE, UserRoleType.LEADER, UserRoleType.VIEWER)) {
            when(session.currentUser(any())).thenReturn(user(role, UserStatus.ACTIVE));
            for (String path : List.of("org-units", "areas")) {
                mvc.perform(get("/api/options/" + path).param("businessId", "1"))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            }
        }
        verifyNoInteractions(businesses, orgUnits, areas);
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

    // 비활성 계정에는 사업 선택 목록도 공개하지 않고 저장소 조회 전에 거부한다.
    @Test
    void inactiveAccountIsRejected() throws Exception {
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ASSIGNEE, UserStatus.INACTIVE));
        mvc.perform(get("/api/options/businesses"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        verifyNoInteractions(businesses, orgUnits, areas);
    }

    // 테스트 사용자의 현재 역할과 계정 상태 구성
    private static AuthResponse user(UserRoleType role, UserStatus status) {
        return user(role, status, LeaderType.ORG_UNIT);
    }

    // 리더 유형별 관리 권한을 구분하는 현재 사용자 정보를 준비한다.
    private static AuthResponse user(UserRoleType role, UserStatus status, LeaderType leaderType) {
        var organization = role == UserRoleType.LEADER ? new AuthResponse.OrgUnitInfo("1", "조직 단위 1") : null;
        return new AuthResponse(
                new AuthResponse.UserInfo(
                        "3", "test@example.com", "사용자", status, organization, List.of(),
                        List.of(new AuthResponse.RoleInfo(role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                                role == UserRoleType.LEADER ? leaderType : null, null, organization,
                                role == UserRoleType.LEADER && leaderType == LeaderType.AREA
                                        ? new AuthResponse.AreaInfo("1", "영역 1") : null))
                )
        );
    }
}
