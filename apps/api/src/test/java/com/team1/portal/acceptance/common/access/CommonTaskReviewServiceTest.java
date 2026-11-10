package com.team1.portal.acceptance.common.access;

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

class CommonTaskReviewServiceTest {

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

    // P01(확인 거부 부분)·P02·T045: 담당자·열람 전용·조회만 가능한 다른 영역 리더는 확인할 수 없음
    // 조직 단위 1 리더가 조직 단위 2 과정의 요약, 할 일, 확인 API 호출 - 거부 (전체 공개 조직 단위가 아니면)
    @Test
    void P01_P02_T045_rejectsReadOnlyAndOutOfScopeRoles() {
        for (var role : List.of(
                role(UserRoleType.ASSIGNEE, null, "1", null),
                role(UserRoleType.VIEWER, null, "1", null),
                role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "9", null),
                role(UserRoleType.LEADER, LeaderType.AREA, "1", "9"))) {
            assertCode(ErrorCode.ACCESS_DENIED, user(role), request);
        }
        verify(actions, never()).saveAndFlush(any());
        assertEquals("DONE", task.getStatus());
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
