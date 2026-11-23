package com.team1.portal.domain.task.service;

import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.repository.TaskActionRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class TaskCancellationService {
    private final TaskRepository tasks;
    private final CourseRepository courses;
    private final TaskActionRepository actions;
    private final TaskReadPolicy policy;
    private final TaskReadService reads;
    private final TaskCancellationDeadlineService deadlines;
    private final TaskRecalculationService recalculation;
    private final Clock clock;
    private final TemplateManagementLock calendarLock;

    // 완료와 연결된 확인을 원래 처리 역할별로 검사하고 한 번에 취소
    @Transactional
    public TaskResponse cancelCompletion(AuthResponse.UserInfo user, String taskId, CancelTaskRequest request) {
        return cancel(user, taskId, request, true);
    }

    // 완료 기록과 마감을 유지하고 유효한 확인만 취소
    @Transactional
    public TaskResponse cancelReview(AuthResponse.UserInfo user, String taskId, CancelTaskRequest request) {
        return cancel(user, taskId, request, false);
    }

    // 공통 잠금·재전송·상태·원래 역할을 확인한 뒤 취소 상태와 이력 저장
    private TaskResponse cancel(
            AuthResponse.UserInfo user, // 현재 인증·역할 정보
            String taskId, // 취소할 업무 경로 ID
            CancelTaskRequest request, // 최초 버전·UUID·대상 원본·메모
            boolean completion // true면 완료와 연결 확인, false면 확인만 취소
    ) {
        policy.requireActive(user);
        long id = TaskServiceSupport.parseTaskId(taskId);
        long targetId = request.targetId();
        if (completion) {
            calendarLock.forGeneration();
        }
        long courseId = tasks.findCourseId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var role = cancellationRole(user, task);
        String kind = completion ? "CANCEL_COMPLETION" : "CANCEL_REVIEW";
        var previous = actions.findByRequestId(request.requestId());
        if (previous.isPresent()) {
            var original = previous.get();
            if (!original.matchesCancellation(kind, id, Long.valueOf(user.id()), request)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            requireCancellationRole(role, originalTarget(original, id));
            for (var linked : actions.findAllByCausedByActionLogId(original.getId())) {
                requireCancellationRole(role, originalTarget(linked, id));
            }
            return reads.detail(user, taskId);
        }
        if (task.getCourse().getDeletedAt() != null || task.isSuperseded()
                || task.getReferenceTypeSnapshot() == ReferenceType.ALWAYS
                || task.getVersion() != request.version()
                || (completion ? !List.of("DONE", "REVIEWED").contains(task.getStatus())
                : !"REVIEWED".equals(task.getStatus()))) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var requestedTarget = actions.findById(targetId)
                .filter(action -> action.getTaskId().equals(id))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var target = current(id, completion ? "COMPLETE" : "REVIEW");
        if (target == null || !target.getId().equals(requestedTarget.getId())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        requireCancellationRole(role, target);
        TaskAction linkedReview = null;
        if (completion && "REVIEWED".equals(task.getStatus())) {
            linkedReview = current(id, "REVIEW");
            if (linkedReview == null) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            requireCancellationRole(role, linkedReview);
        }
        // 계산 실패 시 상태·이력 모두 그대로 두며 당시 완료 스냅샷은 수정하지 않음
        if (completion && task.getTemplate().getReferenceType() != task.getReferenceTypeSnapshot()) {
            cancelAfterReferenceTransition(task, courseId);
        } else if (completion) {
            var recalculated = deadlines.calculate(task);
            var sibling = recalculated.cycle() == null
                    ? tasks.findLiveSingleSibling(courseId, task.getTemplate().getId(), id)
                    : tasks.findLiveMonthlySibling(courseId, task.getTemplate().getId(), id,
                            recalculated.cycle().startDate(), recalculated.cycle().endDate());
            if (sibling.isPresent()) {
                task.cancelCompletionAsSuperseded(sibling.get().getId());
            } else if (!Objects.equals(task.getArea().getId(), task.getTemplate().getArea().getId())) {
                task.cancelCompletionAsRetired();
                if (task.getTemplate().isActive()) {
                    tasks.flush();
                    tasks.saveAndFlush(new Task(
                            task.getCourse(),
                            task.getTemplate(),
                            recalculated.occurrence(),
                            recalculated.cycle(),
                            recalculated.offset(),
                            recalculated.deadline()
                    ));
                }
            } else {
                task.cancelCompletion(recalculated.offset(), recalculated.occurrence(),
                        recalculated.cycle(), recalculated.deadline());
                if (!task.getTemplate().isActive()) {
                    task.supersede();
                }
            }
        } else {
            task.cancelReview();
        }
        var now = clock.instant();
        try {
            tasks.flush();
            var cancellation = actions.saveAndFlush(TaskAction.cancel(
                    target, Long.valueOf(user.id()), role, request, null, now));
            if (linkedReview != null) {
                actions.saveAndFlush(TaskAction.cancel(
                        linkedReview, Long.valueOf(user.id()), role, request, cancellation.getId(), now));
            }
        } catch (DataIntegrityViolationException exception) {
            if (TaskServiceSupport.isConstraintViolation(exception, "task_action_logs_request_id_key")) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            throw exception;
        }
        return reads.detail(user, taskId);
    }

    // 이전 기준의 완료를 대체 보존하고 현재 발생분을 재구성하며 유일한 후속 업무만 연결한다.
    private void cancelAfterReferenceTransition(Task task, long courseId) {
        task.cancelCompletionAsRetired();
        tasks.flush();
        recalculation.recalculateTemplate(courseId, task.getTemplate());
        var successors = tasks.findAllLockedByCourseId(courseId).stream()
                .filter(value -> value.getTemplate().getId().equals(task.getTemplate().getId())
                        && value.getReferenceTypeSnapshot() == task.getTemplate().getReferenceType())
                .toList();
        if (successors.size() == 1) {
            task.linkSupersededTask(successors.getFirst().getId());
        }
    }

    // 같은 업무의 현재 유효한 완료·확인 원본만 선택
    private TaskAction current(long taskId, String action) {
        return actions.findCurrent(taskId, action).stream().findFirst().orElse(null);
    }

    // 재전송에서도 다른 업무 원본을 참조하지 않고 원래 처리 역할 확인
    private TaskAction originalTarget(TaskAction cancellation, long taskId) {
        var target = actions.findById(cancellation.getTargetActionLogId())
                .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT));
        if (!target.getTaskId().equals(taskId)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return target;
    }

    // 담당자 원본은 범위 내 리더·관리자, 리더·관리자 원본은 관리자만 취소
    private static void requireCancellationRole(UserRoleType role, TaskAction original) {
        if (role != UserRoleType.ADMIN
                && (role != UserRoleType.LEADER || original.getActorRole() != UserRoleType.ASSIGNEE)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 취소 대상 범위는 확인 처리 범위와 같고 열람 권한만으로는 변경하지 못함
    private UserRoleType cancellationRole(AuthResponse.UserInfo user, Task task) {
        if (user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return UserRoleType.ADMIN;
        }
        if (policy.canProcessAsLeader(user, task)) {
            return UserRoleType.LEADER;
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }
}
