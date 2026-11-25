package com.team1.portal.domain.course.service;

import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CorrectCourseEndDateRequest;
import com.team1.portal.domain.course.dto.CourseScheduleResponse;
import com.team1.portal.domain.course.dto.CourseScheduleResponse.*;
import com.team1.portal.domain.course.dto.UpdateCourseScheduleRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseScheduleService {
    private static final TaskRecalculationService.Result NO_CHANGES =
            new TaskRecalculationService.Result(0, 0, 0, 0, 0, 0);
    private static final List<String> SCHEDULE_ACTIONS = List.of(
            Source.SCHEDULE_UPDATE.name(), Source.END_DATE_CORRECTION.name(), Source.CSV_IMPORT.name());

    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final TaskRecalculationService recalculation;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final TemplateManagementLock calendarLock;

    // 일정 조회 권한을 검사하고 보관 과정은 관리자에게 읽기 전용으로 반환한다.
    public CourseScheduleResponse context(AuthResponse.UserInfo user, String courseId) {
        requireActive(user);
        var course = find(courseId, false);
        var role = role(user, course);
        if (role != UserRoleType.ADMIN) {
            requireNotArchived(course);
        }
        return response(course, role, today());
    }

    // 과정 잠금 안에서 현재 권한·기존 종료일·버전을 다시 확인하고 변경·재계산·감사를 함께 저장
    @Transactional
    public Updated update(AuthResponse.UserInfo user, String courseId, UpdateCourseScheduleRequest request) {
        requireActive(user);
        calendarLock.forGeneration();
        var course = find(courseId, true);
        var role = role(user, course);
        requireNotArchived(course);
        LocalDate today = today();
        if (course.getEndDate().isBefore(today) || course.getVersion() != request.getVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (request.getStartDate() == null && request.getEndDate() == null) {
            throw invalid("startDate", "시작일 또는 종료일 중 하나 이상을 지정해 주세요.");
        }
        LocalDate start = request.getStartDate() == null ? course.getStartDate() : date(request.getStartDate(), "startDate");
        LocalDate end = request.getEndDate() == null ? course.getEndDate() : date(request.getEndDate(), "endDate");
        requireRange(start, end);
        if (start.equals(course.getStartDate()) && end.equals(course.getEndDate())) {
            var current = response(course, role, today);
            return new Updated(current.course(), current.permissions(), NO_CHANGES);
        }
        return change(user, course, role, start, end, Source.SCHEDULE_UPDATE, null, today);
    }

    // 관리자만 이미 종료된 과정의 종료일을 필수 사유와 함께 정정
    @Transactional
    public Updated correctEndDate(AuthResponse.UserInfo user, String courseId, CorrectCourseEndDateRequest request) {
        requireActive(user);
        if (!isAdmin(user)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        calendarLock.forGeneration();
        var course = find(courseId, true);
        requireNotArchived(course);
        LocalDate today = today();
        if (!course.getEndDate().isBefore(today) || course.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        LocalDate end = date(request.endDate(), "endDate");
        requireRange(course.getStartDate(), end);
        if (end.equals(course.getEndDate())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return change(user, course, UserRoleType.ADMIN, course.getStartDate(), end,
                Source.END_DATE_CORRECTION, request.reason(), today);
    }

    // 현재 수정용 조회 권한을 다시 검사하고 일정 변경만 시각·ID 내림차순으로 조회
    public ChangePage changes(AuthResponse.UserInfo user, String courseId, int page, int size) {
        requireActive(user);
        if (page < 0 || (long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 확인해 주세요.");
        }
        if (size < 1 || size > 100) {
            throw invalid("size", "size는 1~100이어야 합니다.");
        }
        var course = find(courseId, false);
        role(user, course);
        requireNotArchived(course);
        var result = audits.findAllByTargetTypeAndTargetIdAndActionIn("COURSE", course.getId(), SCHEDULE_ACTIONS,
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        return new ChangePage(result.getContent().stream().map(this::history).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    // 실제 변경에만 개정을 올리고 재계산 결과와 당시 역할·사유를 기존 감사 저장소에 기록
    private Updated change(
            AuthResponse.UserInfo user, // 현재 인증 사용자
            Course course, // 잠금·버전·상태 확인을 마친 과정
            UserRoleType role, // 실제 처리에 사용한 역할
            LocalDate start, // 확정한 새 시작일
            LocalDate end, // 확정한 새 종료일
            Source source, // 일반 수정 또는 관리자 정정
            String reason, // 관리자 정정의 필수 사유
            LocalDate today // 이 요청에 고정한 KST 오늘
    ) {
        var before = new Dates(course.getStartDate(), course.getEndDate());
        course.changeSchedule(start, end);
        var result = recalculation.recalculateSchedule(course.getId());
        var actor = users.findById(id(user.id(), "userId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        var data = new ChangeData(new Dates(start, end), role, reason, null, result);
        audits.saveAndFlush(new AuditLog(actor, source.name(), "COURSE", course.getId(),
                mapper.writeValueAsString(before), mapper.writeValueAsString(data),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        courses.flush();
        var response = response(course, role, today);
        return new Updated(response.course(), response.permissions(), result);
    }

    // 관리자→대상 조직 리더→현재 배정 담당자 순으로 실제 처리 역할 판정
    private UserRoleType role(AuthResponse.UserInfo user, Course course) {
        if (isAdmin(user)) {
            return UserRoleType.ADMIN;
        }
        String orgId = course.getOrgUnit().getId().toString();
        boolean leader = user.roles().stream().anyMatch(value -> value.role() == UserRoleType.LEADER
                && value.leaderType() == LeaderType.ORG_UNIT && value.scopeType() == RoleScopeType.ORG_UNIT
                && value.orgUnit() != null && orgId.equals(value.orgUnit().id()));
        if (leader) {
            return UserRoleType.LEADER;
        }
        boolean assignee = !course.getOrgUnit().isClosed() && user.roles().stream()
                .anyMatch(value -> value.role() == UserRoleType.ASSIGNEE && value.scopeType() == RoleScopeType.ORG_UNIT
                        && value.orgUnit() != null && orgId.equals(value.orgUnit().id()));
        if (assignee && assignments.existsByCourse_IdAndUser_Id(course.getId(), id(user.id(), "userId"))) {
            return UserRoleType.ASSIGNEE;
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }

    // 저장 후 실제 날짜로 일반 수정과 관리자 정정 권한을 구분
    private static CourseScheduleResponse response(Course course, UserRoleType role, LocalDate today) {
        boolean ended = course.getEndDate().isBefore(today);
        boolean archived = course.getDeletedAt() != null;
        return new CourseScheduleResponse(new CourseInfo(course.getId().toString(), course.getName(),
                course.getBusiness().getId().toString(), course.getOrgUnit().getId().toString(),
                course.getStartDate(), course.getEndDate(), course.getVersion(), ended || archived),
                new Permissions(!archived && !ended, !archived && ended && role == UserRoleType.ADMIN));
    }

    // 감사 JSON을 공개 이력으로 변환하며 이름은 현재 값·역할은 처리 당시 값 사용
    private Change history(AuditLog log) {
        var before = mapper.readValue(log.getBeforeData(), Dates.class);
        var after = mapper.readValue(log.getAfterData(), ChangeData.class);
        var actor = log.getActor();
        return new Change(log.getId().toString(), Source.valueOf(log.getAction()), after.importJobId(),
                before, after.dates(), actor == null ? null
                : new Actor(actor.getId().toString(), actor.getName(), after.actorRole()),
                after.reason(), log.getCreatedAt());
    }

    // 변경에서는 과정을 먼저 잠그고 조회에서는 잠그지 않음
    private Course find(String courseId, boolean lock) {
        long parsed = id(courseId, "courseId");
        return (lock ? courses.findLockedById(parsed) : courses.findById(parsed))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    // 보관 과정은 일정 변경과 일정 변경 이력 전용 조회를 제한한다.
    private static void requireNotArchived(Course course) {
        if (course.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 문자열 형식·실제 날짜를 함께 검사하고 0년은 거부
    private static LocalDate date(String value, String field) {
        try {
            if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new DateTimeParseException("잘못된 날짜", value == null ? "" : value, 0);
            }
            LocalDate result = LocalDate.parse(value);
            if (result.getYear() == 0) {
                throw new DateTimeParseException("지원하지 않는 연도", value, 0);
            }
            return result;
        } catch (DateTimeParseException exception) {
            throw invalid(field, "유효한 YYYY-MM-DD 날짜를 입력해 주세요.");
        }
    }

    // 확정한 과정 기간의 역전 여부 검사
    private static void requireRange(LocalDate start, LocalDate end) {
        if (end.isBefore(start)) {
            throw invalid("endDate", "종료일은 시작일보다 빠를 수 없습니다.");
        }
    }

    // 비로그인·승인 대기·비활성 사용자는 과정을 읽기 전에 거부
    private static void requireActive(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
    }

    // 복수 역할 중 관리자 권한 확인
    private static boolean isAdmin(AuthResponse.UserInfo user) {
        return user.roles().stream().anyMatch(value -> value.role() == UserRoleType.ADMIN);
    }

    // 서버의 로컬 날짜에 의존하지 않고 KST 오늘 사용
    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    }

    // 양의 정수 ID만 DB 참조에 사용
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

    // 입력 필드명을 보존하는 공통 400 생성
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
