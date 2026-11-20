package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.IssueNotice;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.LeaderTask;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.Recipient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toList;

@Service
@RequiredArgsConstructor
public class SupervisorDigestService {
    private static final int LEADER_ITEM_LIMIT = 10;

    private final MessengerDeadlineWindow deadlines;
    private final AssigneeDigestRepository assignees;
    private final SupervisorDigestRepository supervisors;

    // 리더에게 과정별 집계와 항목을, 관리자에게 담당자별 건수만 제공한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Digests collect(LocalDate date) {
        LocalDate end = deadlines.dueSoonEnd(date);
        var leaders = supervisors.findLeaderTasks(end).stream()
                .collect(groupingBy(LeaderTask::recipientId, LinkedHashMap::new, toList()))
                .values().stream()
                .map(tasks -> summarizeLeader(tasks, date))
                .toList();
        var admins = supervisors.findAdmins();
        if (admins.isEmpty()) {
            return new Digests(leaders, List.of());
        }
        var counts = assignees.findDueThrough(end).stream()
                .collect(groupingBy(AssigneeDigestRepository.AssignedTask::recipientId,
                        LinkedHashMap::new, toList()))
                .values().stream()
                .map(tasks -> new AssigneeCount(
                        new Recipient(tasks.getFirst().recipientId(), tasks.getFirst().recipientName()),
                        counts(tasks.stream().map(AssigneeDigestRepository.AssignedTask::dueDate).toList(), date)
                ))
                .toList();
        return new Digests(leaders, counts.isEmpty() ? List.of()
                : admins.stream().map(admin -> new AdminDigest(admin, counts)).toList());
    }

    // 마감 대상이 없어도 실제 처리 범위의 미해결 불일치를 알림에 담는다.
    @Transactional(readOnly = true)
    public List<IssueNotice> collectOpenIssues() {
        return supervisors.findOpenIssues();
    }

    // 상위 10개 표시는 건수 집계와 독립적으로 적용한다.
    private LeaderDigest summarizeLeader(List<LeaderTask> tasks, LocalDate date) {
        var courses = tasks.stream()
                .collect(groupingBy(LeaderTask::courseId, LinkedHashMap::new, toList()))
                .values().stream()
                .map(group -> new CourseCount(group.getFirst().courseId(), group.getFirst().courseName(),
                        counts(group.stream().map(LeaderTask::dueDate).toList(), date)))
                .toList();
        var first = tasks.getFirst();
        var entries = tasks.stream().limit(LEADER_ITEM_LIMIT)
                .map(task -> new LeaderEntry(task.taskId(), task.courseName(), task.title(), task.dueDate()))
                .toList();
        return new LeaderDigest(new Recipient(first.recipientId(), first.recipientName()), courses, entries);
    }

    // 오늘 이전은 기한 지남, 나머지는 조회 상한 내 임박 업무다.
    private DeadlineCounts counts(List<LocalDate> dates, LocalDate date) {
        long overdue = dates.stream().filter(value -> value.isBefore(date)).count();
        return new DeadlineCounts(overdue, dates.size() - overdue);
    }

    public record Digests(
            List<LeaderDigest> leaders, // 리더 수신자별 묶음
            List<AdminDigest> admins // 관리자 수신자별 묶음
    ) {
    }

    public record LeaderDigest(
            Recipient recipient, // 메시지 수신 리더
            List<CourseCount> courses, // 권한 범위에 포함된 과정별 건수
            List<LeaderEntry> entries // 마감일과 업무 ID 기준으로 앞선 최대 10건
    ) {
    }

    public record LeaderEntry(
            long taskId, // 현재 할 일 ID
            String courseName, // 과정 표시 이름
            String title, // 업무 표시 제목
            LocalDate dueDate // 보정된 마감일
    ) {
    }

    public record AdminDigest(
            Recipient recipient, // 메시지 수신 관리자
            List<AssigneeCount> assignees // 전체 사업의 담당자별 건수
    ) {
    }

    public record CourseCount(
            long courseId, // 과정 ID
            String courseName, // 과정 표시 이름
            DeadlineCounts counts // 해당 과정의 마감 집계
    ) {
    }

    public record AssigneeCount(
            Recipient assignee, // 집계 대상 담당자
            DeadlineCounts counts // 해당 담당자의 마감 집계
    ) {
    }

    public record DeadlineCounts(
            long overdue, // 기한 지남 업무 수
            long dueSoon // 오늘부터 임박 기준일까지의 업무 수
    ) {
    }
}
