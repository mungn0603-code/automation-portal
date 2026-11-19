package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.dto.UpdateAreaRequest;
import com.team1.portal.domain.organization.service.AreaManagementService;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TaskListPersistenceTest extends TaskListPersistenceSupport {
    @Autowired
    private AreaManagementService areaSettings;

    @Autowired
    private TagRepository tags;

    // S05/F04: 당시 태그로 필터링해도 권한·보관 제외·건수·페이지와 저장 이름을 유지한다.
    @Test
    void filtersStoredTagsWithinPermissionsAndPreservesPageCounts() {
        var tag = tags.create(business.getId(), "등록 이름").orElseThrow();
        var extra = tags.create(business.getId(), "추가").orElseThrow();
        long tagId = Long.parseLong(tag.id());
        for (int index : List.of(0, 2, 3)) {
            entityManager.find(Task.class, normalTasks.get(index).getId())
                    .getTagNamesSnapshot().put(tagId, "당시 이름");
        }
        for (var excluded : excludedTasks) {
            entityManager.find(Task.class, excluded.getId()).getTagNamesSnapshot().put(tagId, "당시 이름");
        }
        var completed = entityManager.find(Task.class, normalTasks.getFirst().getId());
        completed.getTagNamesSnapshot().put(Long.parseLong(extra.id()), "추가");
        completed.complete();
        var otherBusiness = persist(new Business("태그 격리 " + UUID.randomUUID(), 0, true));
        var foreign = tags.create(otherBusiness.getId(), "다른 사업").orElseThrow();
        entityManager.flush();
        entityManager.clear();
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var first = service.list(assignee, tagQuery(tag.id(), 0, null));
        var second = service.list(assignee, tagQuery(tag.id(), 1, null));
        assertEquals(2, first.totalElements());
        assertEquals(2, first.totalPages());
        assertEquals(normalTasks.getFirst().getId().toString(), first.items().getFirst().id());
        assertEquals(normalTasks.get(2).getId().toString(), second.items().getFirst().id());
        assertEquals(List.of(new TaskResponse.TagInfo(tag.id(), "당시 이름"),
                new TaskResponse.TagInfo(extra.id(), "추가")), first.items().getFirst().tags());
        assertEquals(first.items().getFirst().tags(),
                service.detail(assignee, normalTasks.getFirst().getId().toString()).task().tags());
        var doneOnly = service.list(assignee, tagQuery(tag.id(), 0, "DONE"));
        assertEquals(1, doneOnly.totalElements());
        assertEquals(normalTasks.getFirst().getId().toString(), doneOnly.items().getFirst().id());
        assertTrue(service.list(assignee, tagQuery(foreign.id(), 0, null)).items().isEmpty());
        assertTrue(service.list(assignee, tagQuery(Long.toString(Long.MAX_VALUE), 0, null)).items().isEmpty());
    }

    // 태그·상태와 작은 페이지를 조합해 실제 데이터 조회와 count 쿼리를 함께 검증한다.
    private TaskQuery tagQuery(String tagId, int page, String status) {
        return new TaskQuery(business.getId().toString(), "all", null, null, null, null, status, page, 1, tagId);
    }

    // 완료 이력은 유지하고 확인 상태·처리자·버전을 저장하며 재전송은 이력을 추가하지 않음
    @Test
    void reviewPersistsAlongsideCompletionAndReplaysWithoutDuplicates() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        entityManager.flush();
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var done = completion.complete(assignee, task.getId().toString(),
                new CompleteTaskRequest(task.getVersion(), UUID.randomUUID(), "완료")).task();
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        var request = new ReviewTaskRequest(done.version(), UUID.randomUUID(), " 확인 ");
        var result = review.review(leader, task.getId().toString(), request).task();
        assertEquals("REVIEWED", result.status());
        assertEquals(done.version() + 1, result.version());
        assertEquals(done.completedBy(), result.completedBy());
        assertEquals(done.completionActionLogId(), result.completionActionLogId());
        assertEquals(leader.id(), result.reviewedBy().id());
        assertEquals(FIXED_TIME, result.reviewedAt());
        var saved = actions.findByRequestId(request.requestId()).orElseThrow();
        assertEquals("REVIEW", saved.getAction());
        assertEquals(Long.valueOf(leader.id()), saved.getActorId());
        assertEquals(UserRoleType.LEADER, saved.getActorRole());
        assertNull(saved.getTaskSnapshot());
        assertEquals("확인", saved.getMemo());
        assertEquals(done.version(), saved.getRequestVersion());
        assertEquals(result, review.review(leader, task.getId().toString(), request).task());
        var history = service.history(leader, task.getId().toString(), new TaskActionQuery(0, 20));
        assertEquals(2, history.totalElements());
        assertEquals(List.of("REVIEW", "COMPLETE"), history.items().stream()
                .map(TaskActionResponse.ActionInfo::action).toList());
        entityManager.clear();
        assertEquals("REVIEWED", entityManager.find(Task.class, task.getId()).getStatus());
    }

    // 완료 원본의 취소 권한만 있어도 연결 확인 권한이 없으면 DB 상태·버전·이력 유지
    @Test
    void leaderCannotCancelReviewedCompletionInDatabase() {
        var reviewed = prepareReviewedTask();
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                () -> cancellation.cancelCompletion(leader, reviewed.id(),
                        new CancelTaskRequest(
                                reviewed.version(), UUID.randomUUID(), reviewed.completionActionLogId(), null))).getErrorCode());
        entityManager.clear();
        var unchanged = entityManager.find(Task.class, Long.valueOf(reviewed.id()));
        assertEquals("REVIEWED", unchanged.getStatus());
        assertEquals(reviewed.version(), unchanged.getVersion());
        assertEquals(2, service.history(leader, reviewed.id(), new TaskActionQuery(0, 20)).totalElements());
    }

    // 옛 3회차의 실제 기간이 새 2회차로 남으면 같은 업무 ID로 취소하고 번호만 갱신
    @Test
    void cancellationFindsPeriodAfterMonthlyNumberChanges() {
        var done = createCompletedMonthlyTask();
        var old = entityManager.find(Task.class, Long.valueOf(done.id()));
        var course = org.hibernate.Hibernate.unproxy(old.getCourse(), Course.class);
        ReflectionTestUtils.setField(course, "startDate", LocalDate.of(2020, 2, 1));
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        entityManager.flush();
        entityManager.clear();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var result = cancellation.cancelCompletion(admin, done.id(), new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), null)).task();
        assertEquals(done.id(), result.id());
        assertEquals("TODO", result.status());
        assertEquals(2, result.occurrenceNo());
        assertEquals(LocalDate.of(2020, 3, 1), result.periodStart());
        assertEquals(LocalDate.of(2020, 3, 31), result.periodEnd());
        assertFalse(result.isReadOnly());
        assertNull(result.supersededByTaskId());
    }

    // 새 기간의 미완료 업무가 있으면 부분 유일 제약과 충돌하지 않고 원본을 연결
    @Test
    void cancellationLinksExistingTodoForNewMonthlyPeriod() {
        assertMonthlySiblingPreserved(false);
    }

    // 새 기간의 업무가 이미 완료여도 그 완료·버전·스냅샷까지 취소하지 않음
    @Test
    void cancellationPreservesCompletedTaskForNewMonthlyPeriod() {
        assertMonthlySiblingPreserved(true);
    }

    // mine은 실제 배정과 조회 권한의 교집합이며 공동 담당이 목록·건수를 중복시키지 않음
    @Test
    void mineIntersectsAssignmentsWithoutDuplicateRows() {
        assertScope(user(role(UserRoleType.ASSIGNEE, null, null, ownOrg)), "mine", List.of(0, 2));
        assertScope(user(role(UserRoleType.LEADER, LeaderType.AREA, null, ownOrg)),
                "mine", List.of(0, 2, 6, 8));
        assertScope(user(role(UserRoleType.ADMIN, null, null, null)), "mine", List.of(0, 2, 6, 8));
    }

    // 담당 영역이 늘어나도 리더 지정 영역 밖의 타 조직 업무는 목록·상세 모두 차단
    @Test
    void additionalUserAreasDoNotExpandLeaderScope() {
        var otherArea = normalTasks.get(1).getArea();
        var managedActor = entityManager.find(User.class, actor.getId());
        var managedOrg = entityManager.find(OrgUnit.class, ownOrg.getId());
        var managedArea = entityManager.find(Area.class, ownArea.getId());
        persist(new UserArea(managedActor, entityManager.find(Area.class, otherArea.getId())));
        persist(new UserRole(managedActor, UserRoleType.ASSIGNEE,
                RoleScopeType.ORG_UNIT, managedOrg, null, null));
        persist(new UserRole(managedActor, UserRoleType.LEADER,
                RoleScopeType.ORG_UNIT, managedOrg, LeaderType.AREA, null, managedArea));
        entityManager.flush();
        entityManager.clear();
        var expanded = authUsers.currentUser(actor.getId()).user();
        assertEquals(List.of(otherArea.getId().toString()),
                expanded.areas().stream().map(AuthResponse.AreaInfo::id).toList());
        assertEquals(ownArea.getId().toString(), expanded.roles().stream()
                .filter(value -> value.leaderType() == LeaderType.AREA).findFirst().orElseThrow().area().id());
        assertScope(expanded, "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
    }

    // 관리 API의 타 영역 보기 변경은 같은 배정 과정 조회만 바꾸고 완료 권한을 확대하지 않는다.
    @Test
    void crossAreaSettingBelongsToViewingAssignee() {
        var actorEntity = entityManager.find(User.class, actor.getId());
        var ownOrgEntity = entityManager.find(OrgUnit.class, ownOrg.getId());
        var ownAreaEntity = entityManager.find(Area.class, ownArea.getId());
        var adminEntity = persist(new User("area-admin-" + UUID.randomUUID() + "@example.com", "영역 관리자", UserStatus.ACTIVE, null));
        persist(new UserRole(adminEntity, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        entityManager.flush();
        var admin = authUsers.currentUser(adminEntity.getId()).user();
        areaSettings.update(admin, ownAreaEntity.getId().toString(),
                new UpdateAreaRequest(
                        ownAreaEntity.getVersion(), ownAreaEntity.getName(), 0, true, true));
        var targetArea = entityManager.find(Area.class, normalTasks.get(1).getArea().getId());
        areaSettings.update(admin, targetArea.getId().toString(),
                new UpdateAreaRequest(
                        targetArea.getVersion(), targetArea.getName(), 1, true, false));
        persist(new UserArea(actorEntity, ownAreaEntity));
        persist(new UserRole(actorEntity, UserRoleType.ASSIGNEE,
                RoleScopeType.ORG_UNIT, ownOrgEntity, null, null));
        var unassignedCourse = course(ownOrgEntity, UUID.randomUUID().toString());
        normalTasks.add(task(unassignedCourse, targetArea, "미배정 과정", ReferenceType.COURSE_START));
        entityManager.flush();
        entityManager.clear();
        var assignee = authUsers.currentUser(actor.getId()).user();
        assertTrue(assignee.areas().getFirst().allowCrossAreaView());
        assertScope(assignee, "all", List.of(0, 1, 2));
        assertScope(assignee, "mine", List.of(0, 2));
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                () -> completion.complete(assignee, normalTasks.get(1).getId().toString(),
                        new CompleteTaskRequest(normalTasks.get(1).getVersion(), UUID.randomUUID(), null))).getErrorCode());
        var current = entityManager.find(Area.class, ownArea.getId());
        areaSettings.update(admin, current.getId().toString(),
                new UpdateAreaRequest(
                        current.getVersion(), current.getName(), current.getSortOrder(), true, false));
        var target = entityManager.find(Area.class, targetArea.getId());
        areaSettings.update(admin, target.getId().toString(),
                new UpdateAreaRequest(
                        target.getVersion(), target.getName(), target.getSortOrder(), true, true));
        entityManager.flush();
        entityManager.clear();
        var restricted = authUsers.currentUser(actor.getId()).user();
        assertFalse(restricted.areas().getFirst().allowCrossAreaView());
        assertScope(restricted, "all", List.of(0, 2));
    }

    // 소속 영역 개수가 비정상이어도 목록·상세에서 배정 영역만 허용
    @Test
    void invalidAreaCountRestrictsBothListAndDetail() {
        var original = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        for (List<AuthResponse.AreaInfo> areas : List.of(
                List.<AuthResponse.AreaInfo>of(),
                List.of(new AuthResponse.AreaInfo(ownArea.getId().toString(), "허용 영역", true),
                        new AuthResponse.AreaInfo("999999", "다른 영역", false)))) {
            var current = new AuthResponse.UserInfo(original.id(), original.email(), original.name(),
                    original.status(), original.orgUnit(), areas, original.roles());
            assertScope(current, "all", List.of(0, 2));
            assertScope(current, "mine", List.of(0, 2));
        }
    }

    // 보관·대체 업무는 관리자 상세에서 허용해도 기본 목록에서는 제외
    @Test
    void listExclusionsRemainSeparateFromDetailAuthorization() {
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var page = service.list(admin, query("all", 0, 100));
        assertEquals(9, page.totalElements());
        for (var task : excludedTasks) {
            String id = task.getId().toString();
            assertEquals(id, service.detail(admin, id).task().id());
            assertTrue(page.items().stream().noneMatch(value -> value.id().equals(id)));
        }
    }

    // 완료 취소는 현재 시작일·태그를 반영하고 완료 당시 JSON은 보존한다.
    @Test
    void recalculatesStartBasedDeadlineOnCompletionCancellation() {
        var original = tags.create(business.getId(), "완료 당시").orElseThrow();
        entityManager.find(Task.class, normalTasks.getFirst().getId()).getTagNamesSnapshot()
                .put(Long.valueOf(original.id()), original.name());
        var done = prepareReviewedTask();
        var json = JsonMapper.builder().build();
        var originalSnapshot = json.readTree(actions.findById(Long.valueOf(done.completionActionLogId()))
                .orElseThrow().getTaskSnapshot());
        var current = tags.create(business.getId(), "취소 시점").orElseThrow();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        var course = org.hibernate.Hibernate.unproxy(task.getCourse(), Course.class);
        task.getTemplate().getTags().addAll(
                tags.findForBusiness(business.getId(), List.of(Long.valueOf(current.id())))
        );
        ReflectionTestUtils.setField(course, "startDate", LocalDate.of(2020, 1, 6));
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        entityManager.flush();
        entityManager.clear();
        var result = cancellation.cancelCompletion(admin, task.getId().toString(), new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), "완료 취소")).task();
        assertEquals(LocalDate.of(2020, 1, 6), result.rawDueDate());
        assertEquals(List.of(new TaskResponse.TagInfo(current.id(), current.name())), result.tags());
        assertEquals(List.of(new TaskResponse.TagInfo(original.id(), original.name())), done.tags());
        assertEquals(originalSnapshot, json.readTree(actions.findById(Long.valueOf(done.completionActionLogId()))
                .orElseThrow().getTaskSnapshot()));
    }

}
