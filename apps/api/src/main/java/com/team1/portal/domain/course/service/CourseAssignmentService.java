package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.ReplaceCourseAssigneesRequest;
import com.team1.portal.domain.course.dto.ReplaceEndedCourseAssigneesRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import tools.jackson.databind.ObjectMapper;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseAssignmentService {
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final AreaRepository areas;
    private final CourseAssignmentPolicy policy;
    private final UserRepository users;
    private final TaskRepository tasks;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final EntityManager entityManager;

    // 전체 조회 권한을 확인한 뒤 현재 배정과 과정 version만 반환하며 아무 배정도 변경하지 않음
    public CourseAssignmentResponse context(AuthResponse.UserInfo user, String courseId) {
        policy.requireActive(user);
        long id = id(courseId);
        var course = courses.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id));
        var access = policy.access(user, course, current, areas.findAll(), true);
        return response(course, current, access, today());
    }

    // 전체 조회 권한과 별개로 실제 추가·삭제할 배정의 권한·후보를 검증해 일반 교체
    @Transactional
    public CourseAssignmentResponse.Updated replace(
            AuthResponse.UserInfo user, // 현재 관리자 또는 허용 범위 리더
            String courseId, // 교체할 과정
            ReplaceCourseAssigneesRequest request // 현재 과정 버전·전체 배정
    ) {
        return replace(user, courseId, request.version(), request.assignees(), false, null);
    }

    // 종료 과정은 관리자만 필수 사유를 남기고 실제 배정이 바뀌는 경우에 교체
    @Transactional
    public CourseAssignmentResponse.Updated replaceEnded(
            AuthResponse.UserInfo user, // 실제 처리 관리자
            String courseId, // 이미 종료된 과정
            ReplaceEndedCourseAssigneesRequest request // 현재 버전·전체 배정·필수 사유
    ) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return replace(user, courseId, request.version(), request.assignees(), true, request.reason());
    }

    // 먼저 전체 차이를 검증하고 정상 기존 행은 유지한 채 차집합만 원자적으로 반영
    private CourseAssignmentResponse.Updated replace(
            AuthResponse.UserInfo user, // 현재 처리자
            String courseId, // 과정 ID
            long version, // 요청 과정 버전
            List<CourseAssignees> input, // 생략 영역까지 해제하는 전체 목록
            boolean endedException, // 관리자 종료 과정 예외인지 여부
            String reason // 종료 예외 사유, 일반 변경은 null
    ) {
        policy.requireActive(user);
        var course = courses.findLockedById(id(courseId))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId()));
        var allAreas = areas.findAll();
        var access = policy.access(user, course, current, allAreas);
        LocalDate today = today();
        boolean ended = course.getEndDate().isBefore(today);
        if (course.getVersion() != version || ended != endedException) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var byArea = allAreas.stream().collect(Collectors.toMap(Area::getId, value -> value));
        var wanted = normalize(input, byArea);
        var old = current.stream().collect(Collectors.toMap(
                value -> new Key(value.getArea().getId(), value.getUser().getId()), value -> value));
        Set<Key> wantedKeys = wanted.values().stream().flatMap(value -> value.userIds().stream()
                .map(userId -> new Key(value.area().getId(), userId))).collect(Collectors.toSet());
        var removed = current.stream().filter(value -> !wantedKeys.contains(
                new Key(value.getArea().getId(), value.getUser().getId()))).toList();
        var changedAreas = new HashSet<Long>();
        removed.forEach(value -> changedAreas.add(value.getArea().getId()));
        wantedKeys.stream().filter(key -> !old.containsKey(key)).forEach(key -> changedAreas.add(key.areaId()));
        if (changedAreas.isEmpty()) {
            if (endedException) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            var response = response(course, current, access, today);
            return new CourseAssignmentResponse.Updated(response.course(), response.permissions(),
                    new CourseAssignmentResponse.AssignmentChange(0, 0));
        }
        var added = new ArrayList<CourseAssignee>();
        for (Long areaId : changedAreas.stream().sorted().toList()) {
            var area = byArea.get(areaId);
            var value = wanted.getOrDefault(areaId, new AreaInput(area, List.of(), "assignees"));
            var addedIds = value.userIds().stream().filter(userId -> !old.containsKey(new Key(areaId, userId))).toList();
            if (!access.admin()) {
                var dropped = removed.stream().filter(row -> row.getArea().getId().equals(areaId)).toList();
                if (!area.isActive() || !access.processingAreaIds().contains(areaId) || dropped.isEmpty()
                        || dropped.stream().anyMatch(row -> row.getUser().getStatus() != UserStatus.INACTIVE)) {
                    throw new BusinessException(ErrorCode.ACCESS_DENIED);
                }
            }
            if (!addedIds.isEmpty() && !area.isActive()) {
                throw invalid(value.field(), "새 담당자는 활성 영역에만 배정할 수 있습니다.");
            }
            var candidates = eligible(course, areaId, access.admin() ? addedIds : value.userIds());
            if (!candidates.keySet().containsAll(addedIds)) {
                throw invalid(value.field() + ".userIds", "같은 조직·영역의 활성 담당자만 새로 배정할 수 있습니다.");
            }
            if (!access.admin() && candidates.isEmpty()) {
                throw invalid(value.field() + ".userIds", "리더가 교체하는 영역에는 정상 후보가 한 명 이상 남아야 합니다.");
            }
            addedIds.forEach(userId -> added.add(new CourseAssignee(course, area, candidates.get(userId))));
        }
        var before = CourseResponse.groupedAssignments(current);
        var after = new ArrayList<>(current.stream().filter(value -> wantedKeys.contains(
                new Key(value.getArea().getId(), value.getUser().getId()))).toList());
        after.addAll(added);
        var actor = users.findById(id(user.id(), "userId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (courses.incrementAssignmentVersion(course.getId(), course.getVersion()) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        entityManager.refresh(course);
        int changedTaskCount = (int) tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(task -> "TODO".equals(task.getStatus()) && changedAreas.contains(task.getArea().getId())).count();
        if (!removed.isEmpty()) {
            assignments.deleteAll(removed);
            assignments.flush();
        }
        assignments.saveAllAndFlush(added);
        var counts = new CourseAssignmentResponse.AssignmentChange(changedAreas.size(), changedTaskCount);
        var data = new AssignmentData(CourseResponse.groupedAssignments(after),
                access.admin() ? UserRoleType.ADMIN : UserRoleType.LEADER, reason, counts);
        audits.saveAndFlush(new AuditLog(actor,
                endedException ? "COURSE_ENDED_ASSIGNMENTS_UPDATE" : "COURSE_ASSIGNMENTS_UPDATE", "COURSE", course.getId(),
                mapper.writeValueAsString(before), mapper.writeValueAsString(data),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        var response = response(course, after, access, today);
        return new CourseAssignmentResponse.Updated(response.course(), response.permissions(), counts);
    }

    // 중복 영역·사용자를 거부하고 ID 순 집합으로 정규화
    private static Map<Long, AreaInput> normalize(List<CourseAssignees> input, Map<Long, Area> areas) {
        var result = new LinkedHashMap<Long, AreaInput>();
        for (int index = 0; index < input.size(); index++) {
            var row = input.get(index);
            String field = "assignees[" + index + "]";
            long areaId = id(row.areaId(), field + ".areaId");
            Area area = areas.get(areaId);
            if (area == null || result.containsKey(areaId)) {
                throw invalid(field + ".areaId", "등록된 영역을 중복 없이 지정해 주세요.");
            }
            var ids = new HashSet<Long>();
            for (String value : row.userIds()) {
                if (!ids.add(id(value, field + ".userIds"))) {
                    throw invalid(field + ".userIds", "같은 영역의 담당자는 중복될 수 없습니다.");
                }
            }
            result.put(areaId, new AreaInput(area, ids.stream().sorted().toList(), field));
        }
        return result;
    }

    // 신규 후보와 리더 교체 후 정상 후보를 같은 DB 조건으로 검사
    private Map<Long, User> eligible(Course course, Long areaId, List<Long> ids) {
        var result = new HashMap<Long, User>();
        for (int offset = 0; offset < ids.size(); offset += 1000) {
            users.findEligibleAssignees(ids.subList(offset, Math.min(offset + 1000, ids.size())),
                            course.getOrgUnit().getId(), areaId, UserStatus.ACTIVE, UserRoleType.ASSIGNEE)
                    .forEach(user -> result.put(user.getId(), user));
        }
        return result;
    }

    // 현재 배정으로 처리 가능 범위를 계산해 조회·교체 후 응답에 재사용
    private static CourseAssignmentResponse response(
            Course course, // 저장 후 현재 과정
            List<CourseAssignee> current, // 현재 전체 배정
            CourseAssignmentPolicy.Access access, // 확인한 역할·처리 범위
            LocalDate today // 요청에 고정한 KST 날짜
    ) {
        boolean ended = course.getEndDate().isBefore(today);
        boolean archived = course.getDeletedAt() != null;
        boolean replaceable = access.admin() || current.stream().anyMatch(value -> value.getArea().isActive()
                && value.getUser().getStatus() == UserStatus.INACTIVE
                && access.processingAreaIds().contains(value.getArea().getId()));
        return new CourseAssignmentResponse(
                new CourseAssignmentResponse.CourseInfo(
                        course.getId().toString(), course.getBusiness().getId().toString(),
                        course.getOrgUnit().getId().toString(), course.getOrgUnit().getName(), course.getVersion(),
                        ended || archived, CourseResponse.groupedAssignments(current)
                ),
                new CourseAssignmentResponse.Permissions(
                        !archived && !ended && replaceable, !archived && ended && access.admin()
                )
        );
    }

    // 현재 요청에 고정한 KST 오늘 계산
    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    }

    // 과정 ID 입력의 기존 공통 필드명 유지
    private static long id(String value) {
        return id(value, "courseId");
    }

    // 양의 정수 ID와 Long 범위를 검사해 해당 요청 필드로 안내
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

    // 잘못된 전체 배정 요청을 공통 400 필드 오류로 반환
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record Key(Long areaId, Long userId) {
    }

    private record AreaInput(
            Area area, // 등록된 대상 영역
            List<Long> userIds, // 중복 검사 후 정렬한 사용자 ID
            String field // 원래 요청 배열 위치
    ) {
    }

    private record AssignmentData(
            List<CourseResponse.AreaAssignees> assignees, // 교체 후 현재 배정
            UserRoleType actorRole, // 실제 처리 역할
            String reason, // 관리자 종료 과정 예외 사유, 일반 교체는 null
            CourseAssignmentResponse.AssignmentChange assignmentChange // 실제 변경 영역·업무 수
    ) {
    }

}
