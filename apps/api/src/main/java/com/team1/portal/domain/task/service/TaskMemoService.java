package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskMemoResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.task.repository.TaskMemoRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskMemoService {
    private final TaskRepository tasks;
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final TaskMemoRepository memos;
    private final UserRepository users;
    private final TaskReadService reads;
    private final TaskReadPolicy policy;
    private final Clock clock;

    public record CreatedMemo(
            TaskMemoResponse response, // 생성 또는 기존 메모 응답
            boolean created // 최초 저장이면 201, 재전송이면 200
    ) {
    }

    // 과정→업무 잠금 후 현재 권한·UUID를 검사해 상태 변경 없이 메모만 저장
    @Transactional
    public CreatedMemo add(AuthResponse.UserInfo user, String taskId, CreateTaskMemoRequest request) {
        policy.requireActive(user);
        long id = parseId(taskId);
        long courseId = tasks.findCourseId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var role = writingRole(user, task);
        var previous = memos.findByRequestId(request.requestId());
        if (previous.isPresent()) {
            if (!previous.get().matches(id, Long.valueOf(user.id()), request)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            // 완료·확인 재전송과 같이 현재 조회 권한도 유지되는 경우만 기존 결과 반환
            reads.detail(user, taskId);
            return new CreatedMemo(new TaskMemoResponse(info(previous.get())), false);
        }
        requireAlways(task);
        if (task.isSuperseded() || task.getCourse().getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var memo = new TaskMemo(id, users.getReferenceById(Long.valueOf(user.id())), role, request, clock.instant());
        try {
            memos.saveAndFlush(memo);
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "task_memos_request_id_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        return new CreatedMemo(new TaskMemoResponse(info(memo)), true);
    }

    // 상세와 같은 현재 조회 권한을 검사하고 메모 페이지 반환
    public TaskMemoResponse.MemoPage list(AuthResponse.UserInfo user, String taskId, TaskActionQuery query) {
        policy.requireActive(user);
        query.validateOffset();
        reads.detail(user, taskId);
        long id = parseId(taskId);
        requireAlways(tasks.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND)));
        var page = memos.findByTaskIdOrderByCreatedAtDescIdDesc(id, PageRequest.of(query.page(), query.size()));
        return new TaskMemoResponse.MemoPage(page.getContent().stream().map(TaskMemoService::info).toList(),
                query.page(), query.size(), page.getTotalElements(), page.getTotalPages());
    }

    // 관리자·범위 내 리더·현재 배정 담당자 순으로 작성 역할 결정
    private UserRoleType writingRole(AuthResponse.UserInfo user, Task task) {
        if (user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return UserRoleType.ADMIN;
        }
        String orgId = task.getCourse().getOrgUnit().getId().toString();
        String areaId = task.getArea().getId().toString();
        boolean closed = task.getCourse().getOrgUnit().isClosed();
        for (var role : user.roles()) {
            if (role.role() == UserRoleType.LEADER
                    && (closed || (role.leaderType() == LeaderType.ORG_UNIT
                    && role.orgUnit() != null && role.orgUnit().id().equals(orgId))
                    || (role.leaderType() == LeaderType.AREA
                    && role.area() != null && role.area().id().equals(areaId)))) {
                return UserRoleType.LEADER;
            }
        }
        boolean assignee = user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ASSIGNEE
                && role.orgUnit() != null && role.orgUnit().id().equals(orgId));
        if (!closed && assignee && assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(
                List.of(task.getCourse().getId())).stream().anyMatch(link ->
                link.getArea().getId().equals(task.getArea().getId())
                        && link.getUser().getId().toString().equals(user.id()))) {
            return UserRoleType.ASSIGNEE;
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }

    // 일반 업무의 완료 메모와 상시 메모 사용을 구분
    private static void requireAlways(Task task) {
        if (task.getReferenceTypeSnapshot() != ReferenceType.ALWAYS) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 내부 요청 UUID 대신 현재 작성자 이름과 작성 당시 역할 반환
    private static TaskMemoResponse.MemoInfo info(TaskMemo memo) {
        return new TaskMemoResponse.MemoInfo(memo.getId().toString(), memo.getTaskId().toString(),
                memo.getContent(), new TaskMemoResponse.ActorInfo(memo.getActor().getId().toString(),
                memo.getActor().getName(), memo.getActorRole()), memo.getCreatedAt());
    }

    // ID 형식과 Long 범위를 저장 전에 검증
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
