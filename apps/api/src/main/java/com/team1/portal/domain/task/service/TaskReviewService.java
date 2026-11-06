package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.repository.TaskActionRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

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
        long id = parseId(taskId);
        long courseId = tasks.findCourseId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var role = reviewRole(user, task);
        var previous = actions.findByRequestId(request.requestId());
        if (previous.isPresent()) {
            if (!previous.get().matchesReview(id, Long.valueOf(user.id()), request)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            return reads.detail(user, taskId);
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
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "task_action_logs_request_id_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        return reads.detail(user, taskId);
    }

    // 관리자 우선, 조직 리더는 지정 조직·영역 리더는 지정 영역에서만 확인 허용
    private static UserRoleType reviewRole(AuthResponse.UserInfo user, Task task) {
        if (user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return UserRoleType.ADMIN;
        }
        String orgId = task.getCourse().getOrgUnit().getId().toString();
        String areaId = task.getArea().getId().toString();
        boolean closed = task.getCourse().getOrgUnit().isClosed();
        for (var role : user.roles()) {
            if (role.role() != UserRoleType.LEADER) {
                continue;
            }
            if (closed || (role.leaderType() == LeaderType.ORG_UNIT
                    && role.orgUnit() != null && role.orgUnit().id().equals(orgId))
                    || (role.leaderType() == LeaderType.AREA
                    && role.area() != null && role.area().id().equals(areaId))) {
                return UserRoleType.LEADER;
            }
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }

    // 양의 정수 경로 ID와 Long 범위를 검증
    private static long parseId(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("taskId", "양의 정수 ID를 입력해 주세요.")));
        }
    }
}
