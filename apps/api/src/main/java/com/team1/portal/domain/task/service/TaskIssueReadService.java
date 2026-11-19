package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.dto.TaskIssueResponse;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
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

    // 관리자가 선택한 사업의 기록을 필터·전체 건수와 같은 스냅샷에서 읽는다.
    public TaskIssueResponse.Page list(AuthResponse.UserInfo user, TaskIssueQuery query) {
        requireAdmin(user);
        query.validateFilters();
        long businessId = TaskIssueQuery.parseId(query.businessId(), "businessId");
        if (!businesses.existsById(businessId)) {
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

    // 관리자 조회 범위와 일반 업무 열람·리더 확인 권한을 구분한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }
}
