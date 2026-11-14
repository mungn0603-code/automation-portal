package com.team1.portal.domain.home.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.dto.LeaderHomeResponse;
import com.team1.portal.domain.home.dto.LeaderHomeResponse.AreaOverdue;
import com.team1.portal.domain.home.repository.LeaderHomeRepository;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.DeadlineGroup;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

@Service
@Transactional(readOnly = true)
public class LeaderHomeService {
    private final BusinessRepository businesses;
    private final HolidayRepository holidays;
    private final LeaderHomeRepository home;
    private final TaskReadService reads;
    private final TaskReadPolicy policy;
    private final LeaderHomeDetailsService details;
    private final Clock clock;
    private final int dueSoonBusinessDays;

    // 리더 홈 조회 의존성을 연결하고 담당자 홈과 동일한 임박 설정을 검사한다.
    public LeaderHomeService(
            BusinessRepository businesses, // 활성 사업 확인
            HolidayRepository holidays, // 영업일 계산용 휴일
            LeaderHomeRepository home, // 영역별 TODO 집계
            TaskReadService reads, // 업무 페이지·현재 처리자 응답
            TaskReadPolicy policy, // 열람·리더 처리 범위
            LeaderHomeDetailsService details, // 과정 진행률·처리 기록 조립
            Clock clock, // KST 날짜 기준
            @Value("${portal.home.due-soon-business-days:2}") int dueSoonBusinessDays // 기본 2영업일
    ) {
        if (dueSoonBusinessDays < 0 || dueSoonBusinessDays > 30) {
            throw new IllegalArgumentException("홈 임박 기준은 0~30영업일이어야 합니다.");
        }
        this.businesses = businesses;
        this.holidays = holidays;
        this.home = home;
        this.reads = reads;
        this.policy = policy;
        this.details = details;
        this.clock = clock;
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    // 리더 열람 범위의 알림과 실제 확인 범위의 대기 목록을 독립 페이지로 반환한다.
    public LeaderHomeResponse get(AuthResponse.UserInfo user, LeaderHomeQuery input) {
        policy.requireActive(user);
        input.validateFilters();
        var roles = user.roles().stream().filter(role -> role.role() == UserRoleType.ADMIN
                || role.role() == UserRoleType.LEADER).toList();
        if (roles.isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        businesses.findById(Long.valueOf(input.businessId())).filter(value -> value.isActive())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var leader = new AuthResponse.UserInfo(user.id(), user.email(), user.name(), user.status(),
                user.orgUnit(), user.areas(), roles);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        LocalDate end = HomeDeadlines.dueSoonEnd(today, dueSoonBusinessDays, holidays.findHolidayDates());
        Specification<Task> visible = base(input.businessId()).and(policy.visibleTo(leader, "all"));
        Specification<Task> todo = visible.and((root, query, cb) -> cb.equal(root.get("status"), "TODO"));
        var groups = home.aggregate(todo);
        long overdue = 0;
        long dueSoon = 0;
        Map<Long, AreaOverdue> byArea = new HashMap<>();
        for (DeadlineGroup group : groups) {
            if (group.dueDate() == null) {
                continue;
            }
            if (group.dueDate().isBefore(today)) {
                overdue += group.count();
                byArea.merge(group.areaId(), new AreaOverdue(
                        Long.toString(group.areaId()), group.areaName(), group.count()
                ), (left, right) -> new AreaOverdue(left.areaId(), left.areaName(), left.count() + right.count()));
            } else if (!group.dueDate().isAfter(end)) {
                dueSoon += group.count();
            }
        }
        var alerts = reads.page(user, todo.and((root, query, cb) ->
                        cb.lessThanOrEqualTo(root.get("dueDate"), end)),
                PageRequest.of(input.alertPage(), input.alertSize(), Sort.by("dueDate", "id")));
        var reviews = reads.page(user, visible.and(policy.processableByLeader(leader))
                        .and((root, query, cb) -> cb.and(
                                cb.equal(root.get("status"), "DONE"),
                                cb.isTrue(root.get("requiresReviewSnapshot"))
                        )),
                PageRequest.of(input.reviewPage(), input.reviewSize(), Sort.by("id")));
        var areaCounts = byArea.values().stream()
                .sorted(Comparator.comparingLong(value -> Long.parseLong(value.areaId()))).toList();
        var courses = details.courses(leader, input, visible, today);
        var records = details.records(leader, input, visible);
        return new LeaderHomeResponse(today, dueSoonBusinessDays,
                new LeaderHomeResponse.Summary(overdue, dueSoon, reviews.totalElements(), areaCounts),
                alerts, reviews, courses.activeCount(), courses.page(), records);
    }

    // 보관·대체·상시 업무를 제외하고 선택 사업으로 집계를 한정한다.
    private static Specification<Task> base(String businessId) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("business").get("id"), Long.valueOf(businessId)),
                cb.isNull(root.get("course").get("deletedAt")),
                cb.isFalse(root.get("superseded")),
                cb.notEqual(root.get("referenceTypeSnapshot"), ReferenceType.ALWAYS)
        );
    }
}
