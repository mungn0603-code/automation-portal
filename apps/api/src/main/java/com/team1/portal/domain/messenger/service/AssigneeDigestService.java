package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.home.service.HomeDeadlines;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository.AssignedTask;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Service
public class AssigneeDigestService {
    private final HolidayRepository holidays;
    private final AssigneeDigestRepository tasks;
    private final int dueSoonBusinessDays;

    // 홈 화면과 독립적인 메신저 임박 기준으로 담당자 일일 목록을 구성한다.
    public AssigneeDigestService(
            HolidayRepository holidays,
            AssigneeDigestRepository tasks,
            @Value("${portal.messenger.due-soon-business-days:3}") int dueSoonBusinessDays
    ) {
        if (dueSoonBusinessDays < 0 || dueSoonBusinessDays > 30) {
            throw new IllegalArgumentException("메신저 임박 기준은 0~30영업일이어야 합니다.");
        }
        this.holidays = holidays;
        this.tasks = tasks;
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    // 같은 발송일을 기준으로 마감 업무를 한 수신자당 한 묶음으로 모은다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Digest> collect(LocalDate date) {
        LocalDate dueSoonEnd = HomeDeadlines.dueSoonEnd(date, dueSoonBusinessDays, holidays.findHolidayDates());
        LocalDate weekEnd = date.plusDays(7);
        LocalDate lastDueDate = dueSoonEnd.isAfter(weekEnd) ? dueSoonEnd : weekEnd;
        var grouped = new LinkedHashMap<Long, List<AssignedTask>>();
        for (var task : tasks.findDueThrough(lastDueDate)) {
            grouped.computeIfAbsent(task.recipientId(), id -> new ArrayList<>()).add(task);
        }
        return grouped.values().stream()
                .map(group -> new Digest(group.getFirst().recipientId(), group.getFirst().recipientName(),
                        group.stream().map(task -> new Entry(
                                task.taskId(), task.courseName(), task.title(), task.dueDate(),
                                deadlineStage(task.dueDate(), date, dueSoonEnd)
                        )).toList()))
                .toList();
    }

    // 겹치는 임박과 7일 범위에서는 임박으로 한 번만 분류한다.
    private DeadlineStage deadlineStage(LocalDate dueDate, LocalDate date, LocalDate dueSoonEnd) {
        if (dueDate.isBefore(date)) {
            return DeadlineStage.OVERDUE;
        }
        if (!dueDate.isAfter(dueSoonEnd)) {
            return DeadlineStage.DUE_SOON;
        }
        return DeadlineStage.UPCOMING;
    }

    public record Digest(
            long recipientId, // 동일 이름과 구분하는 수신자 ID
            String recipientName, // 메시지에 표시하는 이름
            List<Entry> entries // 마감과 업무 ID 순서의 항목
    ) {
    }

    public record Entry(
            long taskId, // 현재 업무 식별자
            String courseName, // 업무가 속한 과정
            String title, // 업무 표시 제목
            LocalDate dueDate, // 최종 마감일
            DeadlineStage stage // 일일 목록 내 마감 구분
    ) {
    }

    public enum DeadlineStage {
        OVERDUE,
        DUE_SOON,
        UPCOMING
    }
}
