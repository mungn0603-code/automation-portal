package com.team1.portal.domain.settingstransfer;

import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SettingsExportPersistenceTest extends TaskContractPersistenceSupport {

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

    // 관리자 권한을 가진 세션으로만 설정 파일을 받을 수 있다.
    @Test
    void deniesExportToNonAdmin() throws Exception {
        mvc.perform(get("/api/admin/export").param("kind", "lists").session(session(leader)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }
}
