package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.IssueNotice;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Digest;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.AdminDigest;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.DeadlineCounts;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.LeaderDigest;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Component
class MessengerDigestFormatter {
    private static final int SECTION_LIMIT = 450;
    private static final String MORE = "\n… 나머지는 포털에서 확인해 주세요.";

    // 역할별 목록이 길어져도 각 요약을 한 메시지에 담는다.
    String format(
            String name, // 수신자 표시 이름
            LocalDate date, // 한국 시간 기준 발송일
            Digest assignee, // 담당 업무, 없으면 null
            LeaderDigest leader, // 리더 마감 요약, 없으면 null
            AdminDigest admin, // 관리자 마감 요약, 없으면 null
            List<IssueNotice> issues // 확인할 미해결 불일치
    ) {
        var message = new StringBuilder(date + " " + inline(name) + "님 일일 업무 알림");
        if (assignee != null) {
            message.append(section("담당 업무 (" + assignee.entries().size() + "건)", assignee.entries().stream()
                    .map(item -> {
                        String marker = switch (item.stage()) {
                            case OVERDUE -> "🔴";
                            case DUE_SOON -> "🟠";
                            case UPCOMING -> "•";
                        };
                        String status = switch (item.stage()) {
                            case OVERDUE -> "기한 지남";
                            case DUE_SOON -> "임박";
                            case UPCOMING -> "7일 이내";
                        };
                        return marker + " " + inline(item.courseName()) + " / " + inline(item.title())
                                + " · " + item.dueDate() + " " + status;
                    }).toList()));
        }
        if (leader != null) {
            var rows = new ArrayList<String>();
            for (var course : leader.courses()) {
                rows.add("• " + inline(course.courseName()) + " · " + counts(course.counts()));
            }
            for (var item : leader.entries()) {
                rows.add("  " + item.dueDate() + " · " + inline(item.courseName()) + " / " + inline(item.title()));
            }
            message.append(section("리더 과정 요약", rows));
        }
        if (admin != null) {
            message.append(section("관리자 담당자별 요약", admin.assignees().stream()
                    .map(item -> "• " + inline(item.assignee().name()) + " · " + counts(item.counts()))
                    .toList()));
        }
        if (!issues.isEmpty()) {
            message.append(section("완료 업무 확인 필요 (" + issues.size() + "건)", issues.stream()
                    .map(issue -> "• " + inline(issue.courseName()) + " / " + inline(issue.title())
                            + " · " + switch (issue.type()) {
                                case SCHEDULE_MISMATCH -> "일정 변경";
                                case TEMPLATE_MISMATCH -> "템플릿 변경";
                            }).toList()));
        }
        return message.toString();
    }

    // 항목 중간에서 자르지 않고 생략 안내를 남긴다.
    private String section(String heading, List<String> rows) {
        var section = new StringBuilder("\n\n" + heading);
        for (String row : rows) {
            if (section.length() + 1 + row.length() + MORE.length() > SECTION_LIMIT) {
                return section.append(MORE).toString();
            }
            section.append('\n').append(row);
        }
        return section.toString();
    }

    // 마감 상태별 집계 문구를 통일한다.
    private String counts(DeadlineCounts counts) {
        return "기한 지남 " + counts.overdue() + "건 · 임박 " + counts.dueSoon() + "건";
    }

    // 이름이나 제목 하나가 한 메시지의 공간을 모두 차지하지 않도록 줄을 정리한다.
    private String inline(String value) {
        String line = value.replaceAll("\\R", " ");
        int length = line.codePointCount(0, line.length());
        return length <= 60 ? line : line.substring(0, line.offsetByCodePoints(0, 60)) + "…";
    }
}
