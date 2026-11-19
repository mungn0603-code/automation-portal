package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.CourseListFilter;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.UpdateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.repository.CourseSearchSpecification;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseService {
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignees;
    private final BusinessRepository businesses;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;
    private final UserRepository users;
    private final TaskGenerationService generation;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    private final TemplateManagementLock templateChanges;

    // 과정·배정·자동 생성 업무를 하나의 트랜잭션으로 저장
    @Transactional
    public CourseResponse.Created create(
            AuthResponse.UserInfo user, // 현재 세션 사용자
            CreateCourseRequest request // 형식 검증을 통과한 신규 과정 입력
    ) {
        requireAdmin(user);
        templateChanges.forGeneration();
        if (request.endDate().isBefore(request.startDate())) {
            throw invalid("endDate", "종료일은 시작일보다 빠를 수 없습니다.");
        }
        var business = businesses.findById(id(request.businessId(), "businessId"))
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("businessId", "활성 사업을 선택해 주세요."));
        long orgUnitId = id(request.orgUnitId(), "orgUnitId");
        var orgUnit = orgUnits.findById(orgUnitId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("orgUnitId", "활성 조직을 선택해 주세요."));
        if (orgUnit.isClosed()) {
            throw invalid("orgUnitId", "폐쇄된 조직에는 새 과정을 등록할 수 없습니다.");
        }
        if (courses.existsByExternalKey(request.externalKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var course = new Course(business, orgUnit, request);
        var assignments = validateAssignments(course, request.assignees());
        try {
            courses.saveAndFlush(course);
        } catch (DataIntegrityViolationException exception) {
            // 다른 사업을 포함한 동시 외부 키 충돌도 상세 노출 없이 409 처리
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "uq_courses_external_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        assignees.saveAll(assignments);
        int generatedTaskCount = generation.generate(course);
        return new CourseResponse.Created(
                CourseResponse.CourseInfo.from(course, CourseResponse.groupedAssignments(assignments), today()),
                generatedTaskCount
        );
    }

    // 활성 과정 목록과 현재 배정을 페이지 단위로 일괄 조회
    public CourseResponse.CoursePage list(
            AuthResponse.UserInfo user, // 현재 세션 사용자
            String businessId, // 조회할 사업
            int page, // 0부터 시작하는 페이지
            int size, // 1~100개 항목
            CourseListFilter filter // 검색·조직·진행·배정 조건, 생략한 필드는 제한 없음
    ) {
        return list(user, businessId, page, size, filter, "active");
    }

    // 보관 상태와 검색 조건을 건수·페이지 조회에 함께 적용한다.
    public CourseResponse.CoursePage list(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String businessId, // 조회할 사업
            int page, // 0부터 시작하는 페이지
            int size, // 페이지당 최대 항목 수
            CourseListFilter filter, // 검색·조직·진행·배정 조건
            String state // active는 미보관, archived는 보관
    ) {
        requireAdmin(user);
        if (!"active".equals(state) && !"archived".equals(state)) {
            throw invalid("state", "active 또는 archived를 선택해 주세요.");
        }
        if (page < 0) {
            throw invalid("page", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > 100) {
            throw invalid("size", "size는 1~100이어야 합니다.");
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }

        long parsedId = id(businessId, "businessId");
        if (!businesses.existsById(parsedId)) {
            throw invalid("businessId", "존재하는 사업을 선택해 주세요.");
        }
        Long organizationId = filter.orgUnitId() == null ? null : id(filter.orgUnitId(), "orgUnitId");
        if (organizationId != null && !orgUnits.existsById(organizationId)) {
            throw invalid("orgUnitId", "존재하는 조직을 선택해 주세요.");
        }
        String keyword = filter.q() == null ? "" : filter.q().trim();
        LocalDate today = today();
        var specification = CourseSearchSpecification.of(
                parsedId, organizationId, keyword, filter, today, "archived".equals(state)
        );
        var result = courses.findAll(specification, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));
        var ids = result.getContent().stream().map(Course::getId).toList();
        var assignments = ids.isEmpty() ? List.<CourseAssignee>of()
                : assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(ids);
        var byCourse = assignments.stream().collect(Collectors.groupingBy(value -> value.getCourse().getId()));
        return new CourseResponse.CoursePage(
                result.getContent().stream().map(course -> CourseResponse.CourseInfo.from(
                        course, CourseResponse.groupedAssignments(byCourse.getOrDefault(course.getId(), List.of())), today
                )).toList(),
                page, size, result.getTotalElements(), result.getTotalPages()
        );
    }

    // 관리자만 이름·정원을 변경하고 일정 재계산 없이 실제 변경을 감사에 기록
    @Transactional
    public CourseResponse update(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String courseId, // 변경 대상 과정
            UpdateCourseRequest request // 현재 version과 선택 이름·정원
    ) {
        requireAdmin(user);
        var course = courses.findLockedById(id(courseId, "courseId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        LocalDate today = today();
        if (course.getDeletedAt() != null || course.getEndDate().isBefore(today)
                || course.getVersion() != request.getVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (request.getName() == null && !request.hasCapacity()) {
            throw invalid("name", "이름 또는 정원 중 하나 이상을 지정해 주세요.");
        }
        String name = request.getName() == null ? course.getName() : request.getName();
        Integer capacity = request.hasCapacity() ? request.getCapacity() : course.getCapacity();
        var before = new Details(course.getName(), course.getCapacity());
        if (course.changeDetails(name, capacity)) {
            var actor = users.findById(id(user.id(), "userId"))
                    .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
            var after = new DetailChange(new Details(course.getName(), course.getCapacity()), UserRoleType.ADMIN);
            audits.saveAndFlush(new AuditLog(actor, "COURSE_UPDATE", "COURSE", course.getId(),
                    mapper.writeValueAsString(before), mapper.writeValueAsString(after),
                    clock.instant().truncatedTo(ChronoUnit.MICROS)));
            courses.flush();
        }
        return response(course, today);
    }

    // 관리자용 과정 상세와 영역별 현재 담당 배정 조회
    public CourseResponse detail(AuthResponse.UserInfo user, String courseId) {
        requireAdmin(user);
        var course = courses.findById(id(courseId, "courseId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return response(course, today());
    }

    // 같은 요청에서 확인한 과정과 현재 배정으로 관리자 응답을 구성
    private CourseResponse response(Course course, LocalDate today) {
        var assignments = assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
                List.of(course.getId())
        );
        return new CourseResponse(CourseResponse.CourseInfo.from(course, CourseResponse.groupedAssignments(assignments), today));
    }

    // 활성 영역·조직·사용자·역할 교집합을 저장 직전에 다시 검사
    private List<CourseAssignee> validateAssignments(Course course, List<CourseAssignees> input) {
        var result = new ArrayList<CourseAssignee>();
        var seenAreas = new HashSet<Long>();
        for (int i = 0; i < input.size(); i++) {
            var assignment = input.get(i);
            String field = "assignees[" + i + "]";
            long areaId = id(assignment.areaId(), field + ".areaId");
            if (!seenAreas.add(areaId)) {
                throw invalid(field + ".areaId", "같은 영역은 한 번만 입력해 주세요.");
            }
            var area = areas.findById(areaId)
                    .filter(value -> value.isActive())
                    .orElseThrow(() -> invalid(field + ".areaId", "활성 영역을 선택해 주세요."));
            var userIds = new ArrayList<Long>();
            var seenUsers = new HashSet<Long>();
            for (int j = 0; j < assignment.userIds().size(); j++) {
                long userId = id(assignment.userIds().get(j), field + ".userIds[" + j + "]");
                if (!seenUsers.add(userId)) {
                    throw invalid(field + ".userIds", "같은 영역의 담당자는 중복될 수 없습니다.");
                }
                userIds.add(userId);
            }
            if (userIds.isEmpty()) {
                continue;
            }
            var candidates = users.findEligibleAssignees(
                    userIds, course.getOrgUnit().getId(), areaId, UserStatus.ACTIVE, UserRoleType.ASSIGNEE
            );
            if (candidates.size() != userIds.size()) {
                throw invalid(field + ".userIds", "해당 조직·영역의 활성 담당자만 배정할 수 있습니다.");
            }
            candidates.forEach(candidate -> result.add(new CourseAssignee(course, area, candidate)));
        }
        return result;
    }

    // 서버의 로컬 시간대와 무관하게 한국의 오늘 날짜 계산
    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    }

    // 계정 상태와 관리자 역할을 검사. 일반 리더·담당자는 관리 API 사용 불가
    static void requireAdmin(AuthResponse.UserInfo user) {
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

    // 문자열 ID를 Long 범위의 양수로 변환
    static long id(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 요청 경로를 보존하는 공통 입력 오류 생성
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message))
        );
    }
    private record Details(
            String name, // 변경 시점의 과정 이름
            Integer capacity // 변경 시점의 정원, null은 미지정
    ) {
    }

    private record DetailChange(
            Details details, // 변경 후 이름·정원
            UserRoleType actorRole // 실제 처리 역할
    ) {
    }

}
