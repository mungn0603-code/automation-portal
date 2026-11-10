package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CourseScheduleResponse;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow.Disposition;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CourseImportWriter {
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final OrgUnitRepository organizations;
    private final AreaRepository areas;
    private final UserRepository users;
    private final TaskRepository tasks;
    private final TaskGenerationService generation;
    private final TaskRecalculationService recalculation;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final EntityManager entityManager;

    // 재검사와 동일한 트랜잭션에서만 과정·배정·업무·감사를 저장
    @Transactional(propagation = Propagation.MANDATORY)
    public Result write(CourseImportJob job, CourseImportPreviewService.Preview preview, User actor) {
        var areaByCode = areas.findAll().stream().collect(Collectors.toMap(
                com.team1.portal.domain.organization.entity.Area::getCode, Function.identity()));
        var changed = new ArrayList<CourseChange>();
        int added = 0;
        int updated = 0;
        int unchanged = 0;
        int assignmentTasks = 0;
        var total = zero();
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        for (var row : preview.rows()) {
            if (row.disposition() == Disposition.UNCHANGED) {
                unchanged++;
                continue;
            }
            if (row.disposition() == Disposition.ERROR) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            var input = row.normalizedInput();
            var org = organizations.findById(input.orgUnitId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT));
            boolean isNew = row.disposition() == Disposition.ADDED;
            Course course;
            if (isNew) {
                var request = new CreateCourseRequest(job.getBusiness().getId().toString(), row.externalKey(),
                        org.getId().toString(), input.source().values().get("name"), input.startDate(),
                        input.endDate(), input.capacity(), List.of());
                course = courses.saveAndFlush(new Course(job.getBusiness(), org, request));
                added++;
            } else {
                // 재검사가 모든 과정·업무를 먼저 잠갔으므로 같은 관리 대상을 재사용
                course = courses.findLockedById(row.courseId())
                        .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT));
                updated++;
            }
            var current = isNew ? List.<CourseAssignee>of()
                    : assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId()));
            var before = isNew ? null : CourseResponse.CourseInfo.from(
                    course, CourseResponse.groupedAssignments(current), today);
            var oldDates = new CourseScheduleResponse.Dates(course.getStartDate(), course.getEndDate());
            var oldKeys = current.stream().map(value -> key(value.getArea().getCode(), value.getUser().getId()))
                    .collect(Collectors.toSet());
            var newKeys = input.assignments().entrySet().stream().flatMap(entry -> entry.getValue().stream()
                    .map(id -> key(entry.getKey(), id))).collect(Collectors.toSet());
            Set<String> changedAreas = new HashSet<>();
            oldKeys.stream().filter(key -> !newKeys.contains(key)).forEach(key -> changedAreas.add(key.code()));
            newKeys.stream().filter(key -> !oldKeys.contains(key)).forEach(key -> changedAreas.add(key.code()));
            var existingTodo = isNew || changedAreas.isEmpty() ? Set.<Long>of()
                    : tasks.findAssignmentTargetsLocked(course.getId(), changedAreas.stream()
                            .map(code -> areaByCode.get(code).getId()).toList()).stream()
                            .map(task -> task.getId()).collect(Collectors.toSet());
            boolean scalarChanged = false;
            boolean datesChanged = false;
            if (!isNew) {
                scalarChanged = course.changeDetails(input.source().values().get("name"), input.capacity());
                scalarChanged |= course.changeOrganization(org);
                datesChanged = course.changeSchedule(input.startDate(), input.endDate());
                scalarChanged |= datesChanged;
                // 일반 필드 변경은 dirty checking, 배정만 변경은 조건부 갱신으로 버전을 한 번만 증가
                if (scalarChanged) {
                    courses.flush();
                } else if (!oldKeys.equals(newKeys)) {
                    if (courses.incrementAssignmentVersion(course.getId(), course.getVersion()) != 1) {
                        throw new BusinessException(ErrorCode.CONFLICT);
                    }
                    entityManager.refresh(course);
                }
            }
            var removed = current.stream().filter(value -> !newKeys.contains(
                    key(value.getArea().getCode(), value.getUser().getId()))).toList();
            if (!removed.isEmpty()) {
                assignments.deleteAll(removed);
                assignments.flush();
            }
            var additions = new ArrayList<CourseAssignee>();
            for (var entry : input.assignments().entrySet()) {
                var area = areaByCode.get(entry.getKey());
                for (Long id : entry.getValue()) {
                    if (!oldKeys.contains(key(entry.getKey(), id))) {
                        additions.add(new CourseAssignee(course, area, users.getReferenceById(id)));
                    }
                }
            }
            assignments.saveAllAndFlush(additions);
            var result = zero();
            if (isNew) {
                int count = generation.generate(course);
                result = new TaskRecalculationService.Result(0, 0, count, 0, 0, 0);
            } else if (datesChanged) {
                result = recalculation.recalculateSchedule(course.getId());
                var data = new CourseScheduleResponse.ChangeData(
                        new CourseScheduleResponse.Dates(course.getStartDate(), course.getEndDate()),
                        UserRoleType.ADMIN, null, job.getId().toString(), result);
                audit(actor, "CSV_IMPORT", "COURSE", course.getId(), oldDates, data);
            }
            if (!existingTodo.isEmpty()) {
                assignmentTasks += datesChanged
                        ? (int) tasks.findAllLockedByCourseId(course.getId()).stream()
                                .filter(task -> existingTodo.contains(task.getId())).count()
                        : existingTodo.size();
            }
            var afterAssignments = new ArrayList<>(current);
            afterAssignments.removeAll(removed);
            afterAssignments.addAll(additions);
            changed.add(new CourseChange(before, CourseResponse.CourseInfo.from(
                    course, CourseResponse.groupedAssignments(afterAssignments), today)));
            total = sum(total, result);
        }
        var result = new Result(added, updated, unchanged, assignmentTasks, total);
        audit(actor, "COURSE_IMPORT_APPLY", "COURSE_IMPORT", job.getId(), null,
                new Application(job.getFileName(), UserRoleType.ADMIN, result, changed));
        return result;
    }

    // 감사는 일정 이력용과 작업 전체 결과를 구분해 같은 저장소에 기록
    private void audit(User actor, String action, String type, Long id, Object before, Object after) {
        audits.saveAndFlush(new AuditLog(actor, action, type, id,
                before == null ? null : mapper.writeValueAsString(before), mapper.writeValueAsString(after),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    // 영역 코드와 사용자 ID를 문자열 결합 없이 배정 집합 키로 사용
    private static AssignmentKey key(String code, Long userId) {
        return new AssignmentKey(code, userId);
    }

    // 재계산하지 않은 변경은 모든 건수를 0으로 유지
    private static TaskRecalculationService.Result zero() {
        return new TaskRecalculationService.Result(0, 0, 0, 0, 0, 0);
    }

    // 과정마다 서로 다른 업무의 실제 처리 건수를 누적
    private static TaskRecalculationService.Result sum(
            TaskRecalculationService.Result a,
            TaskRecalculationService.Result b
    ) {
        return new TaskRecalculationService.Result(a.updatedTaskCount() + b.updatedTaskCount(),
                a.deadlineChangedTaskCount() + b.deadlineChangedTaskCount(), a.createdTaskCount() + b.createdTaskCount(),
                a.supersededTaskCount() + b.supersededTaskCount(), a.preservedCompletedTaskCount() + b.preservedCompletedTaskCount(),
                a.mismatchCount() + b.mismatchCount());
    }

    private record AssignmentKey(String code, Long userId) {
    }

    public record Result(
            int addedCount, // 신규 과정 수
            int changedCount, // 실제 변경한 기존 과정 수
            int unchangedCount, // 그대로 유지한 과정 수
            int assignmentChangedTaskCount, // 배정이 달라진 기존 비대체 TODO 수
            TaskRecalculationService.Result recalculation // 신규 생성 포함 실제 업무 처리 건수
    ) {
    }

    private record CourseChange(
            CourseResponse.CourseInfo before, // 신규는 null, 기존은 원래 과정·배정
            CourseResponse.CourseInfo after // 변경 후 과정·배정
    ) {
    }

    private record Application(
            String fileName, // 적용한 원래 표시 파일명
            UserRoleType actorRole, // 실제 관리자 역할
            Result result, // 작업 전체 건수
            List<CourseChange> courses // 변경한 과정의 전후 값
    ) {
    }
}
