package com.team1.portal.domain.document.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class DocumentIndexRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 원본 작업 하나만 임대하고 외부 호출 전에 트랜잭션을 종료한다.
    public Claim claim(Instant now, Duration lease) {
        var parameters = new MapSqlParameterSource("now", Timestamp.from(now));
        var rows = jdbc.query("""
                SELECT id, title, storage_key, original_filename, content_revision, index_generation,
                    index_attempts, deleted_at IS NOT NULL AS deleted
                FROM documents
                WHERE (source_type = 'FILE' OR deleted_at IS NOT NULL)
                    AND index_next_attempt_at <= :now
                    AND (index_token IS NULL OR index_lease_until <= :now)
                ORDER BY index_next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, parameters, (row, index) -> new Claim(
                row.getLong("id"), row.getString("title"), row.getString("storage_key"),
                row.getString("original_filename"), row.getInt("content_revision"), row.getLong("index_generation"),
                row.getInt("index_attempts"), row.getBoolean("deleted"), UUID.randomUUID()
        ));
        if (rows.isEmpty()) {
            return null;
        }
        var claim = rows.getFirst();
        jdbc.update("""
                UPDATE documents SET index_status = 'PROCESSING', index_token = :token,
                    index_lease_until = :until WHERE id = :id
                """, parameters.addValue("id", claim.id()).addValue("token", claim.token())
                .addValue("until", Timestamp.from(now.plus(lease))));
        return claim;
    }

    // 삭제된 문서의 모든 버전 파일 키를 가져오며 공유 원본의 실제 삭제는 저장소 정책에 맡긴다.
    public java.util.List<String> fileKeys(long id) {
        return jdbc.query("""
                SELECT storage_key FROM document_versions WHERE document_id = :id AND storage_key IS NOT NULL
                UNION SELECT storage_key FROM documents WHERE id = :id AND storage_key IS NOT NULL
                """, new MapSqlParameterSource("id", id), (row, index) -> row.getString("storage_key"));
    }

    // 토큰·원본 판·예약 세대를 함께 확인해 삭제·재시도·시드 변경을 오래된 결과로 덮어쓰지 않는다.
    public void finish(
            Claim claim, // 실행권·내용 판·예약 세대
            String status, // 완료 후 색인 상태
            String error, // 원문 없는 실패 코드
            int attempts, // 현재 판의 연속 실패 수
            Instant next, // 다음 재시도 시각, null이면 자동 시도 중단
            Instant now, // 이번 처리 완료 시각
            Integer pageCount // 현재 판의 색인 성공 쪽수, 삭제·실패이면 null
    ) {
        // 파일 교체·삭제와 같은 순서로 문서를 먼저 잠근 뒤 버전 행을 갱신한다.
        var owned = jdbc.query("SELECT id FROM documents WHERE id = :id AND index_token = :token FOR UPDATE",
                new MapSqlParameterSource("id", claim.id()).addValue("token", claim.token()),
                (row, index) -> row.getLong("id"));
        if (owned.isEmpty()) {
            return;
        }
        if (!claim.deleted() && error == null && pageCount != null) {
            jdbc.update("""
                    UPDATE document_versions v SET page_count = :pages
                    FROM documents d WHERE d.id = v.document_id AND d.id = :id
                        AND v.content_revision = :revision AND d.content_revision = :revision
                        AND d.index_generation = :generation AND d.index_token = :token
                    """, new MapSqlParameterSource("id", claim.id()).addValue("pages", pageCount)
                    .addValue("revision", claim.revision()).addValue("generation", claim.generation())
                    .addValue("token", claim.token()));
        }
        jdbc.update("""
                UPDATE documents SET
                    index_status = CASE WHEN content_revision = :revision AND index_generation = :generation
                        THEN :status ELSE index_status END,
                    index_error = CASE WHEN content_revision = :revision AND index_generation = :generation
                        THEN :error ELSE index_error END,
                    index_attempts = CASE WHEN content_revision = :revision AND index_generation = :generation
                        THEN :attempts ELSE index_attempts END,
                    index_next_attempt_at = CASE WHEN content_revision = :revision AND index_generation = :generation
                        THEN :next ELSE index_next_attempt_at END,
                    page_count = CASE WHEN NOT :deleted AND :error IS NULL AND :pages IS NOT NULL
                        AND content_revision = :revision AND index_generation = :generation
                        THEN :pages ELSE page_count END,
                    cleanup_completed_at = CASE WHEN :deleted AND :error IS NULL
                        AND content_revision = :revision AND index_generation = :generation
                        THEN :now ELSE cleanup_completed_at END,
                    index_token = NULL, index_lease_until = NULL
                WHERE id = :id AND index_token = :token
                """, new MapSqlParameterSource("id", claim.id()).addValue("token", claim.token())
                .addValue("revision", claim.revision()).addValue("generation", claim.generation())
                .addValue("deleted", claim.deleted()).addValue("status", status)
                .addValue("error", error, java.sql.Types.VARCHAR).addValue("attempts", attempts)
                .addValue("next", next == null ? null : Timestamp.from(next), java.sql.Types.TIMESTAMP)
                .addValue("now", Timestamp.from(now)).addValue("pages", pageCount, java.sql.Types.INTEGER));
    }

    public record Claim(
            long id, // DB 문서 ID

            String title, // 색인 제목

            String storageKey, // 파일 키 또는 불변 시드 경로

            String filename, // 표시용 파일명

            int revision, // 파일 내용 판

            long generation, // 재시도 예약 세대

            int attempts, // 연속 실패 수

            boolean deleted, // 색인 대신 삭제 정리가 필요한지 여부

            UUID token // 실행권 토큰
    ) {
    }
}
