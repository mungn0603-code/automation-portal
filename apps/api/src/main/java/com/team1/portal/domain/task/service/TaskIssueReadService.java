package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.dto.TaskIssueResponse;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class TaskIssueReadService {
    private final TaskIssueRepository issues;
    private final BusinessRepository businesses;
    private final ObjectMapper mapper;
    private final TaskReadPolicy policy;

    // 관리자가 선택한 사업의 기록을 필터·전체 건수와 같은 스냅샷에서 읽는다.
    public TaskIssueResponse.Page list(AuthResponse.UserInfo user, TaskIssueQuery query) {
        requireAdmin(user);
        return page(query, null);
    }

    // 리더 화면의 읽기 역할만 허용하고 실제 업무 조회 범위를 그대로 적용한다.
    public TaskIssueResponse.Page visibleList(AuthResponse.UserInfo user, TaskIssueQuery query) {
        requireReader(user);
        return page(query, user);
    }

    // 공통 필터와 권한 조건을 페이지 및 count 모두에 적용한다.
    private TaskIssueResponse.Page page(TaskIssueQuery query, AuthResponse.UserInfo scopedUser) {
        query.validateFilters();
        long businessId = TaskIssueQuery.parseId(query.businessId(), "businessId");
        if (!businesses.existsById(businessId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (scopedUser != null && businesses.findById(businessId).filter(value -> value.isActive()).isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Specification<TaskIssue> filter = (root, select, cb) ->
                cb.equal(root.get("task").get("course").get("business").get("id"), businessId);
        if (query.courseId() != null) {
            long courseId = TaskIssueQuery.parseId(query.courseId(), "courseId");
            filter = filter.and((root, select, cb) -> cb.equal(root.get("task").get("course").get("id"), courseId));
        }
        if (query.issueType() != null) {
            filter = filter.and((root, select, cb) -> cb.equal(root.get("issueType"), query.issueType()));
        }
        if (query.state() != TaskIssueQuery.State.ALL) {
            filter = filter.and((root, select, cb) -> query.state() == TaskIssueQuery.State.OPEN
                    ? cb.isNull(root.get("resolvedAt")) : cb.isNotNull(root.get("resolvedAt")));
        }
        if (scopedUser != null) {
            filter = filter.and(visibleTo(scopedUser));
        }
        var page = issues.findAll(filter, PageRequest.of(query.page(), query.size(),
                Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        return new TaskIssueResponse.Page(page.getContent().stream().map(TaskIssueResponse.Info::from).toList(),
                query.page(), query.size(), page.getTotalElements(), page.getTotalPages());
    }

    // 불일치 저장 원문을 반환하되 완료 업무나 당시 계산 근거를 변경하지 않는다.
    public TaskIssueResponse detail(AuthResponse.UserInfo user, String issueId) {
        requireAdmin(user);
        var issue = issues.findById(TaskIssueQuery.parseId(issueId, "issueId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return new TaskIssueResponse(TaskIssueResponse.Info.from(issue), mapper.readTree(issue.getDetails()));
    }

    // 목록과 같은 SQL 권한 조건으로 상세 원문 접근을 검사한다.
    public TaskIssueResponse visibleDetail(AuthResponse.UserInfo user, String issueId) {
        requireReader(user);
        long id = TaskIssueQuery.parseId(issueId, "issueId");
        var issue = issues.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        Specification<TaskIssue> target = (root, select, cb) -> cb.equal(root.get("id"), id);
        if (!issues.exists(target.and(visibleTo(user)))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (!issue.getTask().getCourse().getBusiness().isActive()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return new TaskIssueResponse(TaskIssueResponse.Info.from(issue), mapper.readTree(issue.getDetails()));
    }

    // 원래 업무 조회 정책을 EXISTS에 적용해 배정·역할 조인에 의한 중복을 피한다.
    private Specification<TaskIssue> visibleTo(AuthResponse.UserInfo user) {
        return (root, query, cb) -> {
            var visible = query.subquery(Long.class);
            var task = visible.from(Task.class);
            visible.select(task.get("id")).where(
                    cb.equal(task.get("id"), root.get("task").get("id")),
                    cb.isNull(task.get("course").get("deletedAt")),
                    policy.visibleTo(user, "all").toPredicate(task, query, cb)
            );
            return cb.exists(visible);
        };
    }

    // 리더·관리자와 리더 화면 열람 전용은 읽기만 허용한다.
    private void requireReader(AuthResponse.UserInfo user) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.LEADER
                || role.role() == UserRoleType.ADMIN
                || (role.role() == UserRoleType.VIEWER && role.viewerTargetRole() == ViewerTargetRole.LEADER))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 관리자 조회 범위와 일반 업무 열람·리더 확인 권한을 구분한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }
}
