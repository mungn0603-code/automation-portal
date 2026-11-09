package com.team1.portal.domain.course;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.*;
import com.team1.portal.domain.course.entity.*;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseImportApplyPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseImportService imports;

    @Autowired
    private CourseService courses;

    @Autowired
    private CourseAssigneeRepository assignments;

    @Autowired
    private CourseImportJobRepository jobs;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit org;
    private OrgUnit destination;
    private Area area;
    private User admin;
    private User first;
    private User second;
    private User moved;
    private LocalDate start;

    // 독립된 사업·템플릿·후보만 사용하고 시험 종료 시 원본 데이터와 함께 섞이지 않게 롤백
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("CSV 적용 " + key, 0, true);
        org = new OrgUnit("CSV 원조직 " + key, 0, true, false);
        destination = new OrgUnit("CSV 새조직 " + key, 0, true, false);
        area = new Area("csv-" + key, "CSV 영역 " + key, 0, true, false);
        em.persist(business);
        em.persist(org);
        em.persist(destination);
        em.persist(area);
        admin = new User(key + "-admin@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(admin);
        first = candidate(key + "-first@example.com", org);
        second = candidate(key + "-second@example.com", org);
        moved = candidate(key + "-moved@example.com", destination);
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), "START", "시작 업무", "준비",
                ReferenceType.COURSE_START, 0, null, null, null, null, null, false, 0, List.of(), List.of())));
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), "ALWAYS", "상시 업무", null,
                ReferenceType.ALWAYS, null, null, null, null, null, null, false, 1, List.of(), List.of())));
        em.flush();
        start = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))).plusDays(3);
    }

    // 실제 신규 생성·버전·업무·감사를 확인하고 재전송해도 다시 생성하지 않음
    @Test
    void createsAndReplaysWithoutDuplicating() {
        String external = "CSV-" + UUID.randomUUID();
        var preview = upload(line(external, "신규", org, start, first.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(CourseImportJob.Status.APPLIED, result.job().status());
        assertEquals(1, result.job().version());
        assertEquals(1, result.job().result().get("addedCount").asInt());
        assertEquals(2, result.job().result().get("recalculation").get("createdTaskCount").asInt());
        long id = em.createQuery("select c.id from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", external).getSingleResult();
        assertEquals(2, tasks.findAllLockedByCourseId(id).size());
        assertEquals(1, assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id)).size());
        assertEquals(result, apply(preview));
        assertEquals(1, auditCount(Long.parseLong(preview.job().id()), "COURSE_IMPORT"));
    }

    // 배정만 바꾸면 기존 행·업무는 보존하고 부모 버전만 한 번 증가
    @Test
    void changesOnlyAssignmentAndKeepsExistingRows() {
        var course = existing("배정 원본");
        var kept = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).getFirst();
        var before = tasks.findAllLockedByCourseId(course.getId());
        var versions = before.stream().map(Task::getVersion).toList();
        var dates = before.stream().map(Task::getDueDate).toList();
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start,
                first.getEmail() + ";" + second.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(1, em.find(Course.class, course.getId()).getScheduleRevision());
        assertNotNull(em.find(CourseAssignee.class, kept.getId()));
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
        var after = tasks.findAllLockedByCourseId(course.getId());
        assertEquals(versions, after.stream().map(Task::getVersion).toList());
        assertEquals(dates, after.stream().map(Task::getDueDate).toList());
        assertEquals(0, auditCount(course.getId(), "COURSE"));
    }

    // 조직과 배정을 함께 바꿔도 일정·업무는 유지하고 버전은 중복 증가하지 않음
    @Test
    void movesOrganizationAndAssignmentTogether() {
        var course = existing("이동 원본");
        var preview = upload(line(course.getExternalKey(), "이동 완료", destination, start, moved.getEmail()));
        var result = apply(preview);
        em.clear();
        var saved = em.find(Course.class, course.getId());
        assertEquals(destination.getId(), saved.getOrgUnit().getId());
        assertEquals("이동 완료", saved.getName());
        assertEquals(1, saved.getVersion());
        assertEquals(1, saved.getScheduleRevision());
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(saved.getId()));
        assertEquals(List.of(moved.getId()), current.stream().map(value -> value.getUser().getId()).toList());
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
    }

    // 일정 변경은 현재 미완료를 재계산하고 완료 원형과 CSV 일정 이력을 보존
    @Test
    void recalculatesScheduleAndKeepsCompletion() {
        var course = existing("일정 원본");
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var oldDue = task.getDueDate();
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start.plusDays(5), first.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals("DONE", em.find(Task.class, task.getId()).getStatus());
        assertEquals(oldDue, em.find(Task.class, task.getId()).getDueDate());
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(2, em.find(Course.class, course.getId()).getScheduleRevision());
        assertEquals(1, auditCount(course.getId(), "COURSE"));
        assertEquals(1, result.job().result().get("recalculation").get("preservedCompletedTaskCount").asInt());
    }

    // 무변경 재입력은 과정·업무 버전을 보존하고 미리보기 후 완료는 적용을 거부
    @Test
    void preservesUnchangedAndRejectsStaleTaskState() {
        var course = existing("유지 원본");
        String line = line(course.getExternalKey(), course.getName(), org, start, first.getEmail());
        var preview = upload(line);
        assertEquals(1, apply(preview).job().result().get("unchangedCount").asInt());
        assertEquals(0, em.find(Course.class, course.getId()).getVersion());
        var stale = upload(line);
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        assertThrows(BusinessException.class, () -> apply(stale));
        assertEquals(CourseImportJob.Status.PREVIEW, jobs.findById(Long.parseLong(stale.job().id())).orElseThrow().getStatus());
    }

    // 실제 같은 조직·영역 ASSIGNEE 후보를 구성
    private User candidate(String email, OrgUnit organization) {
        var user = new User(email, email, UserStatus.ACTIVE, organization);
        em.persist(user);
        em.persist(new UserArea(user, area));
        em.persist(new UserRole(user, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, organization, null, null));
        return user;
    }

    // 기존 등록 서비스로 원래 과정·배정·업무를 생성
    private Course existing(String name) {
        var response = courses.create(user(), new CreateCourseRequest(business.getId().toString(),
                "CSV-" + UUID.randomUUID(), org.getId().toString(), name, start, start.plusDays(30), null,
                List.of(new CourseAssignees(area.getId().toString(), List.of(first.getId().toString())))));
        return em.find(Course.class, Long.parseLong(response.course().id()));
    }

    // 헤더의 영역 코드를 실제 독립 영역에 맞춰 CSV 업로드
    private CourseImportResponse upload(String line) {
        String csv = "external_key,business,name,start_date,end_date,org_unit,assignee_" + area.getCode() + "\n" + line + "\n";
        return imports.upload(user(), business.getId().toString(), "true", new MockMultipartFile(
                "file", "courses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
    }

    // 과정 전체 정규화 입력을 한 행으로 구성
    private String line(String key, String name, OrgUnit organization, LocalDate date, String emails) {
        return String.join(",", key, business.getName(), name, date.toString(), date.plusDays(30).toString(),
                organization.getName(), emails);
    }

    // 최초 version과 미리보기에서 요청한 모든 경고를 그대로 확인
    private CourseImportResponse apply(CourseImportResponse preview) {
        return imports.apply(user(), preview.job().id(), new ApplyCourseImportRequest(
                preview.job().version(), preview.job().requiredWarningKeys()));
    }

    // 현재 실제 관리자 사용자 정보를 인증 경계와 같은 형태로 전달
    private AuthResponse.UserInfo user() {
        return new AuthResponse.UserInfo(admin.getId().toString(), admin.getEmail(), admin.getName(),
                UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 다른 시험·대상의 감사 이력과 섞지 않고 대상별 실제 건수 확인
    private long auditCount(long id, String type) {
        return em.createQuery("select count(a) from AuditLog a where a.targetId = :id and a.targetType = :type", Long.class)
                .setParameter("id", id).setParameter("type", type).getSingleResult();
    }
}
