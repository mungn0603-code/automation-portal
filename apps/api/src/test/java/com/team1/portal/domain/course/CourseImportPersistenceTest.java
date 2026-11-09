package com.team1.portal.domain.course;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.dto.CancelCourseImportRequest;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.global.exception.BusinessException;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.repository.CourseImportRowRepository;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseImportPersistenceTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private CourseImportJobRepository jobs;

    @Autowired
    private CourseImportRowRepository rows;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private CourseImportService imports;

    private Business business;
    private User actor;
    private final Instant createdAt = Instant.parse("2026-11-09T01:00:00Z");

    // 시험마다 독립된 참조만 만들고 트랜잭션 롤백으로 운영 원본과 격리
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("CSV 저장 " + key, 0, true);
        actor = new User(key + "@example.com", "가져오기 관리자", UserStatus.ACTIVE, null);
        entityManager.persist(business);
        entityManager.persist(actor);
        entityManager.flush();
    }

    // 실제 파서·판정·서비스를 거친 미리보기는 재조회해도 같고 과정·배정·업무는 늘지 않음
    @Test
    void uploadServicePersistsReadablePreviewWithoutApplyingCourses() {
        var org = new OrgUnit("CSV 조직 " + UUID.randomUUID(), 0, true, false);
        entityManager.persist(org);
        entityManager.flush();
        long courseCount = count("courses");
        long taskCount = count("tasks");
        long assignmentCount = count("course_assignees");
        var admin = admin();
        String csv = "external_key,business,name,start_date,end_date,org_unit\n"
                + "CSV-" + UUID.randomUUID() + "," + business.getName() + ",미리보기 과정,2027-01-01,2027-03-31,"
                + org.getName() + "\n";
        var response = imports.upload(admin, business.getId().toString(), "true",
                new MockMultipartFile("file", "courses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
        entityManager.flush();
        entityManager.clear();

        String id = response.job().id();
        var storedJob = jobs.findById(Long.parseLong(id)).orElseThrow();
        var snapshot = mapper.readValue(storedJob.getValidationSnapshot(),
                com.team1.portal.domain.course.service.CourseImportSnapshotService.Snapshot.class);
        assertEquals(2, snapshot.schemaVersion());
        assertEquals(business.getId(), snapshot.businessId());
        assertEquals(CourseImportRow.Disposition.ADDED, snapshot.targets().getFirst().disposition());
        assertTrue(snapshot.tasks().isEmpty());
        assertTrue(snapshot.activeTemplates().isEmpty());
        var revalidated = imports.revalidate(storedJob);
        assertEquals(CourseImportRow.Disposition.ADDED, revalidated.rows().getFirst().disposition());
        assertEquals(CourseImportJob.Status.PREVIEW, storedJob.getStatus());
        var saved = imports.detail(admin, id);
        assertEquals(response, saved);
        assertEquals(1, saved.job().summary().addedCount());
        assertTrue(saved.job().canApply());
        var page = imports.rows(admin, id, 0, 20);
        assertEquals(1, page.totalElements());
        assertEquals(CourseImportRow.Disposition.ADDED, page.items().getFirst().disposition());
        assertNull(page.items().getFirst().courseId());
        assertEquals(courseCount, count("courses"));
        assertEquals(taskCount, count("tasks"));
        assertEquals(assignmentCount, count("course_assignees"));
    }

    // 행 오류는 저장하되 형식 오류 파일은 작업을 만들지 않음
    @Test
    void uploadServiceStoresRowErrorsButRejectsMalformedFile() {
        var admin = admin();
        String csv = "external_key,business,name,start_date,end_date,org_unit\n"
                + "C-error," + business.getName() + ",,2027-02-30,2027-03-31,없는 조직\n";
        var result = imports.upload(admin, business.getId().toString(), "true",
                new MockMultipartFile("file", "errors.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
        entityManager.flush();
        assertFalse(result.job().canApply());
        assertEquals(1, result.job().summary().errorRowCount());
        assertTrue(imports.rows(admin, result.job().id(), 0, 20).items().getFirst().errors().size() >= 3);
        long jobCount = count("course_import_jobs");
        assertThrows(BusinessException.class, () -> imports.upload(admin, business.getId().toString(), "true",
                new MockMultipartFile("file", "broken.csv", "text/csv", "broken".getBytes(StandardCharsets.UTF_8))));
        assertEquals(jobCount, count("course_import_jobs"));
    }

    // 취소는 DB 버전·취소자·시각만 변경하고 미리보기 행·과정·배정·업무는 보존
    @Test
    void cancellationPersistsNewVersionAndKeepsPreviewRows() {
        var summary = new CourseImportResponse.Summary(1, 1, 0, 0, 0, 0, 0);
        var job = jobs.saveAndFlush(new CourseImportJob(business, actor, "courses.csv",
                mapper.writeValueAsString(summary), "{}", "[]", List.of(), createdAt));
        rows.saveAndFlush(row(job, 2, "C-1", CourseImportRow.Disposition.ADDED));
        String input = rows.findByJob_IdOrderByRowNumberAsc(job.getId(), PageRequest.of(0, 20))
                .getContent().getFirst().getNormalizedInput();
        long courseCount = count("courses");
        long assignmentCount = count("course_assignees");
        long taskCount = count("tasks");
        var response = imports.cancel(admin(), job.getId().toString(), new CancelCourseImportRequest(0L));
        assertEquals(1, response.job().version());
        assertFalse(response.job().canApply());
        entityManager.clear();

        var saved = jobs.findById(job.getId()).orElseThrow();
        assertEquals(CourseImportJob.Status.CANCELLED, saved.getStatus());
        assertEquals(actor.getId(), saved.getCancelledBy().getId());
        assertNotNull(saved.getCancelledAt());
        assertEquals(response, imports.detail(admin(), saved.getId().toString()));
        var savedRows = rows.findByJob_IdOrderByRowNumberAsc(saved.getId(), PageRequest.of(0, 20));
        assertEquals(1, savedRows.getTotalElements());
        assertEquals(input, savedRows.getContent().getFirst().getNormalizedInput());
        assertEquals(courseCount, count("courses"));
        assertEquals(assignmentCount, count("course_assignees"));
        assertEquals(taskCount, count("tasks"));
    }

    // 실제 저장된 업로드 관리자 ID를 인증 응답 형태로 전달
    private AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // JSONB 원형·오류 행과 작업별 페이지를 보존하며 실제 과정·업무는 추가하지 않음
    @Test
    void previewPersistsSnapshotsAndPagesWithoutChangingCoursesOrTasks() {
        long coursesBefore = count("courses");
        long tasksBefore = count("tasks");
        var job = jobs.saveAndFlush(preview());
        var other = jobs.saveAndFlush(preview());
        rows.saveAndFlush(row(job, 5, "C-2", CourseImportRow.Disposition.CHANGED));
        rows.saveAndFlush(row(job, 2, "x".repeat(101), CourseImportRow.Disposition.ERROR));
        rows.saveAndFlush(row(other, 2, "C-OTHER", CourseImportRow.Disposition.ADDED));
        entityManager.clear();

        var saved = jobs.findById(job.getId()).orElseThrow();
        assertEquals(mapper.readTree(job.getSummary()), mapper.readTree(saved.getSummary()));
        assertEquals(mapper.readTree(job.getValidationSnapshot()), mapper.readTree(saved.getValidationSnapshot()));
        assertEquals(mapper.readTree(job.getMissingCourses()), mapper.readTree(saved.getMissingCourses()));
        assertEquals(List.of("warning-1"), saved.getRequiredWarningKeys());
        assertEquals(createdAt, saved.getCreatedAt());
        assertEquals(CourseImportJob.Status.PREVIEW, saved.getStatus());
        assertEquals(0, saved.getVersion());

        var firstPage = rows.findByJob_IdOrderByRowNumberAsc(job.getId(), PageRequest.of(0, 1));
        assertEquals(2, firstPage.getTotalElements());
        assertEquals(2, firstPage.getTotalPages());
        var first = firstPage.getContent().getFirst();
        assertEquals(2, first.getRowNumber());
        assertEquals("x".repeat(101), first.getExternalKey());
        assertEquals(CourseImportRow.Disposition.ERROR, first.getDisposition());
        assertEquals("예시 과정", mapper.readTree(first.getNormalizedInput()).get("name").asString());
        assertTrue(mapper.readTree(first.getPreviewResult()).get("errors").isArray());
        assertEquals(5, rows.findByJob_IdOrderByRowNumberAsc(job.getId(), PageRequest.of(1, 1))
                .getContent().getFirst().getRowNumber());
        assertTrue(rows.findByJob_IdOrderByRowNumberAsc(job.getId(), PageRequest.of(2, 1)).isEmpty());
        assertEquals(coursesBefore, count("courses"));
        assertEquals(tasksBefore, count("tasks"));
    }

    // T021(저장 기반 부분): 누락 과정 안내를 보존하고 미리보기 저장·취소로 기존 과정을 삭제하지 않음
    // 이전 파일에 있던 과정이 이번 파일에 없음 - 과정을 지우지 않고 미리보기에 '이번 파일에 없음' 표시 (과정별 삭제는 별도 기능)
    @Test
    void T021_missingCourseSnapshotSurvivesPreviewCancellationWithoutDeletingCourse() {
        var org = new OrgUnit("누락 과정 조직 " + UUID.randomUUID(), 0, true, false);
        entityManager.persist(org);
        var course = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), "CSV-MISSING-" + UUID.randomUUID(), org.getId().toString(),
                "이번 파일에 없는 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()
        ));
        entityManager.persist(course);
        entityManager.flush();
        long courseVersion = course.getVersion();
        String missing = mapper.writeValueAsString(List.of(Map.of(
                "id", course.getId().toString(), "externalKey", course.getExternalKey(), "name", course.getName()
        )));
        var job = jobs.saveAndFlush(new CourseImportJob(
                business, actor, "courses.csv", "{\"totalRowCount\":1,\"missingCourseCount\":1}",
                "{}", missing, List.of(), createdAt
        ));
        entityManager.clear();

        var saved = jobs.findLockedById(job.getId()).orElseThrow();
        var storedMissing = mapper.readTree(saved.getMissingCourses()).get(0);
        assertEquals(course.getId().toString(), storedMissing.get("id").asString());
        assertEquals(course.getExternalKey(), storedMissing.get("externalKey").asString());
        assertEquals(course.getName(), storedMissing.get("name").asString());
        saved.cancel(0, actor, createdAt.plusSeconds(10));
        entityManager.flush();
        entityManager.clear();

        var cancelled = jobs.findById(job.getId()).orElseThrow();
        assertEquals(CourseImportJob.Status.CANCELLED, cancelled.getStatus());
        assertEquals(mapper.readTree(missing), mapper.readTree(cancelled.getMissingCourses()));
        assertEquals(actor.getId(), cancelled.getCancelledBy().getId());
        assertEquals(1, cancelled.getVersion());
        var retained = entityManager.find(Course.class, course.getId());
        assertNotNull(retained);
        assertNull(retained.getDeletedAt());
        assertEquals(courseVersion, retained.getVersion());
        assertEquals(course.getStartDate(), retained.getStartDate());
        assertEquals(course.getEndDate(), retained.getEndDate());
    }

    // T022(작업 메타데이터 보존 부분): 파일명·실제 처리자·시각·결과를 보존하며 AuditLog/API는 후속 검증
    // 가져오기 적용 - AuditLog 1건(파일명, 처리자, 시각, 건수) + 바뀐 과정별 변경 내용 저장
    @Test
    void T022_appliedJobKeepsMetadataAndReplayRequestAfterVersionIncrement() {
        var job = jobs.saveAndFlush(preview());
        entityManager.clear();
        var locked = jobs.findLockedById(job.getId()).orElseThrow();
        locked.apply(0, List.of("warning-1"), actor, createdAt.plusSeconds(10), "{\"addedCount\":1}");
        entityManager.flush();
        entityManager.clear();

        var saved = jobs.findById(job.getId()).orElseThrow();
        assertEquals(1, saved.getVersion());
        assertTrue(saved.matchesApplication(0, List.of("warning-1")));
        assertFalse(saved.matchesApplication(1, List.of("warning-1")));
        assertEquals(actor.getId(), saved.getAppliedBy().getId());
        assertEquals(actor.getId(), saved.getCreatedBy().getId());
        assertEquals("courses.csv", saved.getFileName());
        assertEquals(createdAt, saved.getCreatedAt());
        assertEquals(createdAt.plusSeconds(10), saved.getAppliedAt());
        assertEquals(1, mapper.readTree(saved.getResult()).get("addedCount").asInt());
        assertEquals(List.of("warning-1"), saved.getConfirmedWarningKeys());
        assertEquals(mapper.readTree(job.getSummary()), mapper.readTree(saved.getSummary()));
    }

    // 작업 ID·레코드 번호의 DB 제약이 같은 CSV 행의 중복 저장을 거부
    @Test
    void databaseRejectsDuplicateRecordNumbersWithinJob() {
        var job = jobs.saveAndFlush(preview());
        rows.saveAndFlush(row(job, 2, "C-1", CourseImportRow.Disposition.ADDED));
        assertThrows(DataIntegrityViolationException.class,
                () -> rows.saveAndFlush(row(job, 2, "C-2", CourseImportRow.Disposition.ADDED)));
    }

    // JSON 문법이 맞아도 객체가 아닌 미리보기 요약은 DB에서 거부
    @Test
    void databaseRejectsNonObjectPreviewSummary() {
        var invalid = new CourseImportJob(
                business, actor, "courses.csv", "[]", "{}", "[]", List.of(), createdAt
        );

        assertThrows(DataIntegrityViolationException.class, () -> jobs.saveAndFlush(invalid));
    }

    // DB의 최신 version을 놓친 상태 갱신은 JPA 낙관적 잠금으로 거부
    @Test
    void staleManagedJobCannotOverwriteNewerVersion() {
        var job = jobs.saveAndFlush(preview());
        entityManager.createNativeQuery("update course_import_jobs set version = version + 1 where id = :id")
                .setParameter("id", job.getId()).executeUpdate();
        job.cancel(0, actor, createdAt.plusSeconds(10));

        assertThrows(OptimisticLockException.class, entityManager::flush);
    }

    // 이 시험용 미리보기 요약·참조 버전·누락 과정·경고를 준비
    private CourseImportJob preview() {
        return new CourseImportJob(
                business, actor, "courses.csv", "{\"totalRowCount\":2}",
                "{\"courseVersions\":{\"21\":3}}", "[{\"id\":\"22\",\"name\":\"누락 과정\"}]",
                List.of("warning-1"), createdAt
        );
    }

    // 원본 입력과 오류·경고를 갖는 행 스냅샷을 해당 작업에 연결
    private CourseImportRow row(
            CourseImportJob job, // 행을 저장할 작업
            int number, // 원본 레코드 번호
            String key, // 정상 또는 길이가 초과된 외부 키
            CourseImportRow.Disposition disposition // 미리보기 행 구분
    ) {
        String previewResult = disposition == CourseImportRow.Disposition.ERROR
                ? "{\"errors\":[{\"field\":\"external_key\",\"message\":\"외부 키 길이 초과\"}],\"warnings\":[]}"
                : "{\"errors\":[],\"warnings\":[]}";
        return new CourseImportRow(job, number, key, disposition,
                "{\"name\":\"예시 과정\"}", previewResult);
    }

    // 검증 코드가 지정한 실제 테이블의 저장 건수만 조회
    private long count(String table) {
        return ((Number) entityManager.createNativeQuery("select count(*) from " + table).getSingleResult()).longValue();
    }
}
