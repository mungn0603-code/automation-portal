package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.CourseListFilter;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CourseServiceTest {
    private static final CourseListFilter NO_FILTER = new CourseListFilter(null, null, null, null, null, null);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignees = mock(CourseAssigneeRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final OrgUnitRepository orgUnits = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TaskGenerationService generation = mock(TaskGenerationService.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final TemplateManagementLock templateChanges = mock(TemplateManagementLock.class);
    private final CourseService service = new CourseService(
            courses, assignees, businesses, orgUnits, areas, users, generation, audits, JsonMapper.builder().build(),
            Clock.fixed(Instant.parse("2027-03-31T14:59:59Z"), ZoneOffset.UTC), templateChanges
    );
    private Business business;
    private OrgUnit orgUnit;
    private Area area;

    // 각 시험에서 사용할 활성 참조와 저장 ID 준비
    @BeforeEach
    void setUp() {
        business = new Business("사업", 0, true);
        orgUnit = new OrgUnit("조직", 0, true, false);
        area = new Area("A", "영역", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(orgUnit, "id", 2L);
        ReflectionTestUtils.setField(area, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(orgUnits.findById(2L)).thenReturn(Optional.of(orgUnit));
        when(areas.findById(1L)).thenReturn(Optional.of(area));
        when(courses.saveAndFlush(any())).thenAnswer(invocation -> {
            Course course = invocation.getArgument(0);
            ReflectionTestUtils.setField(course, "id", 21L);
            return course;
        });
    }

    // 신규 미배정 과정도 생성기를 호출하고 실제 생성 건수를 반환
    @Test
    void createsCourseAndReturnsGeneratedCount() {
        when(generation.generate(any())).thenReturn(4);
        var result = service.create(user(UserRoleType.ADMIN), request(List.of()));
        assertEquals("21", result.course().id());
        assertEquals(4, result.generatedTaskCount());
        assertEquals(List.of(), result.course().assignees());
        var order = inOrder(templateChanges, courses, assignees, generation);
        order.verify(templateChanges).forGeneration();
        order.verify(courses).saveAndFlush(any());
        order.verify(assignees).saveAll(anyList());
        order.verify(generation).generate(any());
    }

    // 공동 담당 후보를 다시 검사하고 ID 순으로 배정 응답 반환
    @Test
    void revalidatesAndStoresJointAssignees() {
        var first = new User("a@example.com", "가", UserStatus.ACTIVE, orgUnit);
        var second = new User("b@example.com", "나", UserStatus.ACTIVE, orgUnit);
        ReflectionTestUtils.setField(first, "id", 3L);
        ReflectionTestUtils.setField(second, "id", 4L);
        when(users.findEligibleAssignees(List.of(4L, 3L), 2L, 1L, UserStatus.ACTIVE, UserRoleType.ASSIGNEE))
                .thenReturn(List.of(second, first));
        var result = service.create(user(UserRoleType.ADMIN), request(List.of(new CourseAssignees("1", List.of("4", "3")))));
        assertEquals(List.of("3", "4"), result.course().assignees().getFirst().userIds());
        assertEquals(List.of("가", "나"), result.course().assignees().getFirst().users().stream()
                .map(value -> value.name()).toList());
        assertFalse(result.course().isReadOnly());
        verify(users).findEligibleAssignees(List.of(4L, 3L), 2L, 1L, UserStatus.ACTIVE, UserRoleType.ASSIGNEE);
    }

    // 담당자가 비활성·다른 조직·영역·역할로 후보에서 빠지면 과정도 저장하지 않음
    @Test
    void rejectsStaleAssigneeCandidate() {
        when(users.findEligibleAssignees(anyList(), eq(2L), eq(1L), any(), any())).thenReturn(List.of());
        assertField("assignees[0].userIds", () -> service.create(user(UserRoleType.ADMIN),
                request(List.of(new CourseAssignees("1", List.of("3"))))));
        verify(courses, never()).saveAndFlush(any());
        verifyNoInteractions(generation);
    }

    // 같은 영역·사용자 중복 입력은 요청 경로로 거부
    @Test
    void rejectsDuplicateAssignments() {
        var empty = new CourseAssignees("1", List.of());
        assertField("assignees[1].areaId", () -> service.create(user(UserRoleType.ADMIN), request(List.of(empty, empty))));
        assertField("assignees[0].userIds", () -> service.create(user(UserRoleType.ADMIN),
                request(List.of(new CourseAssignees("1", List.of("3", "3"))))));
        verify(courses, never()).saveAndFlush(any());
    }

    // 역전 날짜는 endDate 필드 오류로 반환
    @Test
    void rejectsReversedDates() {
        var input = request(List.of());
        var reversed = new CreateCourseRequest("1", "C1", "2", "과정", input.endDate(), input.startDate(), 0, List.of());
        assertField("endDate", () -> service.create(user(UserRoleType.ADMIN), reversed));
        verifyNoInteractions(courses, generation);
    }

    // 비활성 사업·조직·영역은 신규 등록에 사용 불가
    @Test
    void rejectsInactiveReferences() {
        ReflectionTestUtils.setField(business, "active", false);
        assertField("businessId", () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
        ReflectionTestUtils.setField(business, "active", true);
        ReflectionTestUtils.setField(orgUnit, "active", false);
        assertField("orgUnitId", () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
        ReflectionTestUtils.setField(orgUnit, "active", true);
        ReflectionTestUtils.setField(area, "active", false);
        assertField("assignees[0].areaId", () -> service.create(user(UserRoleType.ADMIN),
                request(List.of(new CourseAssignees("1", List.of())))));
    }

    // 활성 상태여도 폐쇄된 조직의 신규 등록은 배정 유무와 관계없이 저장 전에 거부
    @Test
    void rejectsClosedOrganizationBeforeSaving() {
        ReflectionTestUtils.setField(orgUnit, "closed", true);
        assertField("orgUnitId", () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
        assertField("orgUnitId", () -> service.create(user(UserRoleType.ADMIN),
                request(List.of(new CourseAssignees("1", List.of("3"))))));
        verifyNoInteractions(courses, assignees, generation, users);
    }

    // 사업에 관계없이 중복 외부 키는 409로 거부
    @Test
    void rejectsExistingExternalKey() {
        when(courses.existsByExternalKey("C1")).thenReturn(true);
        assertCode(ErrorCode.CONFLICT, () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
        verifyNoInteractions(generation);
    }

    // 사전 중복 조회 이후 발생한 DB 고유 키 충돌도 409로 변환
    @Test
    void mapsConcurrentExternalKeyConflict() {
        doThrow(new DataIntegrityViolationException("중복",
                new ConstraintViolationException(
                        "중복", new SQLException("duplicate", "23505"), "uq_courses_external_key"
                ))).when(courses).saveAndFlush(any());
        assertCode(ErrorCode.CONFLICT, () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
        verifyNoInteractions(generation);
    }

    // 생성기 실패는 성공 응답으로 바꾸지 않고 트랜잭션 호출자에게 전달
    @Test
    void propagatesGenerationFailure() {
        when(generation.generate(any())).thenThrow(new IllegalStateException("생성 실패"));
        assertThrows(IllegalStateException.class, () -> service.create(user(UserRoleType.ADMIN), request(List.of())));
    }

    // 관리 API는 리더·담당자·열람 전용 사용자 모두 거부
    @Test
    void deniesNonAdministrators() {
        for (var role : List.of(UserRoleType.LEADER, UserRoleType.ASSIGNEE, UserRoleType.VIEWER)) {
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.create(user(role), request(List.of())));
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.list(user(role), "1", 0, 20, NO_FILTER));
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.detail(user(role), "21"));
        }
        assertCode(ErrorCode.UNAUTHENTICATED, () -> service.detail(null, "21"));
        verifyNoInteractions(courses, businesses, generation);
    }

    // 페이지·Long 범위 오류와 없는 상세 경로는 공통 오류 사용
    @Test
    void validatesPagesIdsAndMissingDetail() {
        assertField("page", () -> service.list(user(UserRoleType.ADMIN), "1", -1, 20, NO_FILTER));
        assertField("size", () -> service.list(user(UserRoleType.ADMIN), "1", 0, 101, NO_FILTER));
        assertField("page", () -> service.list(user(UserRoleType.ADMIN), "1", Integer.MAX_VALUE, 100, NO_FILTER));
        assertField("courseId", () -> service.detail(user(UserRoleType.ADMIN), "9223372036854775808"));
        assertCode(ErrorCode.NOT_FOUND, () -> service.detail(user(UserRoleType.ADMIN), "21"));
    }

    // 조직 필터의 잘못된 ID와 없는 조직은 목록 조회 전에 필드 오류로 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"", "0", "01", "9223372036854775808", "999"})
    void rejectsInvalidOrganizationFilter(String orgUnitId) {
        when(businesses.existsById(1L)).thenReturn(true);
        var filter = new CourseListFilter(null, orgUnitId, null, null, null, null);
        assertField("orgUnitId", () -> service.list(user(UserRoleType.ADMIN), "1", 0, 20, filter));
        verifyNoInteractions(courses, assignees);
    }

    // 빈 페이지는 배정 쿼리 없이 빈 목록과 전체 건수 반환
    @ParameterizedTest
    @CsvSource({",", "'   ',", "' Course ',2"})
    void returnsEmptyPageWithoutAssignmentQuery(String q, String orgUnitId) {
        when(businesses.existsById(1L)).thenReturn(true);
        when(orgUnits.existsById(2L)).thenReturn(true);
        when(courses.findAll(ArgumentMatchers.<Specification<Course>>any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        var filter = new CourseListFilter(q, orgUnitId, null, null, null, null);
        var result = service.list(user(UserRoleType.ADMIN), "1", 0, 20, filter);
        assertEquals(List.of(), result.items());
        assertEquals(0, result.totalElements());
        verifyNoInteractions(assignees);
    }

    // 여러 과정의 배정을 한 번에 조회하고 상세에서도 같은 배정 구조 반환
    @Test
    void batchesAssignmentsAndReturnsDetail() {
        var first = new Course(business, orgUnit, request(List.of()));
        var second = new Course(business, orgUnit, request(List.of()));
        ReflectionTestUtils.setField(first, "id", 22L);
        ReflectionTestUtils.setField(second, "id", 21L);
        var assignee = new User("a@example.com", "담당자", UserStatus.INACTIVE, orgUnit);
        ReflectionTestUtils.setField(assignee, "id", 3L);
        var assignment = new com.team1.portal.domain.course.entity.CourseAssignee(second, area, assignee);
        when(businesses.existsById(1L)).thenReturn(true);
        when(courses.findAll(ArgumentMatchers.<Specification<Course>>any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(first, second)));
        when(assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(22L, 21L)))
                .thenReturn(List.of(assignment));
        var page = service.list(user(UserRoleType.ADMIN), "1", 0, 20, NO_FILTER);
        assertTrue(page.items().getFirst().assignees().isEmpty());
        assertEquals(List.of("3"), page.items().get(1).assignees().getFirst().userIds());
        assertEquals("조직", page.items().get(1).orgUnitName());
        var group = page.items().get(1).assignees().getFirst();
        assertEquals("영역", group.areaName());
        assertEquals("a@example.com", group.users().getFirst().email());
        assertEquals(UserStatus.INACTIVE, group.users().getFirst().status());
        verify(assignees, times(1)).findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(anyList());
        var pageable = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(courses).findAll(ArgumentMatchers.<Specification<Course>>any(), pageable.capture());
        assertTrue(pageable.getValue().getSort().getOrderFor("id").isDescending());
        when(courses.findById(21L)).thenReturn(Optional.of(second));
        when(assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(assignment));
        assertEquals(page.items().get(1), service.detail(user(UserRoleType.ADMIN), "21").course());
    }

    // 기존 배정의 비활성 담당자도 현재 이름·상태와 ID 순서를 유지
    @Test
    void includesInactiveAssigneesInDetail() {
        var course = new Course(business, orgUnit, request(List.of()));
        ReflectionTestUtils.setField(course, "id", 21L);
        var active = new User("a@example.com", "현재 이름", UserStatus.ACTIVE, orgUnit);
        var inactive = new User("b@example.com", "비활성 담당자", UserStatus.INACTIVE, orgUnit);
        ReflectionTestUtils.setField(active, "id", 3L);
        ReflectionTestUtils.setField(inactive, "id", 4L);
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        when(assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(
                        new com.team1.portal.domain.course.entity.CourseAssignee(course, area, inactive),
                        new com.team1.portal.domain.course.entity.CourseAssignee(course, area, active)
                ));
        var result = service.detail(user(UserRoleType.ADMIN), "21").course().assignees().getFirst();
        assertEquals(List.of("3", "4"), result.userIds());
        assertEquals(List.of("3", "4"), result.users().stream().map(value -> value.id()).toList());
        assertEquals("현재 이름", result.users().getFirst().name());
        assertEquals(UserStatus.INACTIVE, result.users().get(1).status());
        verifyNoInteractions(users);
    }

    // 종료일 당일·전날은 날짜만으로 제한하지 않고 종료 다음 날부터 읽기 전용
    @Test
    void calculatesReadOnlyAtKoreanMidnight() {
        assertFalse(service.create(user(UserRoleType.ADMIN), request(List.of())).course().isReadOnly());
        var afterMidnight = new CourseService(
                courses, assignees, businesses, orgUnits, areas, users, generation, audits, JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2027-03-31T15:00:00Z"), ZoneOffset.UTC), templateChanges
        );
        var created = afterMidnight.create(user(UserRoleType.ADMIN), request(List.of()));
        assertTrue(created.course().isReadOnly());
        // UTC는 아직 3/31이지만 한국 날짜는 4/1이므로 기존 과정도 읽기 전용
        var course = new Course(business, orgUnit, request(List.of()));
        ReflectionTestUtils.setField(course, "id", 21L);
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        when(assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of());
        assertTrue(afterMidnight.detail(user(UserRoleType.ADMIN), "21").course().isReadOnly());
        var tomorrow = new CreateCourseRequest(
                "1", "C2", "2", "과정", LocalDate.of(2027, 1, 31),
                LocalDate.of(2027, 4, 1), null, List.of()
        );
        assertFalse(service.create(user(UserRoleType.ADMIN), tomorrow).course().isReadOnly());
    }

    // 보관 상세는 관리자에게 현재 배정과 보관 시각을 제공하고 날짜와 무관하게 읽기 전용이다.
    @Test
    void readsArchivedDetailWithoutEnablingChanges() {
        var course = new Course(business, orgUnit, request(List.of()));
        ReflectionTestUtils.setField(course, "id", 21L);
        var archivedAt = Instant.parse("2027-01-01T00:00:00Z");
        course.archive(archivedAt);
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        var result = service.detail(user(UserRoleType.ADMIN), "21").course();
        assertEquals(archivedAt, result.archivedAt());
        assertTrue(result.isReadOnly());
        assertEquals(course.getVersion(), result.version());
        clearInvocations(courses);
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                () -> service.detail(user(UserRoleType.LEADER), "21")).getErrorCode());
        verifyNoInteractions(courses);
    }

    // 공통 신규 과정 요청 생성
    private static CreateCourseRequest request(List<CourseAssignees> assignments) {
        return new CreateCourseRequest("1", "C1", "2", "과정",
                LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), 30, assignments);
    }

    // 시험용 활성 세션 사용자 생성
    private static AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("1", "admin@example.com", "사용자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }

    // 공통 오류 코드 검증
    private static void assertCode(ErrorCode code, Runnable action) {
        assertEquals(code, assertThrows(BusinessException.class, action::run).getErrorCode());
    }

    // 검증 오류가 요청 필드 경로를 유지하는지 검사
    private static void assertField(String field, Runnable action) {
        var exception = assertThrows(BusinessException.class, action::run);
        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());
        assertEquals(field, exception.getFieldErrors().getFirst().field());
    }
}
