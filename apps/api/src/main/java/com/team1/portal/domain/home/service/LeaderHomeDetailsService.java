package com.team1.portal.domain.home.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.dto.LeaderHomeResponse.*;
import com.team1.portal.domain.home.repository.LeaderHomeRepository;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.CourseDeadline;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.ProgressGroup;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LeaderHomeDetailsService {
    private final LeaderHomeRepository home;
    private final CourseAssigneeRepository assignments;
    private final TaskRepository tasks;
    private final TaskReadService reads;
    private final TaskReadPolicy policy;

    // 전체 과정 순서를 정한 뒤 현재 페이지의 영역 진행률·배정·다음 업무만 읽는다.
    public CourseResult courses(
            AuthResponse.UserInfo leader, // 관리자·리더 역할만 남긴 현재 사용자
            LeaderHomeQuery input, // 과정 목록에만 적용할 필터·정렬·페이지
            Specification<Task> visible, // 사업·제외 대상·리더 열람 권한을 적용한 업무 조건
            LocalDate today // 요청 전체에 동일한 KST 오늘
    ) {
        var areas = home.areas();
        var courses = home.courses(Long.parseLong(input.businessId())).stream()
                .filter(course -> canViewCourse(leader, course, areas)).toList();
        long activeCount = courses.stream().filter(course -> !course.getStartDate().isAfter(today)
                && !course.getEndDate().isBefore(today)).count();
        var candidates = courses.stream().filter(course -> input.courseId() == null
                || course.getId().toString().equals(input.courseId())).toList();
        boolean sortByName = "name".equals(input.courseSort());
        Map<Long, LocalDate> nextDates = sortByName || candidates.size() < 2 ? Map.of()
                : home.nextDeadlines(visible, today).stream()
                        .collect(Collectors.toMap(CourseDeadline::courseId, CourseDeadline::dueDate));
        Comparator<Course> order = sortByName
                ? Comparator.comparing(Course::getName).thenComparing(Course::getId)
                : Comparator.comparing((Course course) -> nextDates.get(course.getId()),
                        Comparator.nullsLast(Comparator.<LocalDate>naturalOrder())).thenComparing(Course::getId);
        var selected = candidates.stream().sorted(order).toList();
        int from = (int) Math.min((long) input.coursePage() * input.courseSize(), selected.size());
        int to = (int) Math.min((long) from + input.courseSize(), selected.size());
        var page = selected.subList(from, to);
        var courseIds = page.stream().map(Course::getId).toList();
        var groups = courseIds.isEmpty() ? List.<ProgressGroup>of() : home.progress(visible, courseIds);
        Map<Long, ProgressGroup> next = new HashMap<>();
        Map<AreaKey, Long> totals = new HashMap<>();
        Map<AreaKey, Long> completed = new HashMap<>();
        Map<Long, Long> overdue = new HashMap<>();
        var deadline = Comparator.comparing(ProgressGroup::dueDate).thenComparingLong(ProgressGroup::firstTaskId);
        for (var group : groups) {
            var key = new AreaKey(group.courseId(), group.areaId());
            totals.merge(key, group.count(), Long::sum);
            if (!"TODO".equals(group.status())) {
                completed.merge(key, group.count(), Long::sum);
                continue;
            }
            if (group.dueDate() == null) {
                continue;
            }
            if (group.dueDate().isBefore(today)) {
                overdue.merge(group.courseId(), group.count(), Long::sum);
            } else {
                next.merge(group.courseId(), group,
                        (left, right) -> deadline.compare(left, right) <= 0 ? left : right);
            }
        }
        var links = courseIds.isEmpty() ? List.<CourseAssignee>of()
                : assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(courseIds);
        var readableLinks = links.stream()
                .filter(link -> policy.canRead(leader, link.getCourse(), link.getArea(), false, false))
                .collect(Collectors.groupingBy(link -> link.getCourse().getId()));
        var nextIds = courseIds.stream().filter(next::containsKey).map(id -> next.get(id).firstTaskId()).toList();
        Map<Long, TaskResponse.TaskInfo> nextInfos = nextIds.isEmpty() ? Map.of()
                : reads.infos(leader, tasks.findAll((root, query, cb) -> root.get("id").in(nextIds)))
                        .stream().collect(Collectors.toMap(task -> Long.valueOf(task.id()), task -> task));
        var items = page.stream().map(course -> {
            var progress = areas.stream().filter(area -> policy.canRead(leader, course, area, false, false))
                    .map(area -> {
                        var key = new AreaKey(course.getId(), area.getId());
                        return new AreaProgress(area.getId().toString(), area.getName(),
                                policy.canReviewInArea(leader, course, area), completed.getOrDefault(key, 0L),
                                totals.getOrDefault(key, 0L));
                    }).toList();
            return new HomeCourse(CourseResponse.CourseInfo.from(course, CourseResponse.groupedAssignments(
                    readableLinks.getOrDefault(course.getId(), List.of())), today),
                    course.getOrgUnit().isClosed(), progress, overdue.getOrDefault(course.getId(), 0L),
                    next.containsKey(course.getId()) ? nextInfos.get(next.get(course.getId()).firstTaskId()) : null);
        }).toList();
        return new CourseResult(activeCount, new CoursePage(items, input.coursePage(), input.courseSize(),
                selected.size(), (int) ((selected.size() + (long) input.courseSize() - 1) / input.courseSize())));
    }

    // 업무 상태와 유효 완료 이력의 최신순 페이지에 현재 처리자·조직·완료 메모를 연결한다.
    public RecordPage records(
            AuthResponse.UserInfo leader, // 실제 확인 범위와 업무 응답의 내 배정 기준
            LeaderHomeQuery input, // 처리 기록의 독립 페이지
            Specification<Task> visible // 과정 필터와 무관한 리더 조회 범위
    ) {
        var page = home.records(visible, input.recordPage(), input.recordSize());
        var rows = page.getContent();
        var infos = reads.infos(leader, rows.stream().map(row -> row.task()).toList()).stream()
                .collect(Collectors.toMap(TaskResponse.TaskInfo::id, task -> task));
        var items = rows.stream().map(row -> {
            var task = row.task();
            var org = task.getCourse().getOrgUnit();
            boolean canReview = policy.canReview(leader, task);
            return new CompletionRecord(infos.get(task.getId().toString()), org.getId().toString(),
                    org.getName(), org.isClosed(), canReview, row.memo());
        }).toList();
        return new RecordPage(items, input.recordPage(), input.recordSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    // 업무·배정이 없는 과정도 조직 리더·관리자와 영역 리더의 열람 범위로 판정한다.
    private boolean canViewCourse(AuthResponse.UserInfo leader, Course course, List<Area> areas) {
        for (var role : leader.roles()) {
            if (role.role() == UserRoleType.ADMIN) {
                return true;
            }
            if (role.role() != UserRoleType.LEADER) {
                continue;
            }
            boolean ownOrganization = role.leaderType() == LeaderType.ORG_UNIT && role.orgUnit() != null
                    && role.orgUnit().id().equals(course.getOrgUnit().getId().toString());
            if (course.getOrgUnit().isClosed() || ownOrganization) {
                return true;
            }
        }
        return areas.stream().anyMatch(area -> policy.canRead(leader, course, area, false, false));
    }

    record CourseResult(
            long activeCount, // 목록 필터·페이지와 무관한 진행 중 과정 수

            CoursePage page // 과정 필터를 적용한 페이지
    ) {
    }

    private record AreaKey(
            long courseId, // 집계 과정

            long areaId // 집계 영역
    ) {
    }
}
