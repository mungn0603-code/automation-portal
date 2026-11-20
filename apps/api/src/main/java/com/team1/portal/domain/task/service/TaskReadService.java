package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.document.repository.DocumentRepository;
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
import org.springframework.data.domain.Pageable;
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
import java.util.TreeSet;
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
    private final DocumentRepository documents;

    // 권한·조회 조건을 DB 페이지 조회 전에 적용하고 현재 배정·처리자를 일괄 연결
    public TaskResponse.TaskPage list(AuthResponse.UserInfo user, TaskQuery query) {
        policy.requireActive(user);
        query.validateFilters();
        if (!businesses.existsById(Long.valueOf(query.businessId()))) {
            throw invalid("businessId", "존재하는 사업을 선택해 주세요.");
        }
        return page(user,
                policy.visibleTo(user, query.scope()).and(filters(query)),
                PageRequest.of(query.page(), query.size())
        );
    }

    // 목록·홈에서 각자의 권한 조건을 적용한 페이지를 같은 업무 응답으로 변환한다.
    public TaskResponse.TaskPage page(
            AuthResponse.UserInfo user, // 현재 사용자와 mine 표시 기준
            Specification<Task> authorizedFilter, // 호출 서비스에서 권한까지 포함한 조회 조건
            Pageable pageable // 정렬·페이지 조건
    ) {
        var result = tasks.findAll(authorizedFilter, pageable);
        return new TaskResponse.TaskPage(
                infos(user, result.getContent()),
                pageable.getPageNumber(), pageable.getPageSize(), result.getTotalElements(), result.getTotalPages()
        );
    }

    // 같은 트랜잭션에서 동일한 권한 조건으로 집계한 전체 건수를 재사용한다.
    public TaskResponse.TaskPage pageWithTotal(
            AuthResponse.UserInfo user, // 현재 사용자와 mine 표시 기준
            Specification<Task> authorizedFilter, // 전체 건수에 사용한 권한·업무 조건
            Pageable pageable, // 정렬·페이지 조건
            long total // 같은 조회 시점의 전체 건수
    ) {
        var items = pageable.getOffset() >= total ? List.<TaskResponse.TaskInfo>of()
                : infos(user, tasks.findBy(authorizedFilter.and((root, query, cb) -> {
                    root.fetch("course").fetch("orgUnit");
                    root.fetch("area");
                    root.fetch("business");
                    return cb.conjunction();
                }), query -> query.slice(pageable)).getContent());
        int totalPages = Math.toIntExact((total + pageable.getPageSize() - 1) / pageable.getPageSize());
        return new TaskResponse.TaskPage(items, pageable.getPageNumber(), pageable.getPageSize(), total, totalPages);
    }

    // 홈의 다음 업무도 현재 공동 담당자·실제 처리자를 한 번에 연결한다.
    public List<TaskResponse.TaskInfo> infos(AuthResponse.UserInfo user, List<Task> selected) {
        var context = loadContext(selected);
        return selected.stream().map(task -> toInfo(task, user, context)).toList();
    }

    // 기본 목록에서 제외된 보관·대체 업무도 상세의 역할·범위 검사 후 조회
    public TaskResponse detail(AuthResponse.UserInfo user, String taskId) {
        var authorized = readableTask(user, taskId);
        var task = authorized.task();
        var context = new ReadContext(
                groupAssignments(authorized.assignments()),
                groupActions(List.of(task.getId())),
                visibleDocuments(List.of(task))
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

    // ID·계정 상태를 검사하고 현재 조회 권한이 있는 업무와 배정을 반환
    AuthorizedTask readableTask(AuthResponse.UserInfo user, String taskId) {
        policy.requireActive(user);
        long id = TaskServiceSupport.parseTaskId(taskId);
        var task = tasks.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return readableTask(user, task);
    }

    // 이미 잠금 조회한 업무도 다시 조회하지 않고 같은 배정·보관 권한 검사 적용
    AuthorizedTask readableTask(AuthResponse.UserInfo user, Task task) {
        policy.requireActive(user);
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
            if (input.tagId() != null) {
                var tags = root.<Task, Long, String>joinMap("tagNamesSnapshot");
                filters.add(cb.equal(tags.key(), Long.valueOf(input.tagId())));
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
            return new ReadContext(Map.of(), Map.of(), Map.of());
        }
        var courseIds = page.stream().map(value -> value.getCourse().getId()).distinct().toList();
        var links = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(courseIds);
        return new ReadContext(
                groupAssignments(links),
                groupActions(page.stream().map(Task::getId).toList()),
                visibleDocuments(page)
        );
    }

    // 업무에 연결된 문서만 사업별로 묶어 현재 공개 제목을 일괄 조회한다.
    private Map<Long, Map<Long, String>> visibleDocuments(List<Task> selected) {
        Map<Long, Set<Long>> ids = new HashMap<>();
        for (var task : selected) {
            if (!task.getDocumentIds().isEmpty()) {
                ids.computeIfAbsent(task.getBusiness().getId(), ignored -> new TreeSet<>())
                        .addAll(task.getDocumentIds());
            }
        }
        Map<Long, Map<Long, String>> result = new HashMap<>();
        ids.forEach((businessId, documentIds) -> result.put(businessId,
                documents.visibleTitles(businessId, List.copyOf(documentIds), false)));
        return result;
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
    private TaskResponse.TaskInfo toInfo(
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
                task.getCourse().getOrgUnit().getId().toString(),
                task.getCourse().getOrgUnit().getName(),
                task.getCourse().getOrgUnit().isClosed(),
                task.getArea().getId().toString(),
                task.getArea().getName(),
                assignees,
                task.isSuperseded() || task.getCourse().getDeletedAt() != null,
                task.getSupersededByTaskId() == null ? null : task.getSupersededByTaskId().toString(),
                task.getTitleSnapshot(),
                task.getPerformerSnapshot(),
                task.getSystemNameSnapshot(),
                task.getDisplayTextSnapshot(),
                task.getTagNamesSnapshot().entrySet().stream().sorted(Map.Entry.comparingByKey())
                        .map(entry -> new TaskResponse.TagInfo(entry.getKey().toString(), entry.getValue())).toList(),
                task.getDocumentIds().stream().sorted().map(id -> {
                    String title = context.documents().getOrDefault(task.getBusiness().getId(), Map.of()).get(id);
                    return new TaskResponse.DocumentInfo(id.toString(), title, title != null);
                }).toList(),
                task.getPhaseSnapshot(),
                task.getReferenceTypeSnapshot(),
                task.isRequiresReviewSnapshot(),
                policy.canReviewInArea(user, task.getCourse(), task.getArea()),
                policy.canReview(user, task),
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

    record AuthorizedTask(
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
            Map<Long, Map<String, CurrentAction>> actions, // 할 일별 유효 완료·확인
            Map<Long, Map<Long, String>> documents // 사업별 현재 열람 가능한 문서 제목
    ) {
    }
}
