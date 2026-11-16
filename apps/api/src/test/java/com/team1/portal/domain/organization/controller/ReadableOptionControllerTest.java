package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.*;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.repository.*;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReadableOptionControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final OrgUnitRepository organizations = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final ReadableOptionRepository readable = mock(ReadableOptionRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private Business business;
    private MockMvc mvc;

    // 실제 조회 정책과 입력 바인딩을 연결하고 메타데이터 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        business = new Business("사업", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(session.currentUser(any())).thenReturn(new AuthResponse(reader("ASSIGNEE", false)));
        var service = new OptionService(businesses, organizations, areas, readable, new TaskReadPolicy());
        mvc = MockMvcBuilders.standaloneSetup(new OptionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 내 배정·다른 영역 열람·리더·열람자 범위를 적용하고 빈 과정과 중복 조직을 함께 처리한다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,false,all,3,4", "ASSIGNEE,true,all,3,4|5", "ASSIGNEE,true,mine,3,4",
            "AREA,false,all,3|5|6,4|5", "AREA,false,mine,3,4", "ORG,false,all,3|6,4|5",
            "VIEWER_ASSIGNEE,false,all,3|5,4", "VIEWER_LEADER,false,all,3|5,4|5",
            "ADMIN,false,all,3|5|6,4|5", "NONE,false,all,,"})
    void returnsOnlyReadableOptions(String role, boolean cross, String scope, String orgIds, String areaIds) throws Exception {
        var own = org(3, false);
        var other = org(5, false);
        var closed = org(6, true);
        var mine = area(4);
        var otherArea = area(5);
        var assigned = course(10, own);
        var current = new User("user@example.com", "사용자", UserStatus.ACTIVE, own);
        ReflectionTestUtils.setField(current, "id", 3L);
        when(readable.courses(1L)).thenReturn(List.of(assigned, course(11, own), course(20, other), course(30, closed)));
        when(readable.areas()).thenReturn(List.of(mine, otherArea));
        when(readable.assignments(3L, 1L)).thenReturn(List.of(new CourseAssignee(assigned, mine, current)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(reader(role, cross)));
        for (var selection : Map.of("org-units", expected(orgIds), "areas", expected(areaIds)).entrySet()) {
            var response = mvc.perform(get("/api/options/" + selection.getKey()).param("businessId", "1")
                            .param("purpose", "read").param("scope", scope))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn().getResponse();
            var body = JsonMapper.builder().build().readValue(response.getContentAsString(StandardCharsets.UTF_8),
                    OptionResponse.class);
            assertEquals(selection.getValue(), body.items().stream().map(OptionResponse.Item::id).toList());
        }
        verifyNoInteractions(organizations, areas);
    }

    // 선택 사업에 과정이 없으면 추가 영역·배정 조회 없이 빈 선택 목록을 반환한다.
    @Test
    void returnsEmptyOptionsWithoutCourses() throws Exception {
        mvc.perform(get("/api/options/areas").param("businessId", "1").param("purpose", "read"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(readable, never()).areas();
        verify(readable, never()).assignments(anyLong(), anyLong());
        verifyNoInteractions(organizations, areas);
    }

    // 잘못된 신규 목적·범위 값은 저장소 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"purpose,unknown", "scope,unknown"})
    void rejectsInvalidPurposeOrScope(String field, String value) throws Exception {
        var request = get("/api/options/org-units").param("businessId", "1");
        if (!"purpose".equals(field)) {
            request.param("purpose", "read");
        }
        mvc.perform(request.param(field, value)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(businesses, organizations, areas, readable);
    }

    // 비활성 계정은 조회용 목적도 사용할 수 없다.
    @Test
    void rejectsInactiveReader() throws Exception {
        var active = reader("ASSIGNEE", false);
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                active.id(), active.email(), active.name(), UserStatus.INACTIVE,
                active.orgUnit(), active.areas(), active.roles())));
        mvc.perform(get("/api/options/areas").param("businessId", "1").param("purpose", "read"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        verifyNoInteractions(businesses, readable);
    }

    // 현재 역할·실제 소속·공통 영역을 조합해 조회 조건을 준비한다.
    private AuthResponse.UserInfo reader(String kind, boolean cross) {
        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        var area = new AuthResponse.AreaInfo("4", "영역", cross);
        var role = switch (kind) {
            case "ASSIGNEE" -> new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, org);
            case "AREA" -> new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.AREA, null, org, area);
            case "ORG" -> new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, org);
            case "VIEWER_ASSIGNEE" -> new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL,
                    null, ViewerTargetRole.ASSIGNEE, null);
            case "VIEWER_LEADER" -> new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL,
                    null, ViewerTargetRole.LEADER, null);
            case "ADMIN" -> new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null);
            default -> null;
        };
        return new AuthResponse.UserInfo("3", "user@example.com", "사용자", UserStatus.ACTIVE, org,
                List.of(area), role == null ? List.of() : List.of(role));
    }

    // CSV의 예상 문자열 ID 순서를 배열로 변환한다.
    private List<String> expected(String values) {
        return values == null ? List.of() : Arrays.asList(values.split("\\|"));
    }

    // 조회 정책을 적용할 조직 상태와 ID를 준비한다.
    private OrgUnit org(long id, boolean closed) {
        var org = new OrgUnit("조직 " + id, 0, true, closed);
        ReflectionTestUtils.setField(org, "id", id);
        return org;
    }

    // 표시순으로 저장소에서 반환할 영역을 준비한다.
    private Area area(long id) {
        var area = new Area("A" + id, "영역 " + id, 0, true, false);
        ReflectionTestUtils.setField(area, "id", id);
        return area;
    }

    // 업무가 없어도 현재 과정 범위로 선택 목록에 포함할 과정을 준비한다.
    private Course course(long id, OrgUnit org) {
        var course = new Course(business, org, new CreateCourseRequest("1", "C" + id, org.getId().toString(),
                "과정 " + id, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2), 10, List.of()));
        ReflectionTestUtils.setField(course, "id", id);
        return course;
    }
}
