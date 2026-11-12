package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.storage.DocumentFileStorage.StoredFile;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class DocumentRepository {
    private final JdbcTemplate jdbc;

    // 비활성·없는 문서 종류를 새 문서에 연결하지 않는다.
    public boolean activeTypeExists(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM document_types WHERE id = ? AND is_active = true)", Boolean.class, id
        ));
    }

    // 삭제된 메타데이터도 제목 고유 제약의 대상에 포함한다.
    public boolean titleExists(String title) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM documents WHERE title = ?)", Boolean.class, title
        ));
    }

    // 파일 저장 키와 메타데이터·공개 사업을 호출자의 트랜잭션에서 함께 등록한다.
    public long create(
            DocumentCreateRequest request, // 제목·분류·공개 범위·시행일
            StoredFile file, // 저장이 끝난 PDF 키와 표시용 파일명
            List<Long> businessIds, // 검증·정렬한 공개 사업 ID
            long actorId, // 실제 등록 관리자 ID
            Instant now // 서버 등록 시각
    ) {
        long id = jdbc.queryForObject("""
                INSERT INTO documents (title, document_type_id, business_scope, effective_date,
                    source_type, storage_key, original_filename, index_status, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'FILE', ?, ?, 'PENDING', ?, ?, ?) RETURNING id
                """, Long.class, request.title(), Long.parseLong(request.documentTypeId()), request.businessScope(),
                request.effectiveDate(), file.key(), file.originalFilename(), actorId,
                Timestamp.from(now), Timestamp.from(now));
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO document_businesses (document_id, business_id) VALUES (?, ?)", id, businessId);
        }
        return id;
    }
}
