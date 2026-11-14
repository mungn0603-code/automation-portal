package com.team1.portal.domain.user;

import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.dto.UpdateUserSettingsRequest;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.service.UserSettingsService;
import com.team1.portal.global.exception.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class UserSettingsPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private UserSettingsService service;

    @Autowired
    private AuthUserService auth;

    @Autowired
    private UserRepository users;

    @Autowired
    private Clock clock;

    // 조직·권한·활성 변경과 역할만의 버전 증가를 검증하고 기존 배정·완료 이력을 보존한다.
    @Test
    void preservesAssignmentsAndHistoryAcrossSettingsChanges() {
        String key = "settings-" + UUID.randomUUID();
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        var business = new Business(key, 0, true);
        var org = new OrgUnit(key, 0, true, false);
        var destination = new OrgUnit(key + "2", 1, true, false);
        var area = new Area(key, key, 0, true, true);
        for (var entity : List.of(business, org, destination, area)) {
            em.persist(entity);
        }
        var actor = new User(key + "admin@example.com", "관리자", UserStatus.ACTIVE, null);
        var target = new User(key + "user@example.com", "담당자", UserStatus.ACTIVE, org);
        em.persist(actor);
        em.persist(target);
        em.persist(new UserRole(actor, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.persist(new UserRole(target, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, null));
        em.persist(new UserArea(target, area));
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                org.getId().toString(), key, today, today.plusDays(5), 10, List.of()));
        em.persist(course);
        var assignment = new CourseAssignee(course, area, target);
        em.persist(assignment);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), key, "업무", null,
                ReferenceType.COURSE_START, 0, null, null, null, null, null, true, 0, List.of(), List.of()));
        em.persist(template);
        var task = new Task(course, template, 0, null, 0, new DeadlineResult(today, today, Set.of(), 0, List.of()));
        task.complete();
        em.persist(task);
        var completion = new TaskAction(task.getId(), target.getId(), UserRoleType.ASSIGNEE,
                new CompleteTaskRequest(0L, UUID.randomUUID(), "기존 완료 메모"), "{}", clock.instant());
        em.persist(completion);
        em.flush();
        em.clear();
        var current = auth.currentUser(actor.getId()).user();
        long baselineAdmins = users.countActiveAdministrators();
        var promotion = new UpdateUserSettingsRequest(0L, UserStatus.ACTIVE, destination.getId().toString(),
                List.of(area.getId().toString()), List.of(new ApproveUserRequest.Role(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var promoted = service.update(current, target.getId().toString(), promotion);
        assertEquals(1, promoted.user().version());
        assertEquals(baselineAdmins + 1, users.countActiveAdministrators());
        var same = service.update(current, target.getId().toString(), new UpdateUserSettingsRequest(
                1L, promotion.status(), promotion.orgUnitId(), promotion.areaIds(), promotion.roles()));
        assertEquals(1, same.user().version());
        var viewerRoles = List.of(new ApproveUserRequest.Role(UserRoleType.VIEWER, RoleScopeType.ORG_UNIT,
                null, ViewerTargetRole.LEADER, null));
        var changed = service.update(current, target.getId().toString(), new UpdateUserSettingsRequest(
                1L, UserStatus.ACTIVE, destination.getId().toString(), List.of(), viewerRoles));
        assertEquals(2, changed.user().version());
        assertEquals(baselineAdmins, users.countActiveAdministrators());
        var disabled = service.update(current, target.getId().toString(), new UpdateUserSettingsRequest(
                2L, UserStatus.INACTIVE, destination.getId().toString(), List.of(), viewerRoles));
        assertEquals(3, disabled.user().version());
        em.flush();
        em.clear();
        assertNotNull(em.find(CourseAssignee.class, assignment.getId()));
        assertEquals("DONE", em.find(Task.class, task.getId()).getStatus());
        var saved = em.find(TaskAction.class, completion.getId());
        assertEquals(target.getId(), saved.getActorId());
        assertEquals("기존 완료 메모", saved.getMemo());
        assertEquals(3L, em.createQuery("""
                select count(a) from AuditLog a where a.targetType = 'USER' and a.targetId = :id
                  and a.action = 'USER_SETTINGS_UPDATE'
                """, Long.class).setParameter("id", target.getId()).getSingleResult());
        var error = assertThrows(BusinessException.class, () -> auth.currentUser(target.getId()));
        assertEquals(ErrorCode.ACCOUNT_INACTIVE, error.getErrorCode());
    }

    // 요청 전에 읽은 관리자 계정이 캐시에 남아 있어도 잠금 후 비활성 상태를 다시 확인한다.
    @Test
    void refreshesCachedActorBeforeChangingTarget() {
        String key = "stale-actor-" + UUID.randomUUID();
        var actor = new User(key + "admin@example.com", "관리자", UserStatus.ACTIVE, null);
        var target = new User(key + "target@example.com", "대상", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.persist(target);
        em.persist(new UserRole(actor, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.persist(new UserRole(target, UserRoleType.VIEWER, RoleScopeType.ALL, null, null, ViewerTargetRole.LEADER));
        em.flush();
        var cached = auth.currentUser(actor.getId()).user();
        em.createNativeQuery("update users set status = 'INACTIVE', version = version + 1 where id = :id")
                .setParameter("id", actor.getId()).executeUpdate();
        assertEquals(UserStatus.ACTIVE, actor.getStatus());
        var request = new UpdateUserSettingsRequest(0L, UserStatus.INACTIVE, null, List.of(), List.of(
                new ApproveUserRequest.Role(UserRoleType.VIEWER, RoleScopeType.ALL, null, ViewerTargetRole.LEADER, null)));
        var error = assertThrows(BusinessException.class,
                () -> service.update(cached, target.getId().toString(), request));
        assertEquals(ErrorCode.ACCOUNT_INACTIVE, error.getErrorCode());
        assertEquals(UserStatus.ACTIVE, target.getStatus());
    }

}
