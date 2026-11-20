package com.team1.portal.domain.settingstransfer;

import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SettingsExportPersistenceTest extends TaskContractPersistenceSupport {
    @Autowired
    private JdbcTemplate jdbc;

    // 실제 DB의 템플릿을 환경 간 식별자로 반환하며 DB ID와 운영 버전은 노출하지 않는다.
    @Test
    void downloadsTemplatesUsingPortableReferences() throws Exception {
        var result = mvc.perform(get("/api/admin/export").param("kind", "templates").session(session(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"portal-templates.json\""))
                .andExpect(jsonPath("$.schemaVersion").value(1))
                .andExpect(jsonPath("$.kind").value("templates"))
                .andReturn();
        var entries = mapper.readTree(result.getResponse().getContentAsString()).get("data");
        var item = StreamSupport.stream(entries.spliterator(), false)
                .filter(entry -> course.getExternalKey().equals(entry.get("templateKey").asString()))
                .findFirst().orElseThrow();

        assertThat(item.get("businessName").asString())
                .isEqualTo(course.getBusiness().getName());
        assertThat(item.get("areaCode").asString()).isEqualTo(ownArea.getCode());
        assertThat(item.get("referenceType").asString()).isEqualTo("COURSE_END");
        assertThat(item.get("defaultOffsetDays").asInt()).isEqualTo(1);
        assertThat(item.has("id") || item.has("version")).isFalse();
    }

    // 의도 대상 Q&A와 공개 사업을 환경 간 키로 연결하고 예시 질문 순서를 보존한다.
    @Test
    void downloadsIntentsAndQaWithPortableTargets() throws Exception {
        String key = UUID.randomUUID().toString();
        Long qaId = jdbc.queryForObject("""
                INSERT INTO qa_entries (qa_key, question, answer, business_scope, created_at, updated_at)
                VALUES (?, '등록 질문', '등록 답변', 'SELECTED', now(), now()) RETURNING id
                """, Long.class, key);
        jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) VALUES (?, ?)", qaId, course.getBusiness().getId());
        Long intentId = jdbc.queryForObject("""
                INSERT INTO nlp_intents (intent_key, name, business_scope, target_type, qa_id, created_at, updated_at)
                VALUES (?, '테스트 의도', 'ALL', 'QA', ?, now(), now()) RETURNING id
                """, Long.class, key, qaId);
        jdbc.update("""
                INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                VALUES (?, '두 번째가 될 법한 질문', now()), (?, '먼저 정렬되는 질문', now())
                """, intentId, intentId);

        String qa = "$.data[?(@.qaKey == '%s')]".formatted(key);
        mvc.perform(get("/api/admin/export").param("kind", "qa").session(session(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath(qa + ".answer").value(contains("등록 답변")))
                .andExpect(jsonPath(qa + ".businessNames[0]")
                        .value(contains(course.getBusiness().getName())));
        String intent = "$.data[?(@.intentKey == '%s')]".formatted(key);
        mvc.perform(get("/api/admin/export").param("kind", "intents").session(session(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath(intent + ".qaKey").value(contains(key)))
                .andExpect(jsonPath(intent + ".exampleQuestions[0]")
                        .value(contains("두 번째가 될 법한 질문")));
    }

    // 관리자 권한을 가진 세션으로만 설정 파일을 받을 수 있다.
    @Test
    void deniesExportToNonAdmin() throws Exception {
        mvc.perform(get("/api/admin/export").param("kind", "lists").session(session(leader)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }
}
