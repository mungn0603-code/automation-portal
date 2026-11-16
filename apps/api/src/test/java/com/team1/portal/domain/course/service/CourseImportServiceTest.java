package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CancelCourseImportRequest;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.repository.CourseImportRowRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CourseImportServiceTest {
    private final CourseImportPreviewService previews = mock(CourseImportPreviewService.class);
    private final CourseImportSnapshotService snapshots = mock(CourseImportSnapshotService.class);
    private final CourseImportJobRepository jobs = mock(CourseImportJobRepository.class);
    private final CourseImportRowRepository rows = mock(CourseImportRowRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final com.team1.portal.domain.course.repository.CourseRepository courses =
            mock(com.team1.portal.domain.course.repository.CourseRepository.class);
    private final com.team1.portal.domain.task.repository.TaskRepository tasks =
            mock(com.team1.portal.domain.task.repository.TaskRepository.class);
    private final CourseImportWriter writer = mock(CourseImportWriter.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-10T01:00:00Z");
    private final TemplateManagementLock templateChanges = mock(TemplateManagementLock.class);
    private final CourseImportService service = new CourseImportService(
            new CourseImportCsvReader(), previews, snapshots, jobs, rows, businesses, areas, users,
            mapper, Clock.fixed(now, ZoneOffset.UTC), courses, tasks, writer, templateChanges
    );
    private final Business business = new Business("사업 1", 0, true);
    private final User actor = new User("admin@example.com", "관리자", UserStatus.ACTIVE, null);
    private final AuthResponse.UserInfo admin = user("1", UserStatus.ACTIVE, UserRoleType.ADMIN);
    private static final String CSV = "external_key,business,name,start_date,end_date,org_unit\n"
            + "C-1,사업 1,과정,2027-01-01,2027-03-31,조직 1\n";

    // 저장소만 대체하고 파일 해석과 JSON 직렬화는 실제 구현 사용
    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(actor, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(users.findById(1L)).thenReturn(Optional.of(actor));
        when(jobs.saveAndFlush(any())).thenAnswer(invocation -> {
            CourseImportJob job = invocation.getArgument(0);
            ReflectionTestUtils.setField(job, "id", 51L);
            return job;
        });
        when(snapshots.capture(eq(business), anyList(), any())).thenAnswer(invocation -> {
            List<String> headers = invocation.getArgument(1);
            CourseImportPreviewService.Preview preview = invocation.getArgument(2);
            return new CourseImportSnapshotService.Snapshot(3, 1L, business.getName(), headers,
                    preview.rows().stream().map(row -> new CourseImportSnapshotService.Target(
                            row.rowNumber(), row.courseId(), row.courseVersion(), row.disposition())).toList(),
                    List.of(), List.of(), List.of(), List.of());
        });
        when(previews.preview(eq(business), any())).thenAnswer(invocation -> {
            CourseImportCsvReader.ParsedCsv csv = invocation.getArgument(1);
            var input = new CourseImportRowValidator().validate(csv, business.getName()).getFirst();
            var warning = new CourseImportPreviewService.Warning("2:length_type:LENGTH_TYPE_MISMATCH",
                    "LENGTH_TYPE_MISMATCH", "length_type", "서버 계산값 사용");
            var row = new CourseImportPreviewService.RowPreview(2, "C-1", CourseImportRow.Disposition.ADDED,
                    null, null, new CourseImportPreviewService.Input(input.source(), input.startDate(), input.endDate(),
                    null, input.lengthType(), 1L, Map.of()), List.of(), List.of(), List.of(warning));
            return new CourseImportPreviewService.Preview(List.of(row), List.of(
                    new CourseImportPreviewService.MissingCourse(9L, "C-missing", "누락 과정")));
        });
    }

    // 요약·원래 입력·공개 행 결과를 따로 저장하고 경고와 누락 안내도 보존
    @Test
    void storesSummaryInputsAndPublicRows() {
        var savedRow = new java.util.concurrent.atomic.AtomicReference<CourseImportRow>();
        doAnswer(invocation -> {
            Iterable<CourseImportRow> values = invocation.getArgument(0);
            savedRow.set(values.iterator().next());
            return List.of();
        }).when(rows).saveAll(any());
        var result = upload();
        var captured = ArgumentCaptor.forClass(CourseImportJob.class);
        verify(jobs).saveAndFlush(captured.capture());
        var job = captured.getValue();
        assertEquals("courses.csv", job.getFileName());
        assertEquals(now, job.getCreatedAt());
        assertEquals(3, mapper.readTree(job.getValidationSnapshot()).get("schemaVersion").asInt());
        assertEquals("ADDED", mapper.readTree(job.getValidationSnapshot())
                .get("targets").get(0).get("disposition").asString());
        assertEquals(1, result.job().summary().addedCount());
        assertEquals(1, result.job().summary().warningRowCount());
        assertEquals(1, result.job().summary().missingCourseCount());
        assertTrue(result.job().canApply());
        assertEquals(List.of("2:length_type:LENGTH_TYPE_MISMATCH"), result.job().requiredWarningKeys());
        var row = savedRow.get();
        assertSame(job, row.getJob());
        assertTrue(mapper.readTree(row.getNormalizedInput()).has("source"));
        assertFalse(mapper.readTree(row.getPreviewResult()).has("normalizedInput"));
        assertEquals("ADDED", mapper.readTree(row.getPreviewResult()).get("disposition").asString());
    }

    // 비관리자·비활성·승인 대기는 파일을 읽거나 저장소를 조회하기 전에 거부
    @Test
    void requiresActiveAdminForEveryOperation() {
        for (var user : List.of(user("1", UserStatus.ACTIVE, UserRoleType.LEADER),
                user("1", UserStatus.PENDING, UserRoleType.ADMIN), user("1", UserStatus.INACTIVE, UserRoleType.ADMIN))) {
            assertThrows(BusinessException.class, () -> service.upload(user, "1", "true", file()));
            assertThrows(BusinessException.class, () -> service.detail(user, "51"));
            assertThrows(BusinessException.class, () -> service.rows(user, "51", 0, 20));
            assertThrows(BusinessException.class, () -> service.missingCourses(user, "51", 0, 20));
        }
        assertEquals(ErrorCode.UNAUTHENTICATED,
                assertThrows(BusinessException.class, () -> service.detail(null, "51")).getErrorCode());
        verifyNoInteractions(jobs, rows, businesses, previews);
    }

    // dryRun 생략·false와 파일 누락·빈 파일·형식 오류는 작업 저장 없이 거부
    @Test
    void rejectsInvalidUploadWithoutSavingJob() {
        for (String dryRun : List.of("", "false", "TRUE")) {
            assertThrows(BusinessException.class, () -> service.upload(admin, "1", dryRun, file()));
        }
        assertThrows(BusinessException.class, () -> service.upload(admin, "1", "true", null));
        assertThrows(BusinessException.class, () -> service.upload(admin, "1", "true",
                new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0])));
        assertThrows(BusinessException.class, () -> service.upload(admin, "1", "true",
                new MockMultipartFile("file", "bad.csv", "text/csv", "bad header".getBytes(StandardCharsets.UTF_8))));
        verifyNoInteractions(jobs, rows, previews);
    }

    // 파일 크기와 잘못된 표시 파일명은 입력 오류이며 작업·행은 남기지 않음
    @Test
    void rejectsOversizedFileAndInvalidFileName() {
        var large = new MockMultipartFile("file", "large.csv", "text/csv", new byte[CourseImportCsvReader.MAX_BYTES + 1]);
        assertThrows(BusinessException.class, () -> service.upload(admin, "1", "true", large));
        var unnamed = new MockMultipartFile("file", "..", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
        assertThrows(BusinessException.class, () -> service.upload(admin, "1", "true", unnamed));
        verifyNoInteractions(jobs, rows);
    }

    // 다른 관리자도 저장된 작업과 당시 누락 목록을 조회하며 현재 과정을 다시 읽지 않음
    @Test
    void readsStoredPreviewForAnotherAdminAndPagesMissingCourses() {
        upload();
        var job = ArgumentCaptor.forClass(CourseImportJob.class);
        verify(jobs).saveAndFlush(job.capture());
        when(jobs.findById(51L)).thenReturn(Optional.of(job.getValue()));
        var other = user("2", UserStatus.ACTIVE, UserRoleType.ADMIN);
        assertEquals("1", service.detail(other, "51").job().createdBy().id());
        assertEquals("9", service.missingCourses(other, "51", 0, 1).items().getFirst().id());
        assertTrue(service.missingCourses(other, "51", 1, 1).items().isEmpty());
        assertEquals(1, service.missingCourses(other, "51", 1, 1).totalElements());
    }

    // 저장된 공개 행을 페이지로 읽으며 내부 적용 입력은 응답에 섞지 않음
    @Test
    void readsStoredRowsAndRejectsBadPageOrMissingJob() {
        upload();
        var job = ArgumentCaptor.forClass(CourseImportJob.class);
        verify(jobs).saveAndFlush(job.capture());
        when(jobs.findById(51L)).thenReturn(Optional.of(job.getValue()));
        var row = new CourseImportResponse.Row(4, "C-old", CourseImportRow.Disposition.UNCHANGED,
                "21", 3L, List.of(), List.of(), List.of());
        var stored = new CourseImportRow(job.getValue(), 4, "C-old", row.disposition(), "{}", mapper.writeValueAsString(row));
        when(rows.findByJob_IdOrderByRowNumberAsc(51L, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(stored)));
        assertEquals("21", service.rows(admin, "51", 0, 20).items().getFirst().courseId());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.detail(admin, "99")).getErrorCode());
        for (int[] page : List.of(new int[]{-1, 20}, new int[]{0, 0}, new int[]{0, 101}, new int[]{Integer.MAX_VALUE, 100})) {
            assertThrows(BusinessException.class, () -> service.rows(admin, "51", page[0], page[1]));
            assertThrows(BusinessException.class, () -> service.missingCourses(admin, "51", page[0], page[1]));
        }
        for (String id : List.of("0", "-1", "text", "9223372036854775808")) {
            assertThrows(BusinessException.class, () -> service.detail(admin, id));
        }
    }

    // 없는 사업은 판정 전에 거부하고 비활성 사업의 기존·신규 구분은 행 판정에 위임
    @Test
    void rejectsUnavailableBusiness() {
        assertThrows(BusinessException.class, () -> service.upload(admin, "2", "true", file()));
        verifyNoInteractions(previews, jobs, rows);
        ReflectionTestUtils.setField(business, "active", false);
        assertEquals("PREVIEW", upload().job().status().name());
        verify(previews).preview(eq(business), any());
    }

    // 다른 관리자도 작업 잠금 안에서 취소할 수 있으며 flush 후 증가한 버전으로 응답
    @Test
    void cancelsPreviewWithLockedJobAndCurrentActor() {
        var job = storedPreview();
        var otherActor = new User("other@example.com", "다른 관리자", UserStatus.ACTIVE, null);
        ReflectionTestUtils.setField(otherActor, "id", 2L);
        when(users.findById(2L)).thenReturn(Optional.of(otherActor));
        when(jobs.findLockedById(51L)).thenReturn(Optional.of(job));
        doAnswer(invocation -> {
            assertEquals(CourseImportJob.Status.CANCELLED, job.getStatus());
            ReflectionTestUtils.setField(job, "version", 1L);
            return null;
        }).when(jobs).flush();

        var result = service.cancel(user("2", UserStatus.ACTIVE, UserRoleType.ADMIN), "51",
                new CancelCourseImportRequest(0L));

        assertEquals(CourseImportJob.Status.CANCELLED, result.job().status());
        assertEquals(1L, result.job().version());
        assertFalse(result.job().canApply());
        assertSame(otherActor, job.getCancelledBy());
        assertEquals(now, job.getCancelledAt());
        assertEquals("1", result.job().createdBy().id());
        var order = inOrder(jobs, users);
        order.verify(jobs).findLockedById(51L);
        order.verify(users).findById(2L);
        order.verify(jobs).flush();
        verifyNoInteractions(rows, previews, businesses);
    }

    // 오래된 버전·종료 상태는 취소 정보와 원래 미리보기를 바꾸지 않고 409
    @Test
    void refusesStaleAndTerminalCancellations() {
        for (String state : List.of("stale", "applied", "cancelled")) {
            var job = storedPreview();
            when(jobs.findLockedById(51L)).thenReturn(Optional.of(job));
            if (state.equals("stale")) {
                ReflectionTestUtils.setField(job, "version", 1L);
            } else if (state.equals("applied")) {
                job.apply(0, List.of(), actor, now.minusSeconds(1), "{}");
            } else {
                job.cancel(0, actor, now.minusSeconds(1));
            }
            var before = job.getStatus();
            var at = job.getCancelledAt();
            assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                    () -> service.cancel(admin, "51", new CancelCourseImportRequest(0L))).getErrorCode());
            assertEquals(before, job.getStatus());
            assertEquals(at, job.getCancelledAt());
        }
        verify(jobs, never()).flush();
        verifyNoInteractions(users, rows, previews);
    }

    // 취소 권한은 잠금 전에 검사하고 없는 작업은 404로 구분
    @Test
    void checksCancellationAuthorityAndMissingJob() {
        for (var user : List.of(user("1", UserStatus.ACTIVE, UserRoleType.LEADER),
                user("1", UserStatus.PENDING, UserRoleType.ADMIN), user("1", UserStatus.INACTIVE, UserRoleType.ADMIN))) {
            assertThrows(BusinessException.class,
                    () -> service.cancel(user, "51", new CancelCourseImportRequest(0L)));
        }
        assertThrows(BusinessException.class, () -> service.cancel(null, "51", new CancelCourseImportRequest(0L)));
        verifyNoInteractions(jobs);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.cancel(admin, "99", new CancelCourseImportRequest(0L))).getErrorCode());
        verify(jobs, never()).flush();
    }

    // 적용과 동일 요청 재전송은 결과를 보존하며 두 번째에는 재검사·쓰기를 반복하지 않음
    @Test
    void appliesOnceAndReplaysStoredResult() throws Exception {
        var preview = revalidationPreview();
        var job = revalidationJob(preview);
        when(jobs.findLockedById(51L)).thenReturn(Optional.of(job));
        var counts = new CourseImportWriter.Result(1, 0, 0, 0,
                new com.team1.portal.domain.task.service.TaskRecalculationService.Result(0, 0, 2, 0, 0, 0));
        when(writer.write(eq(job), any(), eq(actor))).thenReturn(counts);
        var request = new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(0L, job.getRequiredWarningKeys());
        var first = service.apply(admin, "51", request);
        var lockOrder = inOrder(templateChanges, jobs, writer);
        lockOrder.verify(templateChanges).forGeneration();
        lockOrder.verify(jobs).findLockedById(51L);
        lockOrder.verify(writer).write(eq(job), any(), eq(actor));
        clearInvocations(previews, snapshots, rows, users);
        var replay = service.apply(admin, "51", request);
        assertEquals(first, replay);
        assertEquals(CourseImportJob.Status.APPLIED, replay.job().status());
        assertEquals(2, replay.job().result().get("recalculation").get("createdTaskCount").asInt());
        verify(writer).write(eq(job), any(), eq(actor));
        verify(jobs).flush();
        verifyNoInteractions(previews, snapshots, rows, users);
    }

    // 권한·작업 버전·경고 불일치는 실제 쓰기를 시작하지 않음
    @Test
    void rejectsApplyAuthorityVersionAndWarningMismatch() throws Exception {
        var preview = revalidationPreview();
        var job = revalidationJob(preview);
        when(jobs.findLockedById(51L)).thenReturn(Optional.of(job));
        var keys = job.getRequiredWarningKeys();
        for (var supplied : List.of(List.<String>of(), List.of("unknown"), List.of(keys.getFirst(), keys.getFirst()))) {
            assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                    () -> service.apply(admin, "51", new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(0L, supplied)))
                    .getErrorCode());
        }
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.apply(admin, "51", new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(1L, keys)))
                .getErrorCode());
        assertThrows(BusinessException.class, () -> service.apply(user("2", UserStatus.ACTIVE, UserRoleType.LEADER),
                "51", new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(0L, keys)));
        verifyNoInteractions(writer);
    }

    // 저장 실패는 원인을 전파하고 작업을 APPLIED로 바꾸지 않음
    @Test
    void writeFailureDoesNotFinishJob() throws Exception {
        var job = revalidationJob(revalidationPreview());
        when(jobs.findLockedById(51L)).thenReturn(Optional.of(job));
        when(writer.write(eq(job), any(), eq(actor))).thenThrow(new IllegalStateException("audit failure"));
        assertThrows(IllegalStateException.class, () -> service.apply(admin, "51",
                new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(0L, job.getRequiredWarningKeys())));
        assertEquals(CourseImportJob.Status.PREVIEW, job.getStatus());
        verify(jobs, never()).flush();
    }

    // 작은 Long ID도 저장 JSON과 동일하게 비교하고 누락 안내 변화는 적용 대상에 섞지 않음
    @Test
    void revalidatesStoredInputsWithoutWriting() throws Exception {
        var preview = revalidationPreview();
        var job = revalidationJob(preview);
        var changedMissing = new CourseImportPreviewService.Preview(preview.rows(), List.of());
        when(previews.preview(eq(business), any())).thenReturn(changedMissing);
        assertEquals(changedMissing, service.revalidate(job));
        verifyNoInteractions(courses, tasks, jobs, users);
        verify(rows, never()).saveAll(any());
        assertEquals(CourseImportJob.Status.PREVIEW, job.getStatus());
    }

    // 기존 작업 형식·취소 상태는 현재 데이터 재조회 전에 거부
    @Test
    void rejectsOldSnapshotsAndUnavailableJobs() throws Exception {
        var preview = revalidationPreview();
        var job = revalidationJob(preview);
        ReflectionTestUtils.setField(job, "validationSnapshot", "{\"schemaVersion\":1}");
        assertConflict(job);
        job = revalidationJob(preview);
        ReflectionTestUtils.setField(job, "validationSnapshot", "{\"schemaVersion\":2}");
        assertConflict(job);
        job = revalidationJob(preview);
        ReflectionTestUtils.setField(job, "status", CourseImportJob.Status.CANCELLED);
        assertConflict(job);
        verifyNoInteractions(courses, tasks, writer, templateChanges);
    }

    // 변경 과정만 먼저 잠그고 일정 변경 업무만 잠그며 사라진 변경 대상은 충돌로 거부
    @Test
    void locksOnlyChangedCoursesBeforeScheduleTasks() throws Exception {
        var base = revalidationPreview().rows().getFirst();
        var input = List.of(
                new CourseImportPreviewService.RowPreview(2, "C-21", CourseImportRow.Disposition.UNCHANGED,
                        21L, 1L, base.normalizedInput(), List.of(), List.of(), List.of()),
                new CourseImportPreviewService.RowPreview(3, "C-10", CourseImportRow.Disposition.CHANGED,
                        10L, 2L, base.normalizedInput(),
                        List.of(new CourseImportPreviewService.Change("end_date", "2027-03-31", "2027-04-01")),
                        List.of(), List.of()),
                new CourseImportPreviewService.RowPreview(4, "C-30", CourseImportRow.Disposition.CHANGED,
                        30L, 0L, base.normalizedInput(),
                        List.of(new CourseImportPreviewService.Change("name", "old", "new")), List.of(), List.of()));
        var preview = new CourseImportPreviewService.Preview(input, List.of());
        var job = revalidationJob(preview);
        for (long id : List.of(10L, 30L)) {
            var course = mock(com.team1.portal.domain.course.entity.Course.class);
            when(course.getBusiness()).thenReturn(business);
            when(courses.findLockedById(id)).thenReturn(Optional.of(course));
        }
        service.revalidate(job);
        var order = inOrder(courses, tasks, writer, templateChanges);
        order.verify(courses).findLockedById(10L);
        order.verify(courses).findLockedById(30L);
        order.verify(tasks).findAllLockedByCourseId(10L);
        verify(courses, never()).findLockedById(21L);
        verify(tasks, never()).findAllLockedByCourseId(21L);
        verify(tasks, never()).findAllLockedByCourseId(30L);
        when(courses.findLockedById(10L)).thenReturn(Optional.empty());
        assertConflict(job);
    }

    // 새로 해석된 배정·경고·오류가 기존 판정과 달라지면 같은 과정 버전이어도 거부
    @Test
    void rejectsChangedReferencesAndWarnings() throws Exception {
        var preview = revalidationPreview();
        var base = preview.rows().getFirst();
        var job = revalidationJob(preview);
        var old = base.normalizedInput();
        var changedInput = new CourseImportPreviewService.Input(old.source(), old.startDate(), old.endDate(),
                old.capacity(), old.lengthType(), 2L, old.assignments());
        for (var row : List.of(
                new CourseImportPreviewService.RowPreview(2, "C-1", base.disposition(), null, null,
                        changedInput, base.changes(), base.errors(), base.warnings()),
                new CourseImportPreviewService.RowPreview(2, "C-1", base.disposition(), null, null,
                        old, base.changes(), base.errors(), List.of()),
                new CourseImportPreviewService.RowPreview(2, "C-1", CourseImportRow.Disposition.ERROR, null, null,
                        old, base.changes(), List.of(new CourseImportRowValidator.Issue("ENDED_COURSE", "external_key", "종료")),
                        base.warnings()))) {
            when(previews.preview(eq(business), any())).thenReturn(
                    new CourseImportPreviewService.Preview(List.of(row), List.of()));
            assertConflict(job);
        }
        verify(rows, never()).saveAll(any());
    }

    // 업무·템플릿·휴일 대조값이 달라지면 입력과 공개 판정이 같아도 거부
    @Test
    void rejectsChangedDependencySnapshot() throws Exception {
        var preview = revalidationPreview();
        var job = revalidationJob(preview);
        var saved = mapper.readValue(job.getValidationSnapshot(), CourseImportSnapshotService.Snapshot.class);
        when(snapshots.capture(eq(business), anyList(), any())).thenReturn(
                new CourseImportSnapshotService.Snapshot(3, saved.businessId(), saved.businessName(), saved.headers(),
                        saved.targets(), saved.tasks(), saved.activeTemplates(), List.of("2027-01-01"), saved.areas()));
        assertConflict(job);
    }

    // 실제 파서와 기존 미리보기 fixture로 재검사용 원래 입력 준비
    private CourseImportPreviewService.Preview revalidationPreview() throws Exception {
        var csv = new CourseImportCsvReader().read(
                new java.io.ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8)), java.util.Set.of());
        return previews.preview(business, csv);
    }

    // 행 JSON과 작업 스냅샷은 실제 저장 형식으로 직렬화해 재조회 조건 구성
    private CourseImportJob revalidationJob(CourseImportPreviewService.Preview preview) {
        var headers = List.copyOf(preview.rows().getFirst().normalizedInput().source().values().keySet());
        var snapshot = snapshots.capture(business, headers, preview);
        var warnings = preview.rows().stream().flatMap(row -> row.warnings().stream())
                .map(CourseImportPreviewService.Warning::key).toList();
        var summary = new CourseImportResponse.Summary(preview.rows().size(), 1, 0, 0, 0, warnings.isEmpty() ? 0 : 1, 0);
        var job = new CourseImportJob(business, actor, "courses.csv", mapper.writeValueAsString(summary),
                mapper.writeValueAsString(snapshot), "[]", warnings, now);
        ReflectionTestUtils.setField(job, "id", 51L);
        when(rows.findAllByJob_IdOrderByRowNumberAsc(51L)).thenReturn(preview.rows().stream().map(row ->
                new CourseImportRow(job, row.rowNumber(), row.externalKey(), row.disposition(),
                        mapper.writeValueAsString(row.normalizedInput()),
                        mapper.writeValueAsString(CourseImportResponse.Row.from(row)))).toList());
        when(previews.preview(eq(business), any())).thenReturn(preview);
        return job;
    }

    // 새 미리보기가 필요한 상태는 공통 409로 반환
    private void assertConflict(CourseImportJob job) {
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.revalidate(job)).getErrorCode());
    }

    // 취소 시험에서 원래 업로드 관리자와 유효한 저장 요약을 준비
    private CourseImportJob storedPreview() {
        var summary = new CourseImportResponse.Summary(1, 1, 0, 0, 0, 0, 0);
        var job = new CourseImportJob(business, actor, "courses.csv", mapper.writeValueAsString(summary),
                "{}", "[]", List.of(), now.minusSeconds(10));
        ReflectionTestUtils.setField(job, "id", 51L);
        return job;
    }

    // 기본 관리자와 정상 CSV로 업로드 요청
    private CourseImportResponse upload() {
        return service.upload(admin, "1", "true", file());
    }

    // 경로가 포함된 파일명도 표시 이름만 저장하도록 업로드 객체 준비
    private MockMultipartFile file() {
        return new MockMultipartFile("file", "C:\\uploads\\courses.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
    }

    // 상태·역할별 현재 세션 응답 생성
    private static AuthResponse.UserInfo user(String id, UserStatus status, UserRoleType role) {
        return new AuthResponse.UserInfo(id, id + "@example.com", "관리자", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }
}
