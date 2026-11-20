package com.team1.portal.domain.integration.repository;

import com.team1.portal.domain.integration.dto.CourseSummaryResponse;
import com.team1.portal.domain.integration.dto.CourseSummaryResponse.NextDue;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class CourseSummaryRepository {
    private static final String BUSINESS_COURSES = """
            FROM courses c
            JOIN businesses b ON b.id = c.business_id AND b.is_active
            WHERE c.business_id = :businessId
              AND c.deleted_at IS NULL
              AND (:fromDate IS NULL OR c.start_date >= :fromDate)
            """;

    private static final String SUMMARIES = """
            SELECT c.external_key, totals.total, totals.done, totals.overdue, totals.due_soon,
                   totals.awaiting_review, totals.last_activity_at, upcoming.title_snapshot,
                   upcoming.due_date, upcoming.raw_due_date, upcoming.shift_reason
            FROM selected_courses c
            CROSS JOIN LATERAL (
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE t.status IN ('DONE', 'REVIEWED')) AS done,
                       count(*) FILTER (WHERE t.status = 'TODO' AND t.due_date < :today) AS overdue,
                       count(*) FILTER (WHERE t.status = 'TODO' AND t.due_date BETWEEN :today AND :dueSoonEnd) AS due_soon,
                       count(*) FILTER (WHERE t.status = 'DONE' AND t.requires_review_snapshot) AS awaiting_review,
                       max(activity.created_at) AS last_activity_at
                FROM tasks t
                LEFT JOIN LATERAL (
                    SELECT max(a.created_at) AS created_at
                    FROM task_action_logs a WHERE a.task_id = t.id
                ) activity ON true
                WHERE t.course_id = c.id AND NOT t.is_superseded AND t.due_date IS NOT NULL
            ) totals
            LEFT JOIN LATERAL (
                SELECT t.title_snapshot, t.due_date, t.raw_due_date, t.shift_reason
                FROM tasks t
                WHERE t.course_id = c.id AND NOT t.is_superseded AND t.status = 'TODO'
                  AND t.due_date >= :today
                ORDER BY t.due_date, t.id
                LIMIT 1
            ) upcoming ON true
            ORDER BY c.start_date, c.external_key
            """;

    private final NamedParameterJdbcTemplate jdbc;

    // 토큰에 지정된 활성 사업 안에서만 외부 키로 과정을 찾는다.
    public Optional<CourseSummaryResponse> find(
            long clientId, String externalKey, LocalDate today, LocalDate dueSoonEnd
    ) {
        var parameters = deadlineParameters(today, dueSoonEnd)
                .addValue("clientId", clientId)
                .addValue("externalKey", externalKey);
        return jdbc.query("""
                WITH selected_courses AS (
                    SELECT c.id, c.external_key, c.start_date
                    FROM courses c
                    JOIN businesses b ON b.id = c.business_id AND b.is_active
                    JOIN api_client_businesses ac ON ac.business_id = b.id AND ac.api_client_id = :clientId
                    WHERE c.external_key = :externalKey AND c.deleted_at IS NULL
                )
                """ + SUMMARIES, parameters, (row, index) -> summary(row)).stream().findFirst();
    }

    // 페이지에 포함된 과정만 업무 집계하고 시작일·외부 키 순서를 유지한다.
    public List<CourseSummaryResponse> findPage(
            long businessId, // 조회 사업 ID
            LocalDate from, // 시작일 하한, 없으면 null
            int size, // 페이지 크기
            long offset, // 앞에서 건너뛸 과정 수
            LocalDate today, // 한국 날짜의 오늘
            LocalDate dueSoonEnd // 임박 기준 마지막 날짜
    ) {
        var parameters = deadlineParameters(today, dueSoonEnd)
                .addValue("businessId", businessId)
                .addValue("fromDate", from, Types.DATE)
                .addValue("size", size)
                .addValue("offset", offset);
        return jdbc.query("""
                WITH selected_courses AS (
                    SELECT c.id, c.external_key, c.start_date
                """ + BUSINESS_COURSES + """
                    ORDER BY c.start_date, c.external_key
                    LIMIT :size OFFSET :offset
                )
                """ + SUMMARIES, parameters, (row, index) -> summary(row));
    }

    // 업무가 아직 없는 과정도 목록의 전체 건수에 포함한다.
    public long count(long businessId, LocalDate from) {
        var parameters = new MapSqlParameterSource("businessId", businessId).addValue("fromDate", from, Types.DATE);
        return jdbc.queryForObject("SELECT count(*) " + BUSINESS_COURSES, parameters, Long.class);
    }

    // 기한 지남과 임박 판정에 같은 기준 날짜를 적용한다.
    private MapSqlParameterSource deadlineParameters(LocalDate today, LocalDate dueSoonEnd) {
        return new MapSqlParameterSource("today", today).addValue("dueSoonEnd", dueSoonEnd);
    }

    // 요약 공개 항목만 매핑하며 마감 업무나 처리 기록이 없으면 null로 반환한다.
    private CourseSummaryResponse summary(ResultSet row) throws SQLException {
        LocalDate dueDate = row.getObject("due_date", LocalDate.class);
        NextDue nextDue = dueDate == null ? null : new NextDue(
                row.getString("title_snapshot"), dueDate, row.getObject("raw_due_date", LocalDate.class),
                row.getString("shift_reason")
        );
        var lastActivity = row.getTimestamp("last_activity_at");
        return new CourseSummaryResponse(
                row.getString("external_key"), row.getLong("total"), row.getLong("done"),
                row.getLong("overdue"), row.getLong("due_soon"), row.getLong("awaiting_review"),
                nextDue, lastActivity == null ? null : lastActivity.toInstant()
        );
    }
}
