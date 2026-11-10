package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskActionRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.task.service.TaskReviewService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomTaskReviewServiceTest {

    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskActionRepository actions = mock(TaskActionRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final Instant now = Instant.parse("2027-04-01T00:00:00Z");
    private final TaskReviewService service = new TaskReviewService(
            tasks, courses, actions, new TaskReadPolicy(), reads, Clock.fixed(now, ZoneOffset.UTC)
    );
    private final ReviewTaskRequest request = new ReviewTaskRequest(1L, UUID.randomUUID(), " 확인 ");
    private Task task;
    private Course course;
    private OrgUnit org;

    // 종료일이 지나도 확인할 수 있는 DONE 업무와 현재 버전 준비
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        org = new OrgUnit("조직", 0, true, false);
        var area = new Area("A", "영역", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        course = new Course(business, org, new CreateCourseRequest(
                "1", "C1", "1", "과정", LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of()));
        ReflectionTestUtils.setField(course, "id", 10L);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "2", "T1", "확인 업무", null, ReferenceType.COURSE_START, 0, null, null,
                null, null, null, true, 0, List.of(), List.of()));
        task = new Task(course, template, 0, null, 0, null);
        ReflectionTestUtils.setField(task, "id", 20L);
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "version", 1L);
        when(tasks.findCourseId(20L)).thenReturn(Optional.of(10L));
        when(courses.findLockedById(10L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(20L)).thenReturn(Optional.of(task));
        when(reads.detail(any(), eq("20"))).thenReturn(new TaskResponse(null));
    }

    // T016: 미완료·이미 확인·확인 불필요·오래된 버전·상시·보관·대체 업무는 변경 없음
    // 확인이 필요 없는 할 일에 리더 확인 요청 - 확인 처리 불가 또는 표시 안 함
    @Test
    void T016_rejectsInvalidStateAndVersion() {
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        for (String status : List.of("TODO", "REVIEWED")) {
            ReflectionTestUtils.setField(task, "status", status);
            assertCode(ErrorCode.CONFLICT, admin, request);
        }
        ReflectionTestUtils.setField(task, "status", "DONE");
        assertCode(ErrorCode.CONFLICT, admin, new ReviewTaskRequest(0L, UUID.randomUUID(), null));
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", false);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.ALWAYS);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.COURSE_START);
        ReflectionTestUtils.setField(task, "superseded", true);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "superseded", false);
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertCode(ErrorCode.CONFLICT, admin, request);
        assertEquals("DONE", task.getStatus());
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
    }

    // T023(승인 상태 검사 부분): 비로그인·비활성·승인 대기·ID 오류·없는 업무는 상태 변경 전에 거부
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_rejectsInvalidAccountAndTaskIds() {
        assertCode(ErrorCode.UNAUTHENTICATED, null, request);
        for (var state : List.of(UserStatus.PENDING, UserStatus.INACTIVE)) {
            var user = new AuthResponse.UserInfo("3", "a@example.com", "사용자", state, null, List.of(), List.of());
            assertCode(state == UserStatus.PENDING ? ErrorCode.APPROVAL_REQUIRED : ErrorCode.ACCOUNT_INACTIVE,
                    user, request);
        }
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        for (String id : List.of("bad", "0", "9223372036854775808")) {
            assertEquals(ErrorCode.VALIDATION_ERROR,
                    assertThrows(BusinessException.class, () -> service.review(admin, id, request)).getErrorCode());
        }
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.review(admin, "99", request)).getErrorCode());
    }

    // 현재 활성 사용자와 담당 영역을 가진 세션 응답 생성
    private AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("3", "a@example.com", "처리자", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "조직"),
                List.of(new AuthResponse.AreaInfo("9", "다른 담당 영역")), List.of(roles));
    }

    // 조직·영역 리더의 지정 범위를 사용자 담당 영역과 독립 구성
    private AuthResponse.RoleInfo role(UserRoleType type, LeaderType leaderType, String orgId, String areaId) {
        return new AuthResponse.RoleInfo(type, type == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                leaderType, type == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null,
                orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "조직"),
                areaId == null ? null : new AuthResponse.AreaInfo(areaId, "지정 영역"));
    }

    // 확인 요청에서 발생한 공통 오류 코드를 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user, ReviewTaskRequest request) {
        assertEquals(code, assertThrows(BusinessException.class,
                () -> service.review(user, "20", request)).getErrorCode());
    }
}
