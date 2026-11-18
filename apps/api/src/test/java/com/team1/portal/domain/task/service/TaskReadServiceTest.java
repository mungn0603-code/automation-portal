package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskActionReadRepository.CurrentAction;
import com.team1.portal.domain.task.repository.TaskActionReadRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskReadServiceTest {
    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final TaskActionReadRepository actions = mock(TaskActionReadRepository.class);
    private final TaskReadService service = new TaskReadService(
            tasks, assignments, businesses, actions, new TaskReadPolicy(), documents
    );
    private Course course;
    private Area area;
    private Task task;

    // 저장된 업무 스냅샷과 현재 공동 담당자 준비
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        var org = new OrgUnit("조직", 0, true, false);
        area = new Area("A", "영역", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(org, "id", 2L);
        ReflectionTestUtils.setField(area, "id", 3L);
        course = new Course(business, org, new CreateCourseRequest(
                "1", "C1", "2", "과정", LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), null, List.of()
        ));
        ReflectionTestUtils.setField(course, "id", 21L);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "3", "T1", "저장한 제목", "준비", ReferenceType.COURSE_START, 0, null, null,
                "수행자 설명", null, null, true, 0, List.of(), List.of()
        ));
        task = new Task(course, template, 0, null, 0,
                new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of()));
        ReflectionTestUtils.setField(task, "id", 101L);
        ReflectionTestUtils.setField(template, "title", "나중에 바뀐 템플릿 제목");
        when(tasks.findById(101L)).thenReturn(Optional.of(task));
        var inactive = new User("old@example.com", "현재 담당", UserStatus.INACTIVE, org);
        ReflectionTestUtils.setField(inactive, "id", 4L);
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, area, inactive)));
        when(actions.findCurrentActions(List.of(101L))).thenReturn(List.of());
    }

    // 연결 이력의 ID는 유지하되 현재 접근할 수 없는 문서 제목은 반환하지 않는다.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void hidesLinkedDocumentTitleWhenCurrentAccessIsUnavailable(boolean available) {
        task.getDocumentIds().add(7L);
        when(documents.visibleTitles(1L, List.of(7L), false))
                .thenReturn(available ? java.util.Map.of(7L, "공개 문서") : java.util.Map.of());
        var linked = service.detail(admin(), "101").task().documents().getFirst();
        assertEquals("7", linked.id());
        assertEquals(available, linked.available());
        assertEquals(available ? "공개 문서" : null, linked.title());
        verify(documents).visibleTitles(1L, List.of(7L), false);
    }

    // 현재 담당자와 실제 완료·확인 처리자를 구분하고 저장한 업무·보정 결과 반환
    @Test
    void distinguishesCurrentAssigneesFromActualActors() {
        task.getTagNamesSnapshot().put(7L, "당시 태그");
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        var time = Instant.parse("2027-03-01T00:00:00Z");
        when(actions.findCurrentActions(List.of(101L))).thenReturn(List.of(
                new CurrentAction(202L, 101L, "REVIEW", 6L, "확인자", time.plusSeconds(1)),
                new CurrentAction(201L, 101L, "COMPLETE", 5L, "실제 완료자", time)
        ));
        var result = service.detail(admin(), "101").task();
        assertEquals(List.of(new TaskResponse.TagInfo("7", "당시 태그")), result.tags());
        assertEquals("4", result.assignees().getFirst().id());
        assertEquals(UserStatus.INACTIVE, result.assignees().getFirst().status());
        assertEquals("5", result.completedBy().id());
        assertEquals("6", result.reviewedBy().id());
        assertEquals("201", result.completionActionLogId());
        assertEquals(time, result.completedAt());
        assertEquals("저장한 제목", result.title());
        assertEquals(LocalDate.of(2027, 1, 31), result.rawDueDate());
        assertEquals(LocalDate.of(2027, 1, 29), result.dueDate());
        assertEquals(2, result.shiftedDays());
        assertFalse(result.isReadOnly());
        assertFalse(result.isMyArea());
        assertEquals("2", result.orgUnitId());
        assertEquals("조직", result.orgUnitName());
        assertFalse(result.orgUnitClosed());
        assertTrue(result.canReviewInArea());
        assertFalse(result.canReview());
        var json = JsonMapper.builder().build().valueToTree(result);
        assertEquals("2", json.get("orgUnitId").asString());
        assertTrue(json.get("canReviewInArea").asBoolean());
        assertFalse(json.get("canReview").asBoolean());
    }

    // 과정 종료일과 업무 마감일이 지났어도 할 일 처리는 날짜만으로 제한하지 않음
    @Test
    void elapsedDatesDoNotMakeTaskReadOnly() {
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2020, 3, 31));
        ReflectionTestUtils.setField(task, "dueDate", LocalDate.of(2020, 4, 7));
        ReflectionTestUtils.setField(task, "status", "DONE");
        var result = service.detail(admin(), "101").task();
        assertFalse(result.isReadOnly());
        assertTrue(result.canReview());
    }

    // 보관 과정과 대체된 업무는 날짜와 관계없이 기존 변경 제한 유지
    @Test
    void archiveAndSupersessionRemainReadOnly() {
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2020-04-08T00:00:00Z"));
        ReflectionTestUtils.setField(task, "status", "DONE");
        var archived = service.detail(admin(), "101").task();
        assertTrue(archived.isReadOnly());
        assertFalse(archived.canReview());
        assertTrue(archived.canReviewInArea());
        ReflectionTestUtils.setField(task, "status", "TODO");
        ReflectionTestUtils.setField(course, "deletedAt", null);
        ReflectionTestUtils.setField(task, "superseded", true);
        assertTrue(service.detail(admin(), "101").task().isReadOnly());
    }

    // 미처리 업무의 담당자를 완료 처리자로 반환하지 않음
    @Test
    void todoDoesNotInventCompletedActor() {
        var result = service.detail(admin(), "101").task();
        assertNull(result.completedBy());
        assertNull(result.reviewedBy());
        assertNull(result.completionActionLogId());
        assertEquals(2, result.shiftDetails().size());
        assertTrue(result.canReviewInArea());
        assertFalse(result.canReview());
    }

    // 확인 범위·현재 실행 가능 여부·업무 자체의 변경 제한을 서로 구분한다.
    @ParameterizedTest
    @CsvSource({"AREA_SAME,true,true,true", "AREA_OTHER,true,false,false", "ORG,true,true,true",
            "ORG,false,true,false", "VIEWER,true,false,false", "ASSIGNEE,true,false,false"})
    void distinguishesReviewScopeFromTaskState(
            String kind, // 비교할 실제 역할 범위
            boolean requiresReview, // 생성 당시 확인 필요 여부
            boolean inScope, // 확인 범위에 포함되는지
            boolean canReview // 현재 DONE 상태에서 실제 확인 가능한지
    ) {
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", requiresReview);
        var org = new AuthResponse.OrgUnitInfo("2", "조직");
        AuthResponse.RoleInfo role;
        if (kind.startsWith("AREA")) {
            var leaderArea = new AuthResponse.AreaInfo("AREA_SAME".equals(kind) ? "3" : "9", "지정 영역");
            role = new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.AREA, null, org, leaderArea);
        } else if ("ORG".equals(kind)) {
            role = new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.ORG_UNIT, null, org);
        } else if ("VIEWER".equals(kind)) {
            role = new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL,
                    null, ViewerTargetRole.LEADER, null);
        } else {
            role = new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, org);
            var assigned = new User("assigned@example.com", "현재 담당자", UserStatus.ACTIVE, course.getOrgUnit());
            ReflectionTestUtils.setField(assigned, "id", 1L);
            when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                    .thenReturn(List.of(new CourseAssignee(course, area, assigned)));
        }
        var current = new AuthResponse.UserInfo("1", "current@example.com", "현재 사용자", UserStatus.ACTIVE,
                org, List.of(new AuthResponse.AreaInfo("3", "영역")), List.of(role));
        var result = service.detail(current, "101").task();
        assertFalse(result.isReadOnly());
        assertEquals(inScope, result.canReviewInArea());
        assertEquals(canReview, result.canReview());
    }

    // 옛 데이터의 없는 보정 상세를 현재 휴일로 재구성하지 않음
    @Test
    void preservesUnknownLegacyAdjustmentAsNull() {
        ReflectionTestUtils.setField(task, "deadlineAdjustment", null);
        var result = service.detail(admin(), "101").task();
        assertNull(result.shiftReasons());
        assertNull(result.shiftDetails());
        assertEquals(2, result.shiftedDays());
    }

    // 빈 페이지에서 배정·처리자 추가 조회 생략
    @Test
    void emptyPageSkipsRelatedLookups() {
        when(businesses.existsById(1L)).thenReturn(true);
        when(tasks.findAll(
                org.mockito.ArgumentMatchers.<Specification<Task>>any(), any(Pageable.class)
        )).thenReturn(new PageImpl<>(List.of()));
        var result = service.list(admin(), query());
        assertTrue(result.items().isEmpty());
        assertEquals(0, result.totalElements());
        verifyNoInteractions(assignments, actions, documents);
    }

    // 같은 페이지의 배정·처리자를 일괄 조회
    @Test
    void listsSnapshotsUsingBatchedContext() {
        task.getTagNamesSnapshot().put(8L, "후속");
        task.getTagNamesSnapshot().put(7L, "정산");
        task.getDocumentIds().addAll(List.of(8L, 7L));
        when(documents.visibleTitles(1L, List.of(7L, 8L), false))
                .thenReturn(java.util.Map.of(7L, "공개 문서"));
        when(businesses.existsById(1L)).thenReturn(true);
        when(tasks.findAll(
                org.mockito.ArgumentMatchers.<Specification<Task>>any(), any(Pageable.class)
        )).thenReturn(new PageImpl<>(List.of(task)));
        var result = service.list(admin(), query());
        assertEquals("101", result.items().getFirst().id());
        assertEquals(List.of(new TaskResponse.TagInfo("7", "정산"), new TaskResponse.TagInfo("8", "후속")),
                result.items().getFirst().tags());
        assertFalse(result.items().getFirst().isReadOnly());
        assertEquals(List.of(
                new TaskResponse.DocumentInfo("7", "공개 문서", true),
                new TaskResponse.DocumentInfo("8", null, false)
        ), result.items().getFirst().documents());
        verify(documents).visibleTitles(1L, List.of(7L, 8L), false);
        verify(assignments).findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L));
        verify(actions).findCurrentActions(List.of(101L));
    }

    // 권한 밖 상세는 실제 처리 이력 조회 전에403으로 거부
    @Test
    void rejectsUnauthorizedDetailBeforeActorLookup() {
        var user = new AuthResponse.UserInfo("9", "other@example.com", "다른 담당", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("9", "다른 조직"), List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE,
                        RoleScopeType.ORG_UNIT, null, null, new AuthResponse.OrgUnitInfo("9", "다른 조직"))));
        var error = assertThrows(BusinessException.class, () -> service.detail(user, "101"));
        assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());
        verifyNoInteractions(actions);
    }

    // 없는 ID·잘못된 ID·비로그인을 서로 다른 공통 오류로 반환
    @Test
    void returnsCommonInputAndAuthenticationErrors() {
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.detail(admin(), "999")).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class, () -> service.detail(admin(), "9223372036854775808")).getErrorCode());
        assertEquals(ErrorCode.UNAUTHENTICATED,
                assertThrows(BusinessException.class, () -> service.detail(null, "101")).getErrorCode());
    }

    // 상세 권한을 통과한 업무만 이력 조회로 넘기고 내부 현재 처리자 조회는 생략
    @Test
    void historyUsesDetailPermissionWithoutLoadingCurrentActions() {
        var expected = new TaskActionResponse(List.of(), 2, 3, 0, 0);
        when(actions.findHistory(101L, 2, 3)).thenReturn(expected);
        assertSame(expected, service.history(admin(), "101",
                new TaskActionQuery(2, 3)));
        verify(actions).findHistory(101L, 2, 3);
        verify(actions, never()).findCurrentActions(any());
    }

    // 권한 밖·비로그인·없는 업무·잘못된 페이지는 이력 SQL 실행 전에 거부
    @Test
    void historyRejectsInvalidAccessAndInputBeforeQuery() {
        var query = new TaskActionQuery(null, null);
        var denied = new AuthResponse.UserInfo("9", "other@example.com", "다른 담당", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("9", "다른 조직"), List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT,
                        null, null, new AuthResponse.OrgUnitInfo("9", "다른 조직"))));
        assertEquals(ErrorCode.ACCESS_DENIED,
                assertThrows(BusinessException.class, () -> service.history(denied, "101", query)).getErrorCode());
        assertEquals(ErrorCode.UNAUTHENTICATED,
                assertThrows(BusinessException.class, () -> service.history(null, "101", query)).getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.history(admin(), "999", query)).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class, () -> service.history(admin(), "x", query)).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class, () -> service.history(admin(), "101",
                        new TaskActionQuery(Integer.MAX_VALUE, 100))).getErrorCode());
        verifyNoInteractions(actions);
    }

    // 기본 조회 조건 생성
    private static TaskQuery query() {
        return new TaskQuery("1", "all", null, null, null, null, null, 0, 20, null);
    }

    // 활성 관리자 세션 정보 생성
    private static AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }
}
