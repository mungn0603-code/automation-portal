package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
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

import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TaskCompletionService {
    private final TaskRepository tasks;
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final TaskActionRepository actions;
    private final TaskReadPolicy readPolicy;
    private final TaskReadService reads;
    private final Clock clock;
    private final ObjectMapper mapper;

    // 과정→업무 순서로 잠그고 완료 상태·요청 중복·처리 이력을 한 트랜잭션으로 저장
    @Transactional
    public TaskResponse complete(AuthResponse.UserInfo user, String taskId, CompleteTaskRequest request) {
        readPolicy.requireActive(user);
        long id = parseId(taskId);
        long courseId = tasks.findCourseId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var role = completionRole(user, task);
        var previous = actions.findByRequestId(request.requestId());
        if (previous.isPresent()) {
            if (!previous.get().matchesCompletion(id, Long.valueOf(user.id()), request)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            return reads.detail(user, taskId);
        }
        if (task.getCourse().getDeletedAt() != null || task.isSuperseded()
                || task.getReferenceTypeSnapshot() == ReferenceType.ALWAYS
                || !"TODO".equals(task.getStatus()) || task.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var snapshot = reads.detail(user, taskId).task();
        task.complete();
        try {
            // flush로 version과 JDBC 이력 조회에 필요한 저장 결과를 확정
            tasks.flush();
            actions.saveAndFlush(new TaskAction(
                    id, Long.valueOf(user.id()), role, request,
                    mapper.writeValueAsString(snapshot), clock.instant()
            ));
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

    // 관리자·범위 내 리더·현재 배정 담당자 순으로 실제 완료 역할 결정
    private UserRoleType completionRole(AuthResponse.UserInfo user, Task task) {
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
        if (!closed && user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ASSIGNEE
                && role.orgUnit() != null && role.orgUnit().id().equals(orgId))) {
            var links = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
                    List.of(task.getCourse().getId()));
            if (links.stream().anyMatch(link -> link.getArea().getId().equals(task.getArea().getId())
                    && link.getUser().getId().toString().equals(user.id()))) {
                return UserRoleType.ASSIGNEE;
            }
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }

    // 경로 ID 형식·Long 범위를 입력 오류로 변환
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
