package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskActionReadRepository.CurrentAction;
import com.team1.portal.domain.task.repository.TaskActionReadRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskReadService {
    private final TaskRepository tasks;
    private final CourseAssigneeRepository assignments;
    private final BusinessRepository businesses;
    private final TaskActionReadRepository actions;
    private final TaskReadPolicy policy;

    // 권한·조회 조건을 DB 페이지 조회 전에 적용하고 현재 배정·처리자를 일괄 연결
    public TaskResponse.TaskPage list(AuthResponse.UserInfo user, TaskQuery query) {
        policy.requireActive(user);
        query.validateFilters();
        if (!businesses.existsById(Long.valueOf(query.businessId()))) {
            throw invalid("businessId", "존재하는 사업을 선택해 주세요.");
        }
        var result = tasks.findAll(
                policy.visibleTo(user, query.scope()).and(filters(query)),
                PageRequest.of(query.page(), query.size())
        );
        var context = loadContext(result.getContent());
        return new TaskResponse.TaskPage(
                result.getContent().stream().map(task -> toInfo(task, user, context)).toList(),
                query.page(), query.size(), result.getTotalElements(), result.getTotalPages()
        );
    }

    // 기본 목록에서 제외된 보관·대체 업무도 상세의 역할·범위 검사 후 조회
    public TaskResponse detail(AuthResponse.UserInfo user, String taskId) {
        var authorized = readableTask(user, taskId);
        var task = authorized.task();
        var context = new ReadContext(
                groupAssignments(authorized.assignments()), groupActions(List.of(task.getId()))
        );
        return new TaskResponse(toInfo(task, user, context));
    }

    // 상세와 같은 현재 조회 범위로 처리·취소 이력 페이지 조회
    public TaskActionResponse history(AuthResponse.UserInfo user, String taskId, TaskActionQuery query) {
        policy.requireActive(user);
        query.validateOffset();
        var authorized = readableTask(user, taskId);
        return actions.findHistory(authorized.task().getId(), query.page(), query.size());
    }

    // ID·계정 상태·현재 배정·보관 여부를 상세와 이력에서 공통 검사
    private AuthorizedTask readableTask(AuthResponse.UserInfo user, String taskId) {
        policy.requireActive(user);
        long id;
        try {
            if (taskId == null || !taskId.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            id = Long.parseLong(taskId);
        } catch (NumberFormatException exception) {
            throw invalid("taskId", "양의 정수 ID를 입력해 주세요.");
        }
        var task = tasks.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var courseAssignments = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
                List.of(task.getCourse().getId())
        );
        boolean assignedToCourse = courseAssignments.stream()
                .anyMatch(value -> value.getUser().getId().toString().equals(user.id()));
        boolean assignedToArea = courseAssignments.stream().anyMatch(value ->
                value.getArea().getId().equals(task.getArea().getId())
                        && value.getUser().getId().toString().equals(user.id()));
        if (!policy.canRead(user, task.getCourse(), task.getArea(), assignedToCourse, assignedToArea)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return new AuthorizedTask(task, courseAssignments);
    }

    // 상태·마감 필터와 null 마지막 정렬을 목록·건수에 공통 적용
    private static Specification<Task> filters(TaskQuery input) {
        return (root, query, cb) -> {
            var filters = new ArrayList<Predicate>();
            filters.add(cb.equal(root.get("business").get("id"), Long.valueOf(input.businessId())));
            filters.add(cb.isNull(root.get("course").get("deletedAt")));
            filters.add(cb.isFalse(root.get("superseded")));
            if (input.courseId() != null) {
                filters.add(cb.equal(root.get("course").get("id"), Long.valueOf(input.courseId())));
            }
            if (input.areaId() != null) {
                filters.add(cb.equal(root.get("area").get("id"), Long.valueOf(input.areaId())));
            }
            if (input.status() != null) {
                filters.add(cb.equal(root.get("status"), input.status()));
            }
            if (input.dueDateFrom() != null) {
                filters.add(cb.greaterThanOrEqualTo(root.get("dueDate"), input.dueDateFrom()));
            }
            if (input.dueDateTo() != null) {
                filters.add(cb.lessThanOrEqualTo(root.get("dueDate"), input.dueDateTo()));
            }
            if (query.getResultType() != Long.class && query.getResultType() != long.class) {
                query.orderBy(
                        cb.asc(cb.<Integer>selectCase().when(cb.isNull(root.get("dueDate")), 1).otherwise(0)),
                        cb.asc(root.get("dueDate")), cb.asc(root.get("id"))
                );
            }
            return cb.and(filters.toArray(Predicate[]::new));
        };
    }

    // 빈 페이지는 추가 조회 없이 반환하고 현재 페이지의 배정·유효 처리만 일괄 조회
    private ReadContext loadContext(List<Task> page) {
        if (page.isEmpty()) {
            return new ReadContext(Map.of(), Map.of());
        }
        var courseIds = page.stream().map(value -> value.getCourse().getId()).distinct().toList();
        var links = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(courseIds);
        return new ReadContext(groupAssignments(links), groupActions(page.stream().map(Task::getId).toList()));
    }

    // 현재 공동 담당자를 과정·영역별로 묶어 다른 영역 노출 방지
    private static Map<AssignmentKey, List<CourseAssignee>> groupAssignments(List<CourseAssignee> links) {
        return links.stream().collect(Collectors.groupingBy(value ->
                new AssignmentKey(value.getCourse().getId(), value.getArea().getId())));
    }

    // 최신순 조회에서 취소되지 않은 완료·확인 이력을 각각 선택
    private Map<Long, Map<String, CurrentAction>> groupActions(List<Long> ids) {
        Map<Long, Map<String, CurrentAction>> result = new HashMap<>();
        for (var action : actions.findCurrentActions(ids)) {
            result.computeIfAbsent(action.taskId(), key -> new HashMap<>()).putIfAbsent(action.action(), action);
        }
        return result;
    }

    // 저장된 스냅샷·현재 담당자·실제 처리자를 구분해 응답으로 변환
    private static TaskResponse.TaskInfo toInfo(
            Task task, // 저장된 할 일
            AuthResponse.UserInfo user, // 현재 사용자
            ReadContext context // 일괄 조회한 배정·유효 처리
    ) {
        var links = context.assignments().getOrDefault(
                new AssignmentKey(task.getCourse().getId(), task.getArea().getId()), List.of()
        );
        var assignees = links.stream().sorted(Comparator.comparing(value -> value.getUser().getId()))
                .map(value -> new TaskResponse.AssigneeInfo(
                        value.getUser().getId().toString(), value.getUser().getName(), value.getUser().getStatus()
                )).toList();
        boolean mine = assignees.stream().anyMatch(value -> value.id().equals(user.id()));
        var current = context.actions().getOrDefault(task.getId(), Map.of());
        var completion = "TODO".equals(task.getStatus()) ? null : current.get("COMPLETE");
        var review = "REVIEWED".equals(task.getStatus()) ? current.get("REVIEW") : null;
        var deadline = task.getDeadlineAdjustment();
        boolean always = task.getReferenceTypeSnapshot() == ReferenceType.ALWAYS;
        long shiftedDays = task.getRawDueDate() == null || task.getDueDate() == null ? 0
                : ChronoUnit.DAYS.between(task.getDueDate(), task.getRawDueDate());
        return new TaskResponse.TaskInfo(
                task.getId().toString(),
                task.getBusiness().getId().toString(),
                task.getCourse().getId().toString(),
                task.getCourse().getName(),
                task.getArea().getId().toString(),
                task.getArea().getName(),
                assignees,
                task.isSuperseded() || task.getCourse().getDeletedAt() != null,
                task.getSupersededByTaskId() == null ? null : task.getSupersededByTaskId().toString(),
                task.getTitleSnapshot(),
                task.getPerformerSnapshot(),
                task.getSystemNameSnapshot(),
                task.getDisplayTextSnapshot(),
                List.of(),
                List.of(),
                task.getPhaseSnapshot(),
                task.getReferenceTypeSnapshot(),
                task.isRequiresReviewSnapshot(),
                task.getOccurrenceNo(),
                task.getPeriodStart(),
                task.getPeriodEnd(),
                task.getRawDueDate(),
                task.getDueDate(),
                deadline == null ? (always ? Set.of() : null) : deadline.shiftReasons(),
                shiftedDays,
                deadline == null ? (always ? List.of() : null) : deadline.shiftDetails(),
                task.getStatus(),
                mine,
                actor(completion),
                completion == null ? null : completion.createdAt(),
                actor(review),
                review == null ? null : review.createdAt(),
                completion == null ? null : Long.toString(completion.id()),
                review == null ? null : Long.toString(review.id()),
                task.getVersion()
        );
    }

    // 실제 유효 처리자가 있을 때만 사용자 객체 반환
    private static TaskResponse.ActorInfo actor(CurrentAction action) {
        return action == null ? null : new TaskResponse.ActorInfo(Long.toString(action.actorId()), action.actorName());
    }

    // 요청 필드 경로를 유지하는 공통 입력 오류 생성
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record AuthorizedTask(
            Task task, // 현재 사용자에게 조회가 허용된 업무
            List<CourseAssignee> assignments // 권한 검사에 사용한 현재 과정 배정
    ) {
    }

    private record AssignmentKey(
            long courseId, // 과정 ID
            long areaId // 업무 영역 ID
    ) {
    }

    private record ReadContext(
            Map<AssignmentKey, List<CourseAssignee>> assignments, // 과정·영역별 현재 배정
            Map<Long, Map<String, CurrentAction>> actions // 할 일별 유효 완료·확인
    ) {
    }
}
