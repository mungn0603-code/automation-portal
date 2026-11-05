package com.team1.portal.domain.course;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.repository.TaskActionReadRepository;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

// 별도 PostgreSQL 시험 DB의 접속 환경변수를 설정한 경우에만 실제 저장·롤백 검증
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "COURSE_DB_TESTS", matches = "true")
class CoursePersistenceTest {
    @Autowired
    private CourseService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TaskReadService taskReads;

    @Autowired
    private TaskActionReadRepository actionReads;

    @MockitoSpyBean
    private TaskGenerationService generation;

    private long businessId;
    private long orgUnitId;
    private long areaId;
    private long userId;
    private String key;

    // 기존 데이터와 구분되는 시험용 사업·조직·영역·공동 담당 후보·템플릿 준비
    @BeforeEach
    void prepareReferences() {
        key = "course-test-" + UUID.randomUUID();
        businessId = jdbc.queryForObject("INSERT INTO businesses(name) VALUES (?) RETURNING id", Long.class, key);
        orgUnitId = jdbc.queryForObject("INSERT INTO org_units(name) VALUES (?) RETURNING id", Long.class, key);
        areaId = jdbc.queryForObject("INSERT INTO areas(code, name) VALUES (?, ?) RETURNING id", Long.class, key, key);
        userId = jdbc.queryForObject("""
                INSERT INTO users(org_unit_id, email, name, status, created_at, updated_at)
                VALUES (?, ?, '시험 담당자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, orgUnitId, key + "@example.com");
        jdbc.update("INSERT INTO user_areas(user_id, area_id) VALUES (?, ?)", userId, areaId);
        jdbc.update("""
                INSERT INTO user_roles(user_id, role, scope_type, org_unit_id, created_at)
                VALUES (?, 'ASSIGNEE', 'ORG_UNIT', ?, now())
                """, userId, orgUnitId);
        jdbc.update("""
                INSERT INTO task_templates(business_id, area_id, template_key, title, reference_type,
                    default_offset_days, created_at, updated_at)
                VALUES (?, ?, 'T1', '시험 업무', 'COURSE_START', 0, now(), now())
                """, businessId, areaId);
    }

    // 이 시험에서 만든 데이터만 자식부터 삭제하며 기존 데이터는 유지
    @AfterEach
    void removeTestData() {
        jdbc.update(
                "DELETE FROM course_assignees WHERE course_id IN (SELECT id FROM courses WHERE business_id = ?)",
                businessId
        );
        jdbc.update("""
                DELETE FROM task_action_logs WHERE task_id IN (SELECT id FROM tasks WHERE business_id = ?)
                """, businessId);
        jdbc.update("DELETE FROM tasks WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM courses WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM task_templates WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM user_areas WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
        jdbc.update("DELETE FROM areas WHERE id = ?", areaId);
        jdbc.update("DELETE FROM org_units WHERE id = ?", orgUnitId);
        jdbc.update("DELETE FROM businesses WHERE id = ?", businessId);
    }

    // 실제 DB에 과정·배정·업무와 JSONB 보정 상세가 함께 커밋되는지 검사
    @Test
    void commitsCourseAssignmentAndSnapshotTogether() {
        var result = service.create(admin(), request());
        long courseId = Long.parseLong(result.course().id());
        assertEquals(1, result.generatedTaskCount());
        assertEquals(1, count("courses"));
        assertEquals(1, count("tasks"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM course_assignees WHERE course_id = ?", Integer.class, courseId
        ));
        assertEquals("2027-01-31", jdbc.queryForObject(
                "SELECT deadline_adjustment->>'rawDueDate' FROM tasks WHERE course_id = ?", String.class, courseId));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT template_version FROM tasks WHERE course_id = ?", Long.class, courseId
        ));
        assertEquals(
                List.of(Long.toString(userId)),
                service.detail(admin(), result.course().id()).course().assignees().getFirst().userIds()
        );
    }

    // 업무 INSERT·flush까지 성공한 뒤 예외를 내도 과정·배정·업무 모두 롤백
    @Test
    void rollsBackAllRowsAfterTaskFlushFailure() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("업무 저장 후 실패 시험");
        }).when(generation).generate(any());
        assertThrows(IllegalStateException.class, () -> service.create(admin(), request()));
        assertEquals(0, count("courses"));
        assertEquals(0, count("tasks"));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM course_assignees WHERE user_id = ?
                """, Integer.class, userId));
    }

    // 실제 EXISTS 후보 조회에서 비활성 사용자·조직 불일치·역할·영역 누락을 제외
    @Test
    void rejectsCandidatesOutsideActualDatabaseConditions() {
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", userId);
        assertRejectedCandidate();
        jdbc.update("UPDATE users SET status = 'ACTIVE', org_unit_id = NULL WHERE id = ?", userId);
        assertRejectedCandidate();
        jdbc.update("UPDATE users SET org_unit_id = ? WHERE id = ?", orgUnitId, userId);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", userId);
        assertRejectedCandidate();
        jdbc.update("""
                INSERT INTO user_roles(user_id, role, scope_type, org_unit_id, created_at)
                VALUES (?, 'ASSIGNEE', 'ORG_UNIT', ?, now())
                """, userId, orgUnitId);
        jdbc.update("DELETE FROM user_areas WHERE user_id = ?", userId);
        assertRejectedCandidate();
        assertEquals(0, count("courses"));
    }

    // 실제 DB에서 권한·건수·페이지·상시 null 마지막 정렬을 함께 검사
    @Test
    void taskPagesFilterPermissionsBeforeCounting() {
        jdbc.update("""
                INSERT INTO task_templates(business_id, area_id, template_key, title, reference_type,
                    created_at, updated_at)
                VALUES (?, ?, 'ALWAYS', '상시', 'ALWAYS', now(), now())
                """, businessId, areaId);
        for (int i = 0; i < 3; i++) {
            var input = request();
            service.create(admin(), new CreateCourseRequest(
                    input.businessId(), key + "-" + i, input.orgUnitId(), input.name(),
                    input.startDate(), input.endDate(), null, input.assignees()
            ));
        }
        var first = taskReads.list(admin(), taskQuery(0));
        assertEquals(6, first.totalElements());
        assertEquals(6, first.totalPages());
        assertNotNull(first.items().getFirst().dueDate());
        assertNull(taskReads.list(admin(), taskQuery(3)).items().getFirst().dueDate());
        var otherOrg = new AuthResponse.OrgUnitInfo("999999999", "다른 조직");
        var outside = new AuthResponse.UserInfo("999999999", "other@example.com", "다른 담당자",
                UserStatus.ACTIVE, otherOrg, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, otherOrg
                )));
        assertEquals(0, taskReads.list(outside, taskQuery(0)).totalElements());
    }

    // 실제 완료 이력은 현재 배정과 독립적이며 취소 이력으로 무효화되는지 검사
    @Test
    void actualActorQueryExcludesCancelledCompletion() {
        var created = service.create(admin(), request());
        long courseId = Long.parseLong(created.course().id());
        long taskId = jdbc.queryForObject("SELECT id FROM tasks WHERE course_id = ?", Long.class, courseId);
        long completionId = jdbc.queryForObject("""
                INSERT INTO task_action_logs(task_id, actor_id, actor_role, action, task_snapshot, created_at)
                VALUES (?, ?, 'ASSIGNEE', 'COMPLETE', '{}'::jsonb, now()) RETURNING id
                """, Long.class, taskId, userId);
        jdbc.update("UPDATE tasks SET status = 'DONE' WHERE id = ?", taskId);
        jdbc.update("DELETE FROM course_assignees WHERE course_id = ?", courseId);
        var result = taskReads.detail(admin(), Long.toString(taskId)).task();
        assertTrue(result.assignees().isEmpty());
        assertEquals(Long.toString(userId), result.completedBy().id());
        assertEquals(Long.toString(completionId), result.completionActionLogId());
        jdbc.update("""
                INSERT INTO task_action_logs(task_id, actor_id, actor_role, action,
                    target_action_log_id, created_at)
                VALUES (?, ?, 'ADMIN', 'CANCEL_COMPLETION', ?, now())
                """, taskId, userId, completionId);
        jdbc.update("UPDATE tasks SET status = 'TODO' WHERE id = ?", taskId);
        assertTrue(actionReads.findCurrentActions(List.of(taskId)).isEmpty());
        assertNull(taskReads.detail(admin(), Long.toString(taskId)).task().completedBy());
    }

    // T040: 마지막 월 주기 업무를 실제 DB에 생성하고 종료일 뒤 마감을 그대로 저장
    // 2027-01-31 ~ 2027-03-31 과정, "월 주기 종료일 + 7일" 템플릿 - 마지막 주기 할 일 생성, 마감 2027-04-07
    @Test
    void T040_persistsMonthlyDeadlineAfterCourseEnd() {
        jdbc.update("""
                INSERT INTO task_templates(business_id, area_id, template_key, title, reference_type,
                    default_offset_days, created_at, updated_at)
                VALUES (?, ?, 'MONTH', '월 업무', 'MONTH_END', 7, now(), now())
                """, businessId, areaId);
        var created = service.create(admin(), request());
        long courseId = Long.parseLong(created.course().id());
        assertEquals(3, created.generatedTaskCount());
        assertEquals(LocalDate.of(2027, 4, 7), jdbc.queryForObject("""
                SELECT due_date FROM tasks
                WHERE course_id = ? AND reference_type_snapshot = 'MONTH_END' AND occurrence_no = 2
                """, LocalDate.class, courseId));
        assertEquals(LocalDate.of(2027, 3, 1), jdbc.queryForObject("""
                SELECT period_start FROM tasks
                WHERE course_id = ? AND reference_type_snapshot = 'MONTH_END' AND occurrence_no = 2
                """, LocalDate.class, courseId));
    }

    // 전체 범위·한 건 페이지로 DB 건수와 정렬을 검사할 조건 생성
    private TaskQuery taskQuery(int page) {
        return new TaskQuery(Long.toString(businessId), "all", null, null, null, null, null, page, 1);
    }

    // 후보 탈락의 실제 오류 코드·필드 확인
    private void assertRejectedCandidate() {
        var exception = assertThrows(BusinessException.class, () -> service.create(admin(), request()));
        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());
        assertEquals("assignees[0].userIds", exception.getFieldErrors().getFirst().field());
    }

    // 고정된 테이블명으로 시험 사업의 행 수 검사
    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE business_id = ?", Integer.class, businessId);
    }

    // 시험 데이터의 ID로 신규 등록 요청 생성
    private CreateCourseRequest request() {
        return new CreateCourseRequest(
                Long.toString(businessId), key, Long.toString(orgUnitId), "시험 과정",
                LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), null,
                List.of(new CourseAssignees(Long.toString(areaId), List.of(Long.toString(userId))))
        );
    }

    // 관리자 권한 검사에 사용할 활성 세션 정보
    private static AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }
}
