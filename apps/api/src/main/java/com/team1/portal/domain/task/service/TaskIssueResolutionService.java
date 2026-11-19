package com.team1.portal.domain.task.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.dto.ResolveTaskIssueRequest;
import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.dto.TaskIssueResponse;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class TaskIssueResolutionService {
    private final TaskIssueRepository issues;
    private final TaskRepository tasks;
    private final CourseRepository courses;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final TaskReadPolicy policy;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 과정→업무→불일치 잠금 뒤 현재 처리 권한으로 해결 표시와 감사를 함께 저장한다.
    @Transactional
    public TaskIssueResponse resolve(AuthResponse.UserInfo user, String issueId, ResolveTaskIssueRequest request) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN || role.role() == UserRoleType.LEADER)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        long id = TaskIssueQuery.parseId(issueId, "issueId");
        long taskId = issues.findTaskId(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        long courseId = tasks.findCourseId(taskId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        courses.findLockedById(courseId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var task = tasks.findLockedById(taskId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var issue = issues.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var role = resolvingRole(user, task);
        long actorId = Long.parseLong(user.id());
        if (issue.getResolvedAt() != null) {
            if (Objects.equals(issue.getResolvedBy(), actorId)
                    && Objects.equals(issue.getResolutionNote(), request.resolutionNote())) {
                return response(issue);
            }
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (!task.getCourse().getBusiness().isActive()
                || task.getCourse().getDeletedAt() != null || task.isSuperseded()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = TaskIssueResponse.Info.from(issue);
        var at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!issue.resolve(actorId, request.resolutionNote(), at)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        issues.saveAndFlush(issue);
        var after = TaskIssueResponse.Info.from(issue);
        audits.saveAndFlush(new AuditLog(users.getReferenceById(actorId), "RESOLVE_TASK_ISSUE", "TASK_ISSUE", id,
                mapper.writeValueAsString(before), mapper.writeValueAsString(new Resolution(after, role)), at));
        return response(issue);
    }

    // 일반 업무 조회 권한과 별개로 실제 관리자·리더 처리 범위를 검사한다.
    private UserRoleType resolvingRole(AuthResponse.UserInfo user, Task task) {
        if (user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN)) {
            return UserRoleType.ADMIN;
        }
        if (policy.canProcessAsLeader(user, task)) {
            return UserRoleType.LEADER;
        }
        throw new BusinessException(ErrorCode.ACCESS_DENIED);
    }

    // 같은 해결 결과와 변경하지 않은 발견 당시 근거를 반환한다.
    private TaskIssueResponse response(TaskIssue issue) {
        return new TaskIssueResponse(TaskIssueResponse.Info.from(issue), mapper.readTree(issue.getDetails()));
    }

    private record Resolution(
            TaskIssueResponse.Info issue, // 처리 뒤 불일치 메타데이터

            UserRoleType actorRole // 해결 당시 실제 관리자·리더 역할
    ) {
    }
}
