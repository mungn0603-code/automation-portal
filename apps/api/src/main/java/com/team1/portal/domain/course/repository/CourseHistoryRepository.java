package com.team1.portal.domain.course.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class CourseHistoryRepository {
    private static final String HISTORY = """
            WITH history AS (
                SELECT a.id, a.action AS source, a.actor_id, a.created_at,
                    a.before_data, a.after_data, a.after_data->>'importJobId' AS import_job_id
                FROM audit_logs a
                WHERE a.target_type = 'COURSE' AND a.target_id = :courseId
                    AND a.action IN ('COURSE_UPDATE', 'COURSE_ASSIGNMENTS_UPDATE',
                        'COURSE_ENDED_ASSIGNMENTS_UPDATE', 'SCHEDULE_UPDATE', 'END_DATE_CORRECTION',
                        'CSV_IMPORT', 'COURSE_ARCHIVE', 'COURSE_RESTORE')
                    AND (a.action <> 'CSV_IMPORT' OR NOT EXISTS (
                        SELECT 1 FROM audit_logs batch
                        CROSS JOIN LATERAL jsonb_array_elements(batch.after_data->'courses') entry
                        WHERE batch.target_type = 'COURSE_IMPORT' AND batch.action = 'COURSE_IMPORT_APPLY'
                            AND batch.target_id::text = a.after_data->>'importJobId'
                            AND entry->'after'->>'id' = :courseIdText
                            AND entry->'before' IS NOT NULL AND entry->'before' <> 'null'::jsonb
                    ))
                UNION ALL
                SELECT a.id, 'COURSE_IMPORT_APPLY', a.actor_id, a.created_at,
                    entry->'before',
                    jsonb_build_object('course', entry->'after', 'actorRole', a.after_data->'actorRole'),
                    a.target_id::text
                FROM audit_logs a
                CROSS JOIN LATERAL jsonb_array_elements(a.after_data->'courses') entry
                WHERE a.target_type = 'COURSE_IMPORT' AND a.action = 'COURSE_IMPORT_APPLY'
                    AND entry->'after'->>'id' = :courseIdText
                    AND entry->'before' IS NOT NULL AND entry->'before' <> 'null'::jsonb
            )
            """;
    private static final String ITEMS = """
            SELECT h.*, u.name AS actor_name FROM history h
            LEFT JOIN users u ON u.id = h.actor_id
            ORDER BY h.created_at DESC, h.id DESC
            """;

    private final NamedParameterJdbcTemplate jdbc;

    // 과정별 감사와 CSV 작업 안의 해당 과정 변경만 합쳐 전체 건수를 계산한다.
    public long count(long courseId) {
        return jdbc.queryForObject(HISTORY + "SELECT count(*) FROM history", parameters(courseId), Long.class);
    }

    // CSV의 일정 변경은 작업 전체 변경과 중복 집계하지 않고 지정 페이지만 읽는다.
    public List<Row> find(long courseId, int page, int size) {
        var parameters = parameters(courseId).addValue("limit", size).addValue("offset", (long) page * size);
        return jdbc.query(HISTORY + ITEMS + "LIMIT :limit OFFSET :offset", parameters, this::map);
    }

    // 요청한 페이지와 무관하게 가장 최근의 실제 변경 정보를 읽는다.
    public Optional<Row> latest(long courseId) {
        return jdbc.query(HISTORY + ITEMS + "LIMIT 1", parameters(courseId), this::map).stream().findFirst();
    }

    // 숫자 대상 ID와 CSV JSON의 문자열 ID를 모두 바인딩한다.
    private MapSqlParameterSource parameters(long courseId) {
        return new MapSqlParameterSource("courseId", courseId).addValue("courseIdText", Long.toString(courseId));
    }

    // 감사 원문은 내부 변환용으로만 전달하고 공개 응답에서는 필드를 제한한다.
    private Row map(ResultSet row, int index) throws SQLException {
        return new Row(
                row.getString("id"), row.getString("source"), row.getString("actor_id"), row.getString("actor_name"),
                row.getString("before_data"), row.getString("after_data"), row.getString("import_job_id"),
                row.getTimestamp("created_at").toInstant()
        );
    }

    public record Row(
            String id, // 감사 기록 ID

            String source, // 내부 감사 종류

            String actorId, // 처리자 ID, 시스템이면 null

            String actorName, // 처리자의 현재 이름

            String beforeData, // 내부 변경 전 JSON

            String afterData, // 내부 변경 후 JSON

            String importJobId, // CSV 작업 ID, 그 외 null

            Instant createdAt // 변경 시각
    ) {
    }
}
