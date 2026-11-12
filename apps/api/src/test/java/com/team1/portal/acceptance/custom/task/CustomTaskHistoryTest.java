package com.team1.portal.acceptance.custom.task;

import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.service.TaskListPersistenceSupport;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class CustomTaskHistoryTest extends TaskListPersistenceSupport {

    // T005(DB 저장 시각 부분): 실제 JPA 저장·수정 시각을 Clock으로 고정하고 생성 시각은 수정 후에도 유지
    // 모든 날짜·시각을 KST로 처리 (서버가 UTC여도 마감일이 하루 밀리지 않음) - 마감일이 기준일 + 오프셋과 일치
    @Test
    void T005_auditingUsesClockForCreationAndUpdate() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        // 지연 로딩 프록시가 아닌 실제 엔티티를 변경해야 Hibernate가 수정 사항을 감지
        var course = org.hibernate.Hibernate.unproxy(task.getCourse(), Course.class);
        assertEquals(FIXED_TIME, course.getCreatedAt());
        assertEquals(FIXED_TIME, course.getUpdatedAt());
        assertEquals(FIXED_TIME, task.getCreatedAt());
        assertEquals(FIXED_TIME, task.getUpdatedAt());
        assertEquals(FIXED_TIME, task.getTemplate().getCreatedAt());
        assertEquals(FIXED_TIME, task.getTemplate().getUpdatedAt());
        var assignments = entityManager.createQuery(
                        "select a from CourseAssignee a where a.course.id = :courseId", CourseAssignee.class)
                .setParameter("courseId", course.getId()).getResultList();
        assertEquals(2, assignments.size());
        assertTrue(assignments.stream().allMatch(value -> FIXED_TIME.equals(value.getCreatedAt())));
        var storedUser = entityManager.find(User.class, actor.getId());
        var storedRole = persist(new UserRole(storedUser, UserRoleType.LEADER,
                RoleScopeType.ORG_UNIT, entityManager.find(OrgUnit.class, ownOrg.getId()),
                LeaderType.AREA, null, entityManager.find(Area.class, ownArea.getId())));
        entityManager.flush();
        assertEquals(FIXED_TIME, storedUser.getCreatedAt());
        assertEquals(FIXED_TIME, storedUser.getUpdatedAt());
        assertEquals(FIXED_TIME, storedRole.getCreatedAt());
        Instant changedAt = FIXED_TIME.plusSeconds(60);
        when(clock.instant()).thenReturn(changedAt);
        ReflectionTestUtils.setField(course, "capacity", 12);
        storedUser.applySeedData("이름 변경", UserStatus.ACTIVE, storedUser.getOrgUnit());
        entityManager.flush();
        entityManager.clear();
        var reloaded = entityManager.find(Course.class, course.getId());
        assertEquals(FIXED_TIME, reloaded.getCreatedAt());
        assertEquals(12, reloaded.getCapacity());
        assertEquals(changedAt, reloaded.getUpdatedAt());
        var reloadedUser = entityManager.find(User.class, actor.getId());
        assertEquals(FIXED_TIME, reloadedUser.getCreatedAt());
        assertEquals(changedAt, reloadedUser.getUpdatedAt());
        assertEquals(FIXED_TIME, entityManager.find(UserRole.class, storedRole.getId()).getCreatedAt());
    }

    // T014(원본 보존·이력 조회 부분): 같은 시각의 취소·원본 이력을 ID 역순으로 나누고 다른 업무 이력은 제외
    // 담당자가 완료 → 리더가 완료 취소 → 담당자가 다시 완료 - 기록이 3건 쌓이고 삭제되는 기록 없음
    @Test
    void T014_historyPaginatesCancelledOriginalsAndKeepsActorRole() {
        var task = normalTasks.getFirst();
        var request = new CompleteTaskRequest(0L, UUID.randomUUID(), "완료");
        var first = actions.saveAndFlush(new TaskAction(
                task.getId(), actor.getId(), UserRoleType.ASSIGNEE, request, "{}", FIXED_TIME));
        // 기존 시드와 같은 취소 기록 구조를 만들며 원본 완료 이력은 삭제하지 않음
        var cancelledId = ((Number) entityManager.createNativeQuery("""
                INSERT INTO task_action_logs
                    (task_id, actor_id, actor_role, action, target_action_log_id, memo, created_at)
                VALUES (:taskId, :actorId, 'ADMIN', 'CANCEL_COMPLETION', :targetId, '취소', :createdAt)
                RETURNING id
                """, Long.class)
                .setParameter("taskId", task.getId()).setParameter("actorId", actor.getId())
                .setParameter("targetId", first.getId()).setParameter("createdAt", FIXED_TIME)
                .getSingleResult()).longValue();
        var latest = actions.saveAndFlush(new TaskAction(
                task.getId(), actor.getId(), UserRoleType.LEADER,
                new CompleteTaskRequest(1L, UUID.randomUUID(), null),
                "{}", FIXED_TIME));
        actions.saveAndFlush(new TaskAction(
                normalTasks.get(1).getId(), actor.getId(), UserRoleType.ADMIN,
                new CompleteTaskRequest(0L, UUID.randomUUID(), null),
                "{}", FIXED_TIME));
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var page = service.history(admin, task.getId().toString(),
                new TaskActionQuery(0, 2));
        assertEquals(3, page.totalElements());
        assertEquals(2, page.totalPages());
        assertEquals(List.of(latest.getId().toString(), Long.toString(cancelledId)),
                page.items().stream().map(TaskActionResponse.ActionInfo::id).toList());
        assertEquals(UserRoleType.LEADER, page.items().getFirst().actor().role());
        assertEquals(UserRoleType.ADMIN, page.items().get(1).actor().role());
        assertEquals(first.getId().toString(), page.items().get(1).targetActionLogId());
        assertEquals("취소", page.items().get(1).memo());
        assertNull(page.items().get(1).causedByActionLogId());
        var older = service.history(admin, task.getId().toString(),
                new TaskActionQuery(1, 2));
        assertEquals(first.getId().toString(), older.items().getFirst().id());
        assertEquals(actor.getName(), older.items().getFirst().actor().name());
        assertTrue(service.history(admin, task.getId().toString(),
                new TaskActionQuery(2, 2)).items().isEmpty());
        assertTrue(service.history(admin, normalTasks.get(2).getId().toString(),
                new TaskActionQuery(null, null)).items().isEmpty());
    }

    // T032: 확인만 취소하면 원래 완료·마감이 유지되며 후속 리더 완료 취소도 가능
    // 관리자가 리더의 확인을 취소 - 성공, 취소 기록 남음, 원래 기록 유지
    @Test
    void T032_cancellingReviewKeepsCompletionAndDeadline() {
        var reviewed = prepareReviewedTask();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var taskId = reviewed.id();
        var changedCourse = org.hibernate.Hibernate.unproxy(
                entityManager.find(Task.class, Long.valueOf(taskId)).getCourse(), Course.class);
        ReflectionTestUtils.setField(changedCourse, "startDate", LocalDate.of(2020, 1, 6));
        entityManager.flush();
        entityManager.clear();
        assertEquals(LocalDate.of(2020, 1, 6), entityManager.find(Course.class, changedCourse.getId()).getStartDate());
        var result = cancellation.cancelReview(admin, taskId, new CancelTaskRequest(
                reviewed.version(), UUID.randomUUID(), reviewed.reviewActionLogId(), "확인 취소")).task();
        assertEquals("DONE", result.status());
        assertEquals(reviewed.dueDate(), result.dueDate());
        assertEquals(reviewed.completedBy(), result.completedBy());
        assertEquals(reviewed.completionActionLogId(), result.completionActionLogId());
        assertNull(result.reviewedBy());
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        var undone = cancellation.cancelCompletion(leader, taskId,
                new CancelTaskRequest(
                        result.version(), UUID.randomUUID(), result.completionActionLogId(), null)).task();
        assertEquals("TODO", undone.status());
        assertEquals(LocalDate.of(2020, 1, 6), undone.rawDueDate());
    }
}
