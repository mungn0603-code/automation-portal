package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.BulkReviewTaskRequest;
import com.team1.portal.domain.task.dto.BulkReviewTaskResponse;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.repository.TaskActionRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class TaskReviewService {
    private final TaskRepository tasks;
    private final CourseRepository courses;
    private final TaskActionRepository actions;
    private final TaskReadPolicy readPolicy;
    private final TaskReadService reads;
    private final Clock clock;

    // 완료와 같은 과정→업무 잠금 순서로 확인 상태·버전·이력을 함께 저장
    @Transactional
    public TaskResponse review(AuthResponse.UserInfo user, String taskId, ReviewTaskRequest request) {
        readPolicy.requireActive(user);
        long id = TaskServiceSupport.parseTaskId(taskId);
        long courseId = tasks.findCourseId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        reviewLocked(user, id, task, request);
        return reads.detail(user, taskId);
    }

    // 잠금이 확보된 업무의 권한·재전송·상태를 검사하고 확인 이력을 저장한다.
    private void reviewLocked(AuthResponse.UserInfo user, long id, Task task, ReviewTaskRequest request) {
        var role = reviewRole(user, task);
        var previous = actions.findByRequestId(request.requestId());
        if (previous.isPresent()) {
            if (!previous.get().matchesReview(id, Long.valueOf(user.id()), request)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            return;
        }
        if (task.getCourse().getDeletedAt() != null || task.isSuperseded()
                || task.getReferenceTypeSnapshot() == ReferenceType.ALWAYS
                || !task.isRequiresReviewSnapshot() || !"DONE".equals(task.getStatus())
                || task.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        task.review();
        try {
            tasks.flush();
            actions.saveAndFlush(TaskAction.review(id, Long.valueOf(user.id()), role, request, clock.instant()));
        } catch (DataIntegrityViolationException exception) {
            if (TaskServiceSupport.isConstraintViolation(exception, "task_action_logs_request_id_key")) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            throw exception;
        }
    }

    // 모든 과정 잠금을 ID순으로 먼저 획득하고 한 트랜잭션에서 선택 업무를 확인한다.
    @Transactional
    public BulkReviewTaskResponse reviewBulk(AuthResponse.UserInfo user, BulkReviewTaskRequest request) {
        readPolicy.requireActive(user);
        request.validateItems();
        var courseItems = new TreeMap<Long, Integer>();
        for (int index = 0; index < request.items().size(); index++) {
            var item = request.items().get(index);
            long courseId = forItem(index, () -> {
                long id = TaskServiceSupport.parseTaskId(item.taskId());
                return tasks.findCourseId(id)
                        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
            });
            courseItems.putIfAbsent(courseId, index);
        }
        for (var entry : courseItems.entrySet()) {
            forItem(entry.getValue(), () -> courses.findLockedById(entry.getKey())
                    .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND)));
        }
        var selected = new ArrayList<Task>();
        for (int index = 0; index < request.items().size(); index++) {
            var item = request.items().get(index);
            var task = forItem(index, () -> {
                long id = TaskServiceSupport.parseTaskId(item.taskId());
                var locked = tasks.findLockedById(id)
                        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
                reviewLocked(user, id, locked, item.reviewRequest());
                if (!readPolicy.canRead(user, locked.getCourse(), locked.getArea(), false, false)) {
                    throw new BusinessException(ErrorCode.ACCESS_DENIED);
                }
                return locked;
            });
            selected.add(task);
        }
        return new BulkReviewTaskResponse(reads.infos(user, selected));
    }

    // 업무별 오류의 상태·코드를 유지하고 요청에서 실패한 항목의 위치를 전달한다.
    private <T> T forItem(int index, Supplier<T> operation) {
        try {
            return operation.get();
        } catch (BusinessException exception) {
            throw new BusinessException(exception.getErrorCode(), List.of(
                    new ErrorResponse.FieldError("items[" + index + "]", exception.getMessage())
            ));
        }
    }

    // 관리자 우선, 조직 리더는 지정 조직·영역 리더는 지정 영역에서만 확인 허용
    private UserRoleType reviewRole(AuthResponse.UserInfo user, Task task) {
        if (user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return UserRoleType.ADMIN;
        }
        if (readPolicy.canProcessAsLeader(user, task)) {
            return UserRoleType.LEADER;
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }
}
