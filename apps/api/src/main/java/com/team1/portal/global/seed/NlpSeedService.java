package com.team1.portal.global.seed;

import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class NlpSeedService {
    private final JdbcTemplate jdbc;
    private final NlpKnowledgeStateRepository knowledge;
    private final Clock clock;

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
        return apply(documents, questions, intents, examples);
    }

    // 문서·Q&A 부분 반영도 같은 판 잠금과 변경 판정을 적용한다.
    @Transactional
    Result apply(
            List<List<String>> documents, // 문서 원본 행
            List<List<String>> questions // Q&A 원본 행
    ) {
        return apply(documents, questions, List.of(), List.of());
    }

    // 관리 저장과 같은 판 잠금 안에서 실제 원본 변경을 반영하고 판은 한 번만 증가시킨다.
    @Transactional
    Result apply(
            List<List<String>> documents, // 문서 원본 행
            List<List<String>> questions, // Q&A 원본 행
            List<List<String>> intents, // 의도 원본 행
            List<List<String>> examples // 추가할 예시 원본 행
    ) {
        knowledge.lockRevision();
        boolean sourcesChanged = applySources(documents, questions);
        boolean intentsChanged = applyIntents(intents, examples);
        if (sourcesChanged || intentsChanged) {
            knowledge.advance(clock.instant().truncatedTo(ChronoUnit.MICROS));
        }
        return new Result(documents.size(), questions.size(), intents.size(), examples.size());
    }

    // 문서·Q&A의 실제 변경과 공개 사업 연결 변경 여부를 합산한다.
    private boolean applySources(
            List<List<String>> documents, // 문서 원본 행
            List<List<String>> questions // Q&A 원본 행
    ) {
        boolean changed = false;
        long actorId = jdbc.queryForObject(
                "SELECT id FROM users WHERE email = 'admin01@example.com'", Long.class
        );
        for (var row : documents) {
            jdbc.update("INSERT INTO document_types (name) VALUES (?) ON CONFLICT (name) DO NOTHING", row.get(1));
            long typeId = jdbc.queryForObject(
                    "SELECT id FROM document_types WHERE name = ?", Long.class, row.get(1)
            );
            boolean file = !row.get(4).isBlank();
            var document = upsert("documents", "title", row.get(0), """
                    INSERT INTO documents (
                        business_scope, document_type_id, title, effective_date, source_type,
                        storage_key, original_filename, external_url, index_status,
                        created_by, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                    ON CONFLICT (title) WHERE deleted_at IS NULL DO UPDATE SET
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
                        index_next_attempt_at = CASE
                            WHEN (documents.source_type, documents.storage_key, documents.external_url)
                                IS DISTINCT FROM (EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.external_url)
                            THEN now() ELSE documents.index_next_attempt_at END,
                        index_attempts = CASE
                            WHEN (documents.source_type, documents.storage_key, documents.external_url)
                                IS DISTINCT FROM (EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.external_url)
                            THEN 0 ELSE documents.index_attempts END,
                        updated_at = now()
                    WHERE (documents.business_scope, documents.document_type_id, documents.effective_date,
                        documents.source_type, documents.storage_key, documents.original_filename, documents.external_url)
                        IS DISTINCT FROM (EXCLUDED.business_scope, EXCLUDED.document_type_id, EXCLUDED.effective_date,
                        EXCLUDED.source_type, EXCLUDED.storage_key, EXCLUDED.original_filename, EXCLUDED.external_url)
                    RETURNING id
                    """,
                    scope(row.get(2)), typeId, row.get(0),
                    row.get(3).isBlank() ? null : Date.valueOf(row.get(3)),
                    file ? "FILE" : "LINK",
                    file ? "seed/dummy-pack/08_문서/" + row.get(4) : null,
                    file ? row.get(4) : null, file ? null : row.get(5),
                    file ? "PENDING" : "UNSUPPORTED", actorId
            );
            changed |= document.changed();
            changed |= replaceBusinesses("document_businesses", "document_id", document.id(), row.get(2));
        }
        for (var row : questions) {
            Long documentId = row.get(4).isBlank() ? null : jdbc.queryForObject(
                    "SELECT id FROM documents WHERE title = ? AND deleted_at IS NULL", Long.class, row.get(4)
            );
            var question = upsert("qa_entries", "qa_key", row.get(0), """
                    INSERT INTO qa_entries (
                        business_scope, qa_key, question, answer, source_document_id,
                        source_page, is_active, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, true, now(), now())
                    ON CONFLICT (qa_key) DO UPDATE SET
                        business_scope = EXCLUDED.business_scope,
                        question = EXCLUDED.question, answer = EXCLUDED.answer,
                        source_document_id = EXCLUDED.source_document_id,
                        source_page = EXCLUDED.source_page, is_active = true, updated_at = now()
                    WHERE (qa_entries.business_scope, qa_entries.question, qa_entries.answer,
                        qa_entries.source_document_id, qa_entries.source_page, qa_entries.is_active)
                        IS DISTINCT FROM (EXCLUDED.business_scope, EXCLUDED.question, EXCLUDED.answer,
                        EXCLUDED.source_document_id, EXCLUDED.source_page, EXCLUDED.is_active)
                    RETURNING id
                    """,
                    scope(row.get(1)), row.get(0), row.get(2), row.get(3),
                    documentId, row.get(5).isBlank() ? null : Integer.valueOf(row.get(5))
            );
            changed |= question.changed();
            changed |= replaceBusinesses("qa_businesses", "qa_id", question.id(), row.get(1));
        }
        return changed;
    }

    // 의도 키와 예시 원문으로 기존 ID를 유지하고 대상 자료와 공개 사업을 반영한다.
    private boolean applyIntents(
            List<List<String>> intents, // 운영 의도 원본
            List<List<String>> examples // 운영 예시 질문 원본
    ) {
        boolean changed = false;
        for (var row : intents) {
            Long qaId = "QA".equals(row.get(3)) ? jdbc.queryForObject(
                    "SELECT id FROM qa_entries WHERE qa_key = ?", Long.class, row.get(4)
            ) : null;
            Long documentId = "DOC".equals(row.get(3)) ? jdbc.queryForObject(
                    "SELECT id FROM documents WHERE title = ? AND deleted_at IS NULL", Long.class, row.get(4)
            ) : null;
            String path = "SCREEN".equals(row.get(3)) ? row.get(4) : null;
            var intent = upsert("nlp_intents", "intent_key", row.get(0), """
                    INSERT INTO nlp_intents (
                        intent_key, name, business_scope, target_type, qa_id, document_id,
                        screen_path, is_active, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, true, now(), now())
                    ON CONFLICT (intent_key) DO UPDATE SET
                        name = EXCLUDED.name, business_scope = EXCLUDED.business_scope,
                        target_type = EXCLUDED.target_type, qa_id = EXCLUDED.qa_id,
                        document_id = EXCLUDED.document_id, screen_path = EXCLUDED.screen_path,
                        is_active = true, updated_at = now()
                    WHERE (nlp_intents.name, nlp_intents.business_scope, nlp_intents.target_type,
                        nlp_intents.qa_id, nlp_intents.document_id, nlp_intents.screen_path, nlp_intents.is_active)
                        IS DISTINCT FROM (EXCLUDED.name, EXCLUDED.business_scope, EXCLUDED.target_type,
                        EXCLUDED.qa_id, EXCLUDED.document_id, EXCLUDED.screen_path, EXCLUDED.is_active)
                    RETURNING id
                    """,
                    row.get(0), row.get(1), scope(row.get(2)), row.get(3), qaId, documentId, path
            );
            changed |= intent.changed();
            changed |= replaceBusinesses("nlp_intent_businesses", "intent_id", intent.id(), row.get(2));
        }
        for (var row : examples) {
            long intentId = jdbc.queryForObject(
                    "SELECT id FROM nlp_intents WHERE intent_key = ?", Long.class, row.get(0)
            );
            changed |= jdbc.update("""
                    INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                    VALUES (?, ?, now()) ON CONFLICT (intent_id, example) DO NOTHING
                    """, intentId, row.get(1)) > 0;
        }
        return changed;
    }

    // 사업이 비어 있으면 공통 공개하고 값이 있으면 지정 사업에만 공개한다.
    private String scope(String businesses) {
        return businesses.isBlank() ? "ALL" : "SELECTED";
    }

    // 내부 고정 테이블의 사업 연결을 교체하며 없는 사업명은 전체 입력을 롤백한다.
    private boolean replaceBusinesses(
            String table, // 내부 고정 연결 테이블
            String column, // 문서·Q&A·의도를 가리키는 컬럼
            long id, // 연결할 원본 ID
            String businesses // 세미콜론으로 구분한 사업명, 빈 값은 전체 공개
    ) {
        List<Long> businessIds = businesses.isBlank() ? List.of() :
                java.util.Arrays.stream(businesses.split(";"))
                        .map(name -> jdbc.queryForObject(
                                "SELECT id FROM businesses WHERE name = ?", Long.class, name.strip()
                        ))
                        .sorted()
                        .toList();
        var existing = jdbc.queryForList(
                "SELECT business_id FROM " + table + " WHERE " + column + " = ? ORDER BY business_id", Long.class, id
        );
        if (existing.equals(businessIds)) {
            return false;
        }
        jdbc.update("DELETE FROM " + table + " WHERE " + column + " = ?", id);
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO " + table + " (" + column + ", business_id) VALUES (?, ?)", id, businessId);
        }
        return true;
    }

    // 고정된 내부 테이블의 조건부 UPSERT 결과로 실제 변경과 기존 ID를 함께 반환한다.
    private UpsertResult upsert(
            String table, // 내부 호출에서 지정한 테이블
            String keyColumn, // 원본을 식별할 고유 키 컬럼
            String key, // 원본의 제목 또는 키
            String sql, // 내용이 다를 때만 갱신하는 SQL
            Object... values // 저장할 원본 필드
    ) {
        var ids = jdbc.queryForList(sql, Long.class, values);
        if (!ids.isEmpty()) {
            return new UpsertResult(ids.getFirst(), true);
        }
        String visible = "documents".equals(table) ? " AND deleted_at IS NULL" : "";
        long id = jdbc.queryForObject(
                "SELECT id FROM " + table + " WHERE " + keyColumn + " = ?" + visible, Long.class, key
        );
        return new UpsertResult(id, false);
    }

    private record UpsertResult(
            long id, // 신규 또는 기존 원본 ID

            boolean changed // 실제 삽입 또는 내용 변경 여부
    ) {
    }

    public record Result(
            int documentCount, // 원본 문서 메타데이터 수. PDF 색인은 별도 실행

            int qaCount, // 공개 범위와 출처를 반영한 Q&A 수

            int intentCount, // 운영 의도 원본 반영 수

            int exampleCount // 운영 예시 원본 반영 수
    ) {
    }
}
