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

    // 운영 원본 문서·Q&A·의도·예시와 공개 사업을 기존 개발 시드와 같은 트랜잭션으로 반영한다.
    @Transactional
    public Result apply() {
        var documents = SeedCsvReader.readQuotedOriginal(
                "documents.csv", "title,doc_type,business,effective_date,file,url"
        );
        var questions = SeedCsvReader.readQuotedOriginal(
                "qa.csv", "qa_key,business,question,answer,source_doc,source_page"
        );
        var intents = SeedCsvReader.readQuotedOriginal(
                "intents.csv", "intent_key,name,business,target_type,target"
        );
        var examples = SeedCsvReader.readQuotedOriginal("intent_examples.csv", "intent_key,example");
        var result = apply(documents, questions);
        applyIntents(intents, examples);
        return new Result(result.documentCount(), result.qaCount(), intents.size(), examples.size());
    }

    // 해석한 운영 행을 반영하며 선택 입력의 빈 값은 DB null로 보존한다.
    Result apply(
            List<List<String>> documents, // 문서 원본 행
            List<List<String>> questions // Q&A 원본 행
    ) {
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
                    ON CONFLICT (title) DO UPDATE SET
                        business_scope = EXCLUDED.business_scope,
                        document_type_id = EXCLUDED.document_type_id,
                        effective_date = EXCLUDED.effective_date,
                        source_type = EXCLUDED.source_type,
                        storage_key = EXCLUDED.storage_key,
                        original_filename = EXCLUDED.original_filename,
                        external_url = EXCLUDED.external_url,
                        content_revision = documents.content_revision + CASE
                            WHEN (documents.source_type, documents.storage_key, documents.external_url)
                                IS DISTINCT FROM (EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.external_url)
                            THEN 1 ELSE 0 END,
                        index_status = CASE
                            WHEN (documents.source_type, documents.storage_key, documents.external_url)
                                IS DISTINCT FROM (EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.external_url)
                            THEN EXCLUDED.index_status ELSE documents.index_status END,
                        index_error = CASE
                            WHEN (documents.source_type, documents.storage_key, documents.external_url)
                                IS DISTINCT FROM (EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.external_url)
                            THEN NULL ELSE documents.index_error END,
                        updated_at = now()
                    RETURNING id
                    """, Long.class,
                    scope(row.get(2)), typeId, row.get(0),
                    row.get(3).isBlank() ? null : Date.valueOf(row.get(3)),
                    file ? "FILE" : "LINK",
                    file ? "seed/dummy-pack/08_문서/" + row.get(4) : null,
                    file ? row.get(4) : null, file ? null : row.get(5),
                    file ? "PENDING" : "UNSUPPORTED", actorId
            );
            replaceBusinesses("document_businesses", "document_id", documentId, row.get(2));
        }
        for (var row : questions) {
            Long documentId = row.get(4).isBlank() ? null : jdbc.queryForObject(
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
                    documentId, row.get(5).isBlank() ? null : Integer.valueOf(row.get(5))
            );
            replaceBusinesses("qa_businesses", "qa_id", questionId, row.get(1));
        }
        return new Result(documents.size(), questions.size(), 0, 0);
    }

    // 의도 키와 예시 원문으로 기존 ID를 유지하고 대상 자료와 공개 사업을 반영한다.
    private void applyIntents(
            List<List<String>> intents, // 운영 의도 원본
            List<List<String>> examples // 운영 예시 질문 원본
    ) {
        for (var row : intents) {
            Long qaId = "QA".equals(row.get(3)) ? jdbc.queryForObject(
                    "SELECT id FROM qa_entries WHERE qa_key = ?", Long.class, row.get(4)
            ) : null;
            Long documentId = "DOC".equals(row.get(3)) ? jdbc.queryForObject(
                    "SELECT id FROM documents WHERE title = ?", Long.class, row.get(4)
            ) : null;
            String path = "SCREEN".equals(row.get(3)) ? row.get(4) : null;
            long intentId = jdbc.queryForObject("""
                    INSERT INTO nlp_intents (
                        intent_key, name, business_scope, target_type, qa_id, document_id,
                        screen_path, is_active, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, true, now(), now())
                    ON CONFLICT (intent_key) DO UPDATE SET
                        name = EXCLUDED.name, business_scope = EXCLUDED.business_scope,
                        target_type = EXCLUDED.target_type, qa_id = EXCLUDED.qa_id,
                        document_id = EXCLUDED.document_id, screen_path = EXCLUDED.screen_path,
                        is_active = true, updated_at = now()
                    RETURNING id
                    """, Long.class,
                    row.get(0), row.get(1), scope(row.get(2)), row.get(3), qaId, documentId, path
            );
            replaceBusinesses("nlp_intent_businesses", "intent_id", intentId, row.get(2));
        }
        for (var row : examples) {
            long intentId = jdbc.queryForObject(
                    "SELECT id FROM nlp_intents WHERE intent_key = ?", Long.class, row.get(0)
            );
            jdbc.update("""
                    INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                    VALUES (?, ?, now()) ON CONFLICT (intent_id, example) DO NOTHING
                    """, intentId, row.get(1));
        }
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

            int qaCount, // 공개 범위와 출처를 반영한 Q&A 수

            int intentCount, // 운영 의도 원본 반영 수

            int exampleCount // 운영 예시 원본 반영 수
    ) {
    }
}
