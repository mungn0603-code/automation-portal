package com.team1.portal.domain.user.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.service.CourseAssignmentPolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.service.AssigneeCandidateService;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AssigneeCandidateControllerTest {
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

    // 현재 페이지 후보를 문자열 ID·활성 영역 목록으로 변환하고 전체 건수 유지
    @Test
    void returnsCandidatePageAndActiveAreas() throws Exception {
        var candidate = new User("user01@example.com", "담당자 A", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(candidate, "id", 4L);
        var inactiveArea = new Area("area2", "영역 2", 0, false, false);
        ReflectionTestUtils.setField(inactiveArea, "id", 2L);
        when(users.findAssigneeCandidates(eq(1L), eq(1L), eq(UserStatus.ACTIVE),
                eq(UserRoleType.ASSIGNEE), eq("user"), any()))
                .thenAnswer(invocation -> {
                    Pageable pageable = invocation.getArgument(5);
                    assertEquals(1, pageable.getPageNumber());
                    assertEquals(20, pageable.getPageSize());
                    assertEquals(List.of("name", "id"), pageable.getSort().stream()
                            .map(order -> order.getProperty()).toList());
                    return new PageImpl<>(List.of(candidate), pageable, 21);
                });
        when(userAreas.findAllByUser_IdIn(List.of(4L))).thenReturn(List.of(
                new UserArea(candidate, area), new UserArea(candidate, inactiveArea)
        ));

        mvc.perform(request().param("q", " USER ").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("4"))
                .andExpect(jsonPath("$.items[0].email").value("user01@example.com"))
                .andExpect(jsonPath("$.items[0].orgUnitId").value("1"))
                .andExpect(jsonPath("$.items[0].areaIds[0]").value("1"))
                .andExpect(jsonPath("$.items[0].areaIds.length()").value(1))
                .andExpect(jsonPath("$.totalElements").value(21))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    // 기본 페이지와 빈 결과를 유지하고 불필요한 영역 조회 생략
    @Test
    void defaultsToFirstPageAndEmptyResult() throws Exception {
        mvc.perform(request())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items").isEmpty());
        verify(users).findAssigneeCandidates(eq(1L), eq(1L), eq(UserStatus.ACTIVE),
                eq(UserRoleType.ASSIGNEE), eq(""), any());
        verifyNoInteractions(userAreas);
    }

    // 필수 ID가 누락되면 필드 검증 오류로 반환
    @Test
    void missingIdsAreValidationErrors() throws Exception {
        mvc.perform(get("/api/admin/assignee-candidates"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(users);
    }

    // ID 형식·Long 범위·페이지 범위·검색어 길이 오류를 서버 오류 없이 처리
    @Test
    void invalidQueryIsRejected() throws Exception {
        for (String[] input : List.of(
                new String[]{"businessId", "abc"},
                new String[]{"orgUnitId", "0"},
                new String[]{"areaId", "99999999999999999999999"},
                new String[]{"page", "-1"},
                new String[]{"page", "abc"},
                new String[]{"page", Integer.toString(Integer.MAX_VALUE)},
                new String[]{"size", "0"},
                new String[]{"size", "101"},
                new String[]{"q", "가".repeat(101)}
        )) {
            var request = get("/api/admin/assignee-candidates");
            // 같은 쿼리를 중복 전달하지 않고 해당 값만 교체
            request.param(input[0], input[1]);
            for (String field : List.of("businessId", "orgUnitId", "areaId")) {
                if (!field.equals(input[0])) {
                    request.param(field, "1");
                }
            }
            mvc.perform(request)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(users);
    }

    // 비활성 참조와 없는 참조는 후보 검색 전에 거부
    @Test
    void unavailableReferencesAreRejected() throws Exception {
        ReflectionTestUtils.setField(business, "active", false);
        mvc.perform(request()).andExpect(status().isBadRequest());
        ReflectionTestUtils.setField(business, "active", true);
        ReflectionTestUtils.setField(org, "active", false);
        mvc.perform(request()).andExpect(status().isBadRequest());
        ReflectionTestUtils.setField(org, "active", true);
        when(areas.findById(1L)).thenReturn(Optional.empty());
        mvc.perform(request()).andExpect(status().isBadRequest());
        verifyNoInteractions(users);
    }

    // 없는 과정은 후보 이메일 조회 전에 404로 거부
    @Test
    void missingExistingCourseIsRejected() throws Exception {
        mvc.perform(request().param("courseId", "21"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(users);
    }

    // 관리자 종료 과정 후보는 허용하고 기존 비활성 사업·조직 선택 목록을 재검사하지 않음
    @Test
    void adminCanSearchEndedCourseCandidates() throws Exception {
        existingCourse(true, true);
        mvc.perform(request().param("courseId", "21"))
                .andExpect(status().isOk());
        verifyNoInteractions(businesses, orgUnits);
        verify(users).findAssigneeCandidates(eq(1L), eq(1L), any(), any(), eq(""), any());
    }

    // 리더는 오늘 종료되는 과정의 처리 영역에 비활성 배정이 있을 때만 조회
    @Test
    void leaderNeedsInactiveAssignmentInProcessingArea() throws Exception {
        existingCourse(false, false);
        when(session.currentUser(any())).thenReturn(user(UserRoleType.LEADER, UserStatus.ACTIVE));
        var inactive = new User("inactive@example.com", "비활성 담당", UserStatus.INACTIVE, org);
        var course = courses.findById(21L).orElseThrow();
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, area, inactive)));
        mvc.perform(request().param("courseId", "21")).andExpect(status().isOk());
        clearInvocations(users);
        when(policy.access(any(), any(), anyList(), anyList()))
                .thenReturn(new CourseAssignmentPolicy.Access(false, Set.of(2L)));
        mvc.perform(request().param("courseId", "21")).andExpect(status().isForbidden());
        verifyNoInteractions(users);
        when(policy.access(any(), any(), anyList(), anyList()))
                .thenReturn(new CourseAssignmentPolicy.Access(false, Set.of(1L)));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of());
        mvc.perform(request().param("courseId", "21")).andExpect(status().isForbidden());
        verifyNoInteractions(users);
    }

    // 저장된 과정 조건 불일치·리더 종료 과정·정책 거부가 후보 조회로 이어지지 않음
    @Test
    void courseConditionsAndPolicyAreEnforced() throws Exception {
        var course = existingCourse(false, true);
        mvc.perform(request().param("courseId", "21")).andExpect(status().isConflict());
        when(policy.access(any(), any(), anyList(), anyList()))
                .thenReturn(new CourseAssignmentPolicy.Access(true, Set.of(1L)));
        ReflectionTestUtils.setField(business, "id", 2L);
        mvc.perform(request().param("courseId", "21")).andExpect(status().isBadRequest());
        ReflectionTestUtils.setField(business, "id", 1L);
        when(policy.access(any(), eq(course), anyList(), anyList()))
                .thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));
        mvc.perform(request().param("courseId", "21")).andExpect(status().isForbidden());
        verifyNoInteractions(users);
    }

    // 양수 ID 형식과 Long 범위를 기존 과정 ID에도 적용
    @Test
    void invalidCourseIdIsRejected() throws Exception {
        for (String value : List.of("", "0", "abc", "99999999999999999999999")) {
            mvc.perform(request().param("courseId", value)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(courses, users);
    }

    // 기존 과정과 실제 공통 정책 반환값을 연결할 저장소 조건 구성
    private Course existingCourse(boolean admin, boolean ended) {
        var course = mock(Course.class);
        when(course.getId()).thenReturn(21L);
        when(course.getBusiness()).thenReturn(business);
        when(course.getOrgUnit()).thenReturn(org);
        when(course.getEndDate()).thenReturn(LocalDate.of(2026, 11, ended ? 9 : 10));
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        when(areas.findAll()).thenReturn(List.of(area));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of());
        when(policy.access(any(), eq(course), anyList(), anyList()))
                .thenReturn(new CourseAssignmentPolicy.Access(admin, Set.of(1L)));
        return course;
    }

    // 리더·담당자·열람 전용은 조회·확인 권한만으로 후보 이메일을 열람하지 못함
    @Test
    void nonAdminIsDeniedBeforeRepositoryAccess() throws Exception {
        for (var role : List.of(UserRoleType.LEADER, UserRoleType.ASSIGNEE, UserRoleType.VIEWER)) {
            when(session.currentUser(any())).thenReturn(user(role, UserStatus.ACTIVE));
            mvc.perform(request()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        verifyNoInteractions(businesses, orgUnits, areas, users, userAreas);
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

    // 세션이 없으면 후보 목록을 반환하지 않음
    @Test
    void missingSessionIsDenied() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(request()).andExpect(status().isUnauthorized());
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
