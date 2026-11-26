package com.team1.portal.domain.home.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.home.dto.AssigneeHomeQuery;
import com.team1.portal.domain.home.dto.AssigneeHomeResponse;
import com.team1.portal.domain.home.dto.AssigneeHomeResponse.*;
import com.team1.portal.domain.home.repository.AssigneeHomeRepository;
import com.team1.portal.domain.home.repository.AssigneeHomeRepository.TaskGroup;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.criteria.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AssigneeHomeService {
    private final BusinessRepository businesses;
    private final CourseAssigneeRepository assignments;
    private final HolidayRepository holidays;
    private final AssigneeHomeRepository home;
    private final TaskRepository tasks;
    private final TaskReadService taskRead;
    private final TaskReadPolicy policy;
    private final Clock clock;

    private final int dueSoonBusinessDays;

    // 홈 조회 의존성과 임박 기준을 주입하고 잘못된 설정은 기동 시 거부한다.
    public AssigneeHomeService(
            BusinessRepository businesses, // 활성 사업 검사
            CourseAssigneeRepository assignments, // 현재 배정과 과정 정보
            HolidayRepository holidays, // 영업일 계산에 사용할 휴일
            AssigneeHomeRepository home, // 업무 그룹 집계
            TaskRepository tasks, // 다음 업무의 현재 정보
            TaskReadService taskRead, // 기존 업무 응답 변환
            TaskReadPolicy policy, // 기존 조회 권한
            Clock clock, // KST 날짜 판정 기준
            @Value("${portal.home.due-soon-business-days:2}") int dueSoonBusinessDays // 0~30영업일
    ) {
        if (dueSoonBusinessDays < 0 || dueSoonBusinessDays > 30) {
            throw new IllegalArgumentException("홈 임박 기준은 0~30영업일이어야 합니다.");
        }
        this.businesses = businesses;
        this.assignments = assignments;
        this.holidays = holidays;
        this.home = home;
        this.tasks = tasks;
        this.taskRead = taskRead;
        this.policy = policy;
        this.clock = clock;
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    // 현재 배정·조회 권한을 먼저 적용하고 요약·달력·진행률을 페이지와 무관하게 집계한다.
    public AssigneeHomeResponse get(AuthResponse.UserInfo user, AssigneeHomeQuery input) {
        policy.requireActive(user);
        input.validateFilters();
        businesses.findById(Long.valueOf(input.businessId())).filter(value -> value.isActive())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        LocalDate today = input.today(clock);
        LocalDate selectedDate = input.selectedDate() == null ? today : input.selectedDate();
        YearMonth month = input.month() == null ? YearMonth.from(selectedDate) : input.month();
        LocalDate dueSoonEnd = dueSoonEnd(today);
        var ownLinks = assignments.findHomeAssignments(Long.valueOf(user.id()), Long.valueOf(input.businessId()))
                .stream().filter(link -> policy.canRead(user, link.getCourse(), link.getArea(), true, true)).toList();
        Map<Long, Course> courses = new HashMap<>();
        ownLinks.forEach(link -> courses.putIfAbsent(link.getCourse().getId(), link.getCourse()));
        if (courses.isEmpty()) {
            return empty(input, today);
        }
        Map<Long, Set<Long>> ownAreas = ownLinks.stream().collect(Collectors.groupingBy(
                value -> value.getCourse().getId(),
                Collectors.mapping(value -> value.getArea().getId(), Collectors.toSet())
        ));
        var base = base(input.businessId());
        var mine = base.and(assignedAreas(ownLinks));
        var ownGroups = home.aggregate(mine);
        var visibleGroups = "mine".equals(input.scope()) ? ownGroups : home.aggregate(base
                .and((root, query, cb) -> root.get("course").get("id").in(courses.keySet()))
                .and(policy.visibleTo(user, input.scope())));
        var ownTodo = ownGroups.stream().filter(value -> "TODO".equals(value.status())).toList();
        var todo = visibleGroups.stream().filter(value -> "TODO".equals(value.status())).toList();
        var summary = new Summary(
                countOn(ownTodo, today),
                ownTodo.stream().filter(value -> value.dueDate() != null && value.dueDate().isBefore(today))
                        .mapToLong(TaskGroup::count).sum(),
                ownTodo.stream().filter(value -> value.dueDate() != null
                                && !value.dueDate().isBefore(today) && !value.dueDate().isAfter(dueSoonEnd))
                        .mapToLong(TaskGroup::count).sum()
        );
        Specification<Task> alerts = mine.and((root, query, cb) -> cb.and(
                cb.equal(root.get("status"), "TODO"),
                cb.lessThanOrEqualTo(root.get("dueDate"), dueSoonEnd)
        ));
        var alertPage = taskRead.page(user, alerts, PageRequest.of(input.alertPage(), input.alertSize(),
                Sort.by("dueDate", "id")));
        long mineCount = countOn(ownTodo, selectedDate);
        return new AssigneeHomeResponse(
                today, dueSoonBusinessDays, summary, alertPage, calendar(todo, month, today),
                new DayTasks(mineCount, countOn(todo, selectedDate) - mineCount),
                coursePage(user, input, today, courses, ownAreas, ownTodo, visibleGroups)
        );
    }

    // 보관·대체·상시 업무는 선택한 사업의 모든 홈 집계에서 제외한다.
    private static Specification<Task> base(String businessId) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("business").get("id"), Long.valueOf(businessId)),
                cb.isNull(root.get("course").get("deletedAt")),
                cb.isFalse(root.get("superseded")),
                cb.notEqual(root.get("referenceTypeSnapshot"), ReferenceType.ALWAYS)
        );
    }

    // 확인한 배정 쌍을 영역별로 묶어 업무별 배정 서브쿼리 없이 내 업무를 찾는다.
    private static Specification<Task> assignedAreas(List<CourseAssignee> ownLinks) {
        var courseIdsByArea = ownLinks.stream().collect(Collectors.groupingBy(
                link -> link.getArea().getId(),
                Collectors.mapping(link -> link.getCourse().getId(), Collectors.toSet())
        ));
        return (root, query, cb) -> cb.or(courseIdsByArea.entrySet().stream()
                .map(entry -> cb.and(
                        cb.equal(root.get("area").get("id"), entry.getKey()),
                        root.get("course").get("id").in(entry.getValue())
                ))
                .toArray(Predicate[]::new));
    }

    // 오늘은 0일로 두고 주말·공휴일을 제외한 N번째 영업일까지 임박으로 계산한다.
    private LocalDate dueSoonEnd(LocalDate today) {
        return HomeDeadlines.dueSoonEnd(today, dueSoonBusinessDays, holidays.findHolidayDates());
    }

    // 날짜가 일치하는 TODO 그룹의 전체 건수를 더한다.
    private static long countOn(List<TaskGroup> groups, LocalDate date) {
        return groups.stream().filter(value -> date.equals(value.dueDate())).mapToLong(TaskGroup::count).sum();
    }

    // 요청 월의 미완료가 있는 날짜만 날짜순으로 반환한다.
    private static List<CalendarDay> calendar(List<TaskGroup> todo, YearMonth month, LocalDate today) {
        Map<LocalDate, Long> counts = new TreeMap<>();
        todo.stream().filter(value -> value.dueDate() != null && YearMonth.from(value.dueDate()).equals(month))
                .forEach(value -> counts.merge(value.dueDate(), value.count(), Long::sum));
        return counts.entrySet().stream().map(entry -> new CalendarDay(
                entry.getKey(), entry.getValue(), entry.getKey().isBefore(today) ? entry.getValue() : 0
        )).toList();
    }

    // 과정 정렬·필터는 다른 집계를 바꾸지 않으며 현재 페이지의 다음 업무·배정만 일괄 읽는다.
    private CoursePage coursePage(
            AuthResponse.UserInfo user, // 현재 조회 권한과 내 배정 기준
            AssigneeHomeQuery input, // 과정에만 적용할 필터·정렬·페이지
            LocalDate today, // 과정 정보의 수정 제한 판정일
            Map<Long, Course> courses, // 조회 가능한 내 배정 과정, 업무가 없어도 포함
            Map<Long, Set<Long>> ownAreas, // 사용자 자신의 과정별 배정 영역
            List<TaskGroup> ownTodo, // 다음 내 업무를 고르는 전체 TODO 그룹
            List<TaskGroup> visibleGroups // 선택 범위의 완료·전체 건수
    ) {
        Comparator<TaskGroup> deadline = Comparator.comparing(TaskGroup::dueDate,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(TaskGroup::firstTaskId);
        Map<Long, TaskGroup> next = new HashMap<>();
        ownTodo.forEach(value -> next.merge(value.courseId(), value,
                (left, right) -> deadline.compare(left, right) <= 0 ? left : right));
        Comparator<Course> order = "name".equals(input.courseSort())
                ? Comparator.comparing(Course::getName).thenComparing(Course::getId)
                : Comparator.comparing((Course value) -> next.containsKey(value.getId())
                        ? next.get(value.getId()).dueDate() : null,
                        Comparator.nullsLast(Comparator.<LocalDate>naturalOrder())).thenComparing(Course::getId);
        var selected = courses.values().stream()
                .filter(value -> input.courseId() == null || value.getId().toString().equals(input.courseId()))
                .sorted(order).toList();
        int from = (int) Math.min((long) input.coursePage() * input.courseSize(), selected.size());
        int to = (int) Math.min((long) from + input.courseSize(), selected.size());
        var page = selected.subList(from, to);
        var ids = page.stream().map(Course::getId).toList();
        var nextIds = ids.stream().filter(next::containsKey).map(id -> next.get(id).firstTaskId()).toList();
        Map<Long, TaskResponse.TaskInfo> nextInfos = nextIds.isEmpty() ? Map.of()
                : taskRead.infos(user, tasks.findAll((root, query, cb) -> root.get("id").in(nextIds)))
                        .stream().collect(Collectors.toMap(value -> Long.valueOf(value.id()), value -> value));
        var links = ids.isEmpty() ? List.<CourseAssignee>of()
                : assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(ids);
        Map<Long, List<CourseAssignee>> readableLinks = links.stream().filter(value -> {
            boolean mine = ownAreas.getOrDefault(value.getCourse().getId(), Set.of()).contains(value.getArea().getId());
            return policy.matchesScope(input.scope(), mine)
                    && policy.canRead(user, value.getCourse(), value.getArea(), true, mine);
        }).collect(Collectors.groupingBy(value -> value.getCourse().getId()));
        Map<Long, Long> totals = new HashMap<>();
        Map<Long, Long> completed = new HashMap<>();
        visibleGroups.forEach(value -> {
            totals.merge(value.courseId(), value.count(), Long::sum);
            if (!"TODO".equals(value.status())) {
                completed.merge(value.courseId(), value.count(), Long::sum);
            }
        });
        return new CoursePage(page.stream().map(course -> new HomeCourse(
                CourseResponse.CourseInfo.from(course, CourseResponse.groupedAssignments(
                        readableLinks.getOrDefault(course.getId(), List.of())), today),
                completed.getOrDefault(course.getId(), 0L), totals.getOrDefault(course.getId(), 0L),
                next.containsKey(course.getId()) ? nextInfos.get(next.get(course.getId()).firstTaskId()) : null
        )).toList(), input.coursePage(), input.courseSize(), selected.size(),
                (int) ((selected.size() + (long) input.courseSize() - 1) / input.courseSize()));
    }

    // 배정 과정이 없으면 업무 저장소를 조회하지 않고 빈 집계를 반환한다.
    private AssigneeHomeResponse empty(AssigneeHomeQuery input, LocalDate today) {
        return new AssigneeHomeResponse(today, dueSoonBusinessDays, new Summary(0, 0, 0),
                new TaskResponse.TaskPage(List.of(), input.alertPage(), input.alertSize(), 0, 0),
                List.of(), new DayTasks(0, 0),
                new CoursePage(List.of(), input.coursePage(), input.courseSize(), 0, 0));
    }
}
