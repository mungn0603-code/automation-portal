package com.team1.portal.global.seed;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.util.List;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class NlpSeedService {
    private final JdbcTemplate jdbc;

    // 운영 원본 문서 메타데이터·Q&A·공개 사업을 기존 개발 시드와 같은 트랜잭션으로 반영한다.
    @Transactional
    public Result apply() {
        var documents = SeedCsvReader.readQuotedOriginal(
                "documents.csv", "title,doc_type,business,effective_date,file,url"
        );
        var questions = SeedCsvReader.readQuotedOriginal(
                "qa.csv", "qa_key,business,question,answer,source_doc,source_page"
        );
        long actorId = jdbc.queryForObject(
                "SELECT id FROM users WHERE email = 'admin01@example.com'", Long.class
        );
        for (var row : documents) {
            jdbc.update("INSERT INTO document_types (name) VALUES (?) ON CONFLICT (name) DO NOTHING", row.get(1));
            long typeId = jdbc.queryForObject(
                    "SELECT id FROM document_types WHERE name = ?", Long.class, row.get(1)
            );
            boolean file = !row.get(4).isBlank();
            long documentId = jdbc.queryForObject("""
                    INSERT INTO documents (
                        business_scope, document_type_id, title, effective_date, source_type,
                        storage_key, original_filename, external_url, index_status,
                        created_by, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                    ON CONFLICT (title) DO UPDATE SET business_scope = EXCLUDED.business_scope
                    RETURNING id
                    """, Long.class,
                    scope(row.get(2)), typeId, row.get(0), Date.valueOf(row.get(3)),
                    file ? "FILE" : "LINK",
                    file ? "seed/dummy-pack/08_문서/" + row.get(4) : null,
                    file ? row.get(4) : null, file ? null : row.get(5),
                    file ? "PENDING" : "UNSUPPORTED", actorId
            );
            replaceBusinesses("document_businesses", "document_id", documentId, row.get(2));
        }
        for (var row : questions) {
            long documentId = jdbc.queryForObject(
                    "SELECT id FROM documents WHERE title = ?", Long.class, row.get(4)
            );
            long questionId = jdbc.queryForObject("""
                    INSERT INTO qa_entries (
                        business_scope, qa_key, question, answer, source_document_id,
                        source_page, is_active, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, true, now(), now())
                    ON CONFLICT (qa_key) DO UPDATE SET
                        business_scope = EXCLUDED.business_scope,
                        question = EXCLUDED.question, answer = EXCLUDED.answer,
                        source_document_id = EXCLUDED.source_document_id,
                        source_page = EXCLUDED.source_page, is_active = true, updated_at = now()
                    RETURNING id
                    """, Long.class,
                    scope(row.get(1)), row.get(0), row.get(2), row.get(3),
                    documentId, Integer.parseInt(row.get(5))
            );
            replaceBusinesses("qa_businesses", "qa_id", questionId, row.get(1));
        }
        return new Result(documents.size(), questions.size());
    }

    // 사업이 비어 있으면 공통 공개하고 값이 있으면 지정 사업에만 공개한다.
    private String scope(String businesses) {
        return businesses.isBlank() ? "ALL" : "SELECTED";
    }

    // 내부 고정 테이블의 사업 연결을 교체하며 없는 사업명은 전체 입력을 롤백한다.
    private void replaceBusinesses(String table, String column, long id, String businesses) {
        List<Long> businessIds = businesses.isBlank() ? List.of() :
                java.util.Arrays.stream(businesses.split(";"))
                        .map(name -> jdbc.queryForObject(
                                "SELECT id FROM businesses WHERE name = ?", Long.class, name.strip()
                        ))
                        .toList();
        jdbc.update("DELETE FROM " + table + " WHERE " + column + " = ?", id);
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO " + table + " (" + column + ", business_id) VALUES (?, ?)", id, businessId);
        }
    }

    public record Result(
            int documentCount, // 원본 문서 메타데이터 수. PDF 색인은 별도 실행

            int qaCount // 공개 범위와 출처를 반영한 Q&A 수
    ) {
    }
}
