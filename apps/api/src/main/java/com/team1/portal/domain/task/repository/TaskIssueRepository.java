package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.TaskIssue;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TaskIssueRepository extends JpaRepository<TaskIssue, Long> {
    // 같은 과정·일정 개정의 기존 불일치를 한 번에 읽어 중복 기록을 방지
    List<TaskIssue> findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
            Long courseId, // 이미 잠근 과정
            TaskIssue.Type issueType, // 현재 일정 불일치
            int scheduleRevision // 이번 일정 변경의 개정
    );
}
