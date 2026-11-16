package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.ApplyCourseImportRequest;
import com.team1.portal.domain.course.dto.CancelCourseImportRequest;
import com.team1.portal.domain.course.dto.CourseImportResponse.*;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.repository.CourseImportRowRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseImportService {
    private final CourseImportCsvReader reader;
    private final CourseImportPreviewService previews;
    private final CourseImportSnapshotService snapshots;
    private final CourseImportJobRepository jobs;
    private final CourseImportRowRepository rows;
    private final BusinessRepository businesses;
    private final AreaRepository areas;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final CourseRepository courses;
    private final TaskRepository tasks;
    private final CourseImportWriter writer;

    private final TemplateManagementLock templateChanges;

    // CSV를 해석·판정한 뒤 작업과 모든 행만 같은 트랜잭션에 저장
    @Transactional
    public CourseImportResponse upload(
            AuthResponse.UserInfo user, // 현재 인증된 관리자
            String businessId, // 파일 전체에 적용할 사업, 비활성 사업은 기존 과정만 허용
            String dryRun, // 명시적 true만 허용
            MultipartFile file // 최대 10MiB CSV
    ) {
        requireAdmin(user);
        if (!"true".equals(dryRun)) {
            throw invalid("dryRun", "미리보기는 dryRun=true로 요청해 주세요.");
        }
        var business = businesses.findById(id(businessId, "businessId"))
                .orElseThrow(() -> invalid("businessId", "등록된 사업을 선택해 주세요."));
        if (file == null || file.isEmpty() || file.getSize() > CourseImportCsvReader.MAX_BYTES) {
            throw invalid("file", "비어 있지 않은 10MiB 이하 CSV 파일을 선택해 주세요.");
        }
        var areaCodes = areas.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                .map(Area::getCode).collect(Collectors.toSet());
        CourseImportCsvReader.ParsedCsv csv;
        try (var input = file.getInputStream()) {
            csv = reader.read(input, areaCodes);
        } catch (IOException exception) {
            throw invalid("file", "파일을 읽을 수 없습니다.");
        }
        var preview = previews.preview(business, csv);
        var summary = new Summary(preview.rows().size(), count(preview, CourseImportRow.Disposition.ADDED),
                count(preview, CourseImportRow.Disposition.CHANGED), count(preview, CourseImportRow.Disposition.UNCHANGED),
                count(preview, CourseImportRow.Disposition.ERROR),
                (int) preview.rows().stream().filter(row -> !row.warnings().isEmpty()).count(),
                preview.missingCourses().size());
        var missing = preview.missingCourses().stream()
                .map(course -> new MissingCourse(course.id().toString(), course.externalKey(), course.name())).toList();
        var warningKeys = preview.rows().stream().flatMap(row -> row.warnings().stream())
                .map(CourseImportPreviewService.Warning::key).toList();
        var actor = users.findById(id(user.id(), "userId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        String summaryJson = mapper.writeValueAsString(summary);
        String validationJson = mapper.writeValueAsString(snapshots.capture(business, csv.headers(), preview));
        String missingJson = mapper.writeValueAsString(missing);
        CourseImportJob job;
        try {
            // 대상 버전·계산 의존성은 보존하되 실제 적용과 잠금 안 재검사는 별도 처리
            job = new CourseImportJob(
                    business, actor, file.getOriginalFilename(), summaryJson,
                    validationJson, missingJson, warningKeys, clock.instant().truncatedTo(ChronoUnit.MICROS)
            );
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalid("file", "파일 이름을 확인해 주세요.");
        }
        jobs.saveAndFlush(job);
        rows.saveAll(preview.rows().stream().map(row -> new CourseImportRow(
                job, row.rowNumber(), row.externalKey(), row.disposition(),
                mapper.writeValueAsString(row.normalizedInput()),
                mapper.writeValueAsString(Row.from(row)))).toList());
        return response(job);
    }

    // 현재 관리자·작업 요청을 확인하고 재검사부터 실제 적용 결과까지 하나로 저장
    @Transactional
    public CourseImportResponse apply(
            AuthResponse.UserInfo user, // 현재 활성 관리자
            String jobId, // 적용할 미리보기 작업
            ApplyCourseImportRequest request // 최초 작업 버전과 모든 확인 경고
    ) {
        requireAdmin(user);
        templateChanges.forGeneration();
        var job = jobs.findLockedById(id(jobId, "jobId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var keys = request.confirmedWarningKeys();
        if (keys == null || new java.util.HashSet<>(keys).size() != keys.size()
                || !new java.util.HashSet<>(job.getRequiredWarningKeys()).equals(new java.util.HashSet<>(keys))) {
            throw invalid("confirmedWarningKeys", "미리보기의 모든 경고 키를 중복 없이 확인해 주세요.");
        }
        if (job.matchesApplication(request.version(), keys)) {
            return response(job);
        }
        if (job.getStatus() != CourseImportJob.Status.PREVIEW || job.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var preview = revalidate(job);
        var actor = users.findById(id(user.id(), "userId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        try {
            var result = writer.write(job, preview, actor);
            job.apply(request.version(), keys, actor, clock.instant().truncatedTo(ChronoUnit.MICROS),
                    mapper.writeValueAsString(result));
            jobs.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                        && "uq_courses_external_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        return response(job);
    }

    // 변경 과정→재계산 업무 순으로 잠그고 모든 행의 과정 버전·입력을 재검사
    @Transactional(propagation = Propagation.MANDATORY)
    public CourseImportPreviewService.Preview revalidate(CourseImportJob job) {
        if (job.getStatus() != CourseImportJob.Status.PREVIEW) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var snapshotJson = mapper.readTree(job.getValidationSnapshot());
        if (!snapshotJson.has("schemaVersion") || snapshotJson.get("schemaVersion").asInt() != 3) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var saved = mapper.readValue(job.getValidationSnapshot(), CourseImportSnapshotService.Snapshot.class);
        var storedRows = rows.findAllByJob_IdOrderByRowNumberAsc(job.getId());
        if (storedRows.isEmpty() || storedRows.stream().anyMatch(row ->
                row.getDisposition() == CourseImportRow.Disposition.ERROR)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var courseIds = saved.targets().stream()
                .filter(target -> target.disposition() == CourseImportRow.Disposition.CHANGED)
                .map(CourseImportSnapshotService.Target::courseId)
                .filter(java.util.Objects::nonNull).distinct().sorted().toList();
        // 여러 과정에서도 업무를 먼저 잠그지 않아 기존 완료·배정·일정 변경과 순서를 맞춤
        for (Long courseId : courseIds) {
            var course = courses.findLockedById(courseId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT));
            if (!course.getBusiness().getId().equals(job.getBusiness().getId())) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        }
        storedRows.stream().map(row -> mapper.readValue(row.getPreviewResult(), Row.class))
                .filter(row -> CourseImportSnapshotService.recalculatesSchedule(row.disposition(), row.changes()))
                .map(Row::courseId).map(Long::valueOf).distinct().sorted()
                .forEach(tasks::findAllLockedByCourseId);
        var inputs = storedRows.stream().map(row -> mapper.readValue(
                row.getNormalizedInput(), CourseImportPreviewService.Input.class)).toList();
        var sourceRows = inputs.stream().map(input -> {
            var source = input.source();
            if (!source.values().keySet().equals(new java.util.HashSet<>(saved.headers()))) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            // JSONB 객체 키 순서는 보장되지 않으므로 원래 헤더 순서로 경고 판정까지 복원
            var values = new java.util.LinkedHashMap<String, String>();
            saved.headers().forEach(header -> values.put(header, source.values().get(header)));
            return new CourseImportCsvReader.Row(source.rowNumber(), values);
        }).toList();
        var csv = new CourseImportCsvReader.ParsedCsv(saved.headers(), sourceRows);
        var current = previews.preview(job.getBusiness(), csv);
        if (!saved.equals(snapshots.capture(job.getBusiness(), saved.headers(), current))
                || current.rows().size() != storedRows.size()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        // 양쪽 모두 저장 형식으로 읽어 작은 Long ID와 JSON 정수 노드의 타입 차이를 제거
        for (int index = 0; index < storedRows.size(); index++) {
            var before = storedRows.get(index);
            var after = current.rows().get(index);
            if (after.disposition() == CourseImportRow.Disposition.ERROR
                    || before.getRowNumber() != after.rowNumber()
                    || !java.util.Objects.equals(before.getExternalKey(), after.externalKey())
                    || before.getDisposition() != after.disposition()
                    || !mapper.readTree(before.getNormalizedInput()).equals(
                            mapper.readTree(mapper.writeValueAsString(after.normalizedInput())))
                    || !mapper.readTree(before.getPreviewResult()).equals(mapper.readTree(mapper.writeValueAsString(Row.from(after))))) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        }
        var warningKeys = current.rows().stream().flatMap(row -> row.warnings().stream())
                .map(CourseImportPreviewService.Warning::key).toList();
        if (!job.getRequiredWarningKeys().equals(warningKeys)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        // 누락 과정은 적용 대상이 아니므로 현재 누락 목록으로 과거 안내를 덮어쓰거나 비교하지 않음
        return current;
    }

    // 작업 잠금 안에서 미리보기만 취소하고 실제 과정은 변경하지 않음
    @Transactional
    public CourseImportResponse cancel(
            AuthResponse.UserInfo user, // 현재 인증된 관리자, 업로드한 관리자와 달라도 가능
            String jobId, // 취소할 가져오기 작업
            CancelCourseImportRequest request // 현재 작업 version
    ) {
        requireAdmin(user);
        var job = jobs.findLockedById(id(jobId, "jobId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (job.getStatus() != CourseImportJob.Status.PREVIEW || job.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var actor = users.findById(id(user.id(), "userId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        job.cancel(request.version(), actor, clock.instant().truncatedTo(ChronoUnit.MICROS));
        jobs.flush();
        return response(job);
    }

    // 업로드한 관리자에 제한하지 않고 현재 관리자에게 저장된 작업 반환
    public CourseImportResponse detail(AuthResponse.UserInfo user, String jobId) {
        requireAdmin(user);
        return response(job(jobId));
    }

    // 내부 적용 입력을 공개하지 않고 저장된 판정을 원래 레코드 순으로 반환
    public RowPage rows(AuthResponse.UserInfo user, String jobId, int page, int size) {
        requireAdmin(user);
        page(page, size);
        var job = job(jobId);
        var result = rows.findByJob_IdOrderByRowNumberAsc(job.getId(), PageRequest.of(page, size));
        return new RowPage(result.getContent().stream()
                .map(row -> mapper.readValue(row.getPreviewResult(), Row.class)).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    // 현재 과정에서 다시 만들지 않고 미리보기 당시 누락 목록을 페이지로 반환
    public MissingCoursePage missingCourses(AuthResponse.UserInfo user, String jobId, int page, int size) {
        requireAdmin(user);
        page(page, size);
        var values = mapper.readValue(job(jobId).getMissingCourses(), MissingCourse[].class);
        int start = (int) Math.min((long) page * size, values.length);
        int end = Math.min(start + size, values.length);
        return new MissingCoursePage(List.copyOf(java.util.Arrays.asList(values).subList(start, end)),
                page, size, values.length, (int) ((values.length + (long) size - 1) / size));
    }

    // 작업 상태·결과는 저장값을 사용하며 현재 과정 정보와 섞지 않음
    private CourseImportResponse response(CourseImportJob job) {
        var summary = mapper.readValue(job.getSummary(), Summary.class);
        return new CourseImportResponse(new Job(job.getId().toString(), "COURSES", job.getStatus(),
                job.getVersion(), job.getBusiness().getId().toString(), job.getFileName(),
                new Actor(job.getCreatedBy().getId().toString(), job.getCreatedBy().getName()), job.getCreatedAt(),
                summary, job.getStatus() == CourseImportJob.Status.PREVIEW && summary.errorRowCount() == 0,
                job.getRequiredWarningKeys(), job.getAppliedAt(), job.getAppliedBy() == null ? null
                : new Actor(job.getAppliedBy().getId().toString(), job.getAppliedBy().getName()),
                job.getResult() == null ? null : mapper.readTree(job.getResult())));
    }

    // 작업 ID를 검사하고 없는 작업은 공통 404 반환
    private CourseImportJob job(String jobId) {
        return jobs.findById(id(jobId, "jobId")).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    // 서로 배타적인 행 판정의 건수 집계
    private static int count(CourseImportPreviewService.Preview preview, CourseImportRow.Disposition disposition) {
        return (int) preview.rows().stream().filter(row -> row.disposition() == disposition).count();
    }

    // 조회·업로드·취소 모두 현재 활성 관리자만 허용
    private static void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 잘못된 ID와 Long 범위 초과를 DB 조회 전 입력 오류로 처리
    private static long id(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 행·누락 목록의 페이지 범위를 같은 기준으로 검사
    private static void page(int page, int size) {
        if (page < 0 || (long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 확인해 주세요.");
        }
        if (size < 1 || size > 100) {
            throw invalid("size", "size는 1~100이어야 합니다.");
        }
    }

    // 입력 오류에 필드명을 붙여 공통 응답으로 변환
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
