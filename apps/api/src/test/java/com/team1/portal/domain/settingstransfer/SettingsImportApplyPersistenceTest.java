package com.team1.portal.domain.settingstransfer;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.nlp.repository.QuestionRetentionRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.service.SettingsImportApplyService;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SettingsImportApplyPersistenceTest extends TaskContractPersistenceSupport {
    @Autowired
    private BusinessRepository businesses;

    @Autowired
    private AreaRepository areas;

    @Autowired
    private OrgUnitRepository orgUnits;

    @Autowired
    private SettingsImportApplyService service;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private TaskTemplateRepository templates;

    @Autowired
    private NlpQaRepository qa;

    @Autowired
    private NlpIntentRepository intents;

    @Autowired
    private NlpKnowledgeStateRepository knowledge;

    @Autowired
    private QuestionRetentionRepository retention;

    // 명시적으로 적용하면 영역 코드와 조직 폐쇄 여부를 보존하고 재적용 시 버전이 유지된다.
    @Test
    void appliesPortableListsWithoutDuplicatingRows() throws Exception {
        String key = UUID.randomUUID().toString();
        var upload = file("lists", new SettingsExport.Lists(
                List.of(new SettingsExport.Business(key, 4, false)),
                List.of(new SettingsExport.Area(key, key, 3, false, true)),
                List.of(new SettingsExport.OrgUnit(key, 2, true, true))
        ));
        mvc.perform(multipart("/api/admin/import").file(upload).param("kind", "lists")
                        .session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isBadRequest());
        assertThat(businesses.findByName(key)).isEmpty();

        applyFile("lists", upload, 3);
        var exported = download("lists").get("data");
        var selected = mapper.createObjectNode();
        selected.set("businesses", selectedRows(exported.get("businesses"), "name", key));
        selected.set("areas", selectedRows(exported.get("areas"), "code", key));
        selected.set("orgUnits", selectedRows(exported.get("orgUnits"), "name", key));
        applyFile("lists", file("lists", selected), 3);
        entityManager.clear();
        assertThat(businesses.findByName(key).orElseThrow().isActive()).isFalse();
        assertThat(areas.findByCode(key).orElseThrow().isAllowCrossAreaView()).isTrue();
        var org = orgUnits.findByName(key).orElseThrow();
        assertThat(org.isClosed()).isTrue();
        assertThat(org.getVersion()).isZero();
    }

    // 대상 환경의 템플릿 키를 찾아 기존 업무를 재계산하고 새 비활성 템플릿은 신규 업무를 만들지 않는다.
    @Test
    void appliesTemplateFileAndRecalculatesExistingTasks() throws Exception {
        String businessName = course.getBusiness().getName();
        Long businessId = course.getBusiness().getId();
        String existingKey = course.getExternalKey();
        String newKey = UUID.randomUUID().toString();
        var upload = file("templates", List.of(template(businessName, existingKey, true),
                template(businessName, newKey, false)));
        applyFile("templates", upload, 2);
        var exported = download("templates").get("data");
        applyFile("templates", file("templates", selectedRows(exported, "templateKey", existingKey, newKey)), 2);

        entityManager.clear();
        var updated = templates.findByBusiness_IdAndTemplateKey(businessId, existingKey).orElseThrow();
        assertThat(updated.getRevision()).isEqualTo(2);
        assertThat(updated.getDefaultOffsetDays()).isEqualTo(-2);
        var generatedTask = entityManager.find(Task.class, task.getId());
        assertThat(generatedTask.getTitleSnapshot()).isEqualTo("이관된 업무");
        assertThat(generatedTask.getDueDate()).isBefore(course.getEndDate());
        var created = templates.findByBusiness_IdAndTemplateKey(businessId, newKey).orElseThrow();
        assertThat(created.isActive()).isFalse();
        assertThat(created.getRevision()).isEqualTo(1);
    }

    // 같은 사업과 영역의 템플릿 파일 항목을 구성한다.
    private SettingsExport.Template template(String businessName, String key, boolean active) {
        return new SettingsExport.Template(
                businessName, ownArea.getCode(), key, "이관된 업무", null, ReferenceType.COURSE_END,
                -2, null, null, null, null, null, true, 0, active, List.of(), List.of()
        );
    }

    // 대상 환경의 Q&A를 의도에 연결하고 예시 순서 변경과 무변경 재적용을 검증한다.
    @Test
    void appliesQaBeforeIntentAndPreservesExampleOrder() throws Exception {
        String key = UUID.randomUUID().toString();
        var business = persist(new Business("이관 대상 " + key, 0, false));
        entityManager.flush();
        String businessName = business.getName();
        var qaFile = file("qa", List.of(new SettingsExport.Qa(
                key, "등록 질문", "등록 답변", "SELECTED", List.of(businessName), null, null, true
        )));
        applyFile("qa", qaFile, 1);
        String qaId = qa.findIdByKey(key).orElseThrow();
        var qaEntry = qa.findDetail(Long.parseLong(qaId), knowledge.find().revision()).orElseThrow();
        assertThat(qaEntry.businessIds()).containsExactly(business.getId().toString());

        var original = file("intents", List.of(new SettingsExport.Intent(
                key, "검증 의도", "SELECTED", List.of(businessName), "QA", key, null, null, true,
                List.of("예시 A", "예시 B")
        )));
        applyFile("intents", original, 1);
        long intentId = Long.parseLong(intents.findIdByKey(key).orElseThrow());
        assertThat(intents.findState(intentId).orElseThrow().qaId()).isEqualTo(qaId);
        var before = intents.findAllExamples(intentId);

        var reordered = file("intents", List.of(new SettingsExport.Intent(
                key, "검증 의도", "SELECTED", List.of(businessName), "QA", key, null, null, true,
                List.of("예시 B", "예시 A")
        )));
        applyFile("intents", reordered, 1);
        var after = intents.findAllExamples(intentId);
        assertThat(after).extracting(item -> item.example()).containsExactly("예시 B", "예시 A");
        assertThat(after.getFirst().id()).isEqualTo(before.getLast().id());

        long revision = knowledge.find().revision();
        var intentData = selectedRows(download("intents").get("data"), "intentKey", key);
        var qaData = selectedRows(download("qa").get("data"), "qaKey", key);
        applyFile("qa", file("qa", qaData), 1);
        applyFile("intents", file("intents", intentData), 1);
        assertThat(knowledge.find().revision()).isEqualTo(revision);
        assertThat(intents.findAllExamples(intentId)).isEqualTo(after);
    }

    // 보관 설정 파일의 null 값을 내려받아 복원하고 미리보기에서는 현재 설정을 유지한다.
    @Test
    void restoresExportedRetentionSettingAfterPreview() throws Exception {
        retention.update(null, admin.getId(), FIXED_TIME);
        var result = mvc.perform(get("/api/admin/export").param("kind", "settings").session(session(admin)))
                .andExpect(status().isOk())
                .andReturn();
        var upload = new MockMultipartFile("file", "portal-settings.json", "application/json",
                result.getResponse().getContentAsByteArray());
        retention.update(30, admin.getId(), FIXED_TIME);

        mvc.perform(multipart("/api/admin/import").file(upload).param("kind", "settings").param("dryRun", "true")
                        .session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.itemCount").value(1));
        assertThat(retention.find(false).retentionDays()).isEqualTo(30);

        applyFile("settings", upload, 1);
        assertThat(retention.find(false).retentionDays()).isNull();
    }

    // 내보내기 응답에서 실제 파일 원문을 읽는다.
    private JsonNode download(String kind) throws Exception {
        var response = mvc.perform(get("/api/admin/export").param("kind", kind).session(session(admin)))
                .andExpect(status().isOk())
                .andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    // 공용 DB의 다른 설정을 재적용하지 않도록 이 테스트가 만든 항목만 고른다.
    private JsonNode selectedRows(JsonNode rows, String field, String... keys) {
        var result = mapper.createArrayNode();
        var selected = List.of(keys);
        for (var row : rows) {
            if (selected.contains(row.path(field).asString())) {
                result.add(row);
            }
        }
        assertThat(result.size()).isEqualTo(selected.size());
        return result;
    }

    // 관리자 세션으로 설정 파일 한 종류를 저장한다.
    private void applyFile(String kind, MockMultipartFile upload, int count) throws Exception {
        mvc.perform(multipart("/api/admin/import").file(upload).param("kind", kind).param("dryRun", "false")
                        .session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.itemCount").value(count));
    }

    // 사업 저장 이후 영역 이름이 충돌하면 먼저 적용한 사업도 롤백된다.
    @Test
    void rollsBackEarlierRowsWhenLaterRowConflicts() {
        String key = UUID.randomUUID().toString();
        var upload = file("lists", new SettingsExport.Lists(
                List.of(new SettingsExport.Business(key, 0, true)),
                List.of(new SettingsExport.Area(key, key, 0, true, false)),
                List.of()
        ));
        var transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var actor = persist(new User(key + "@example.test", "관리자", UserStatus.ACTIVE, null));
            persist(new Area("EXIST-" + key, key, 0, true, false));
            entityManager.flush();
            var user = new AuthResponse.UserInfo(
                    actor.getId().toString(), actor.getEmail(), actor.getName(), actor.getStatus(), null,
                    List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, null, null, null, null))
            );
            service.apply(user, "lists", upload);
        })).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
        assertThat(businesses.findByName(key)).isEmpty();
        assertThat(areas.findByCode(key)).isEmpty();
    }

    // 파일 종류와 데이터로 설정 이관 업로드를 만든다.
    private MockMultipartFile file(String kind, Object data) {
        byte[] content = mapper.writeValueAsBytes(new SettingsExport(1, kind, data));
        return new MockMultipartFile("file", "portal-" + kind + ".json", "application/json", content);
    }
}
