package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository.AssignedTask;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AssigneeDigestService {
    private final MessengerDeadlineWindow deadlines;
    private final AssigneeDigestRepository tasks;

    // 같은 발송일을 기준으로 마감 업무를 한 수신자당 한 묶음으로 모은다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Digest> collect(LocalDate date) {
        LocalDate dueSoonEnd = deadlines.dueSoonEnd(date);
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
