package com.team1.portal.domain.settingstransfer;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.service.SettingsImportApplyService;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

    // 명시적으로 적용하면 영역 코드와 조직 폐쇄 여부를 보존하고 재적용 시 버전이 유지된다.
    @Test
    void appliesPortableListsWithoutDuplicatingRows() throws Exception {
        String key = UUID.randomUUID().toString();
        var upload = listsFile(new SettingsExport.Lists(
                List.of(new SettingsExport.Business(key, 4, false)),
                List.of(new SettingsExport.Area(key, key, 3, false, true)),
                List.of(new SettingsExport.OrgUnit(key, 2, true, true))
        ));
        mvc.perform(multipart("/api/admin/import").file(upload).param("kind", "lists")
                        .session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isBadRequest());
        assertThat(businesses.findByName(key)).isEmpty();

        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(multipart("/api/admin/import").file(upload).param("kind", "lists").param("dryRun", "false")
                            .session(session(admin)).header("Origin", ORIGIN))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.itemCount").value(3));
        }
        entityManager.clear();
        assertThat(businesses.findByName(key).orElseThrow().isActive()).isFalse();
        assertThat(areas.findByCode(key).orElseThrow().isAllowCrossAreaView()).isTrue();
        var org = orgUnits.findByName(key).orElseThrow();
        assertThat(org.isClosed()).isTrue();
        assertThat(org.getVersion()).isZero();
    }

    // 사업 저장 이후 영역 이름이 충돌하면 먼저 적용한 사업도 롤백된다.
    @Test
    void rollsBackEarlierRowsWhenLaterRowConflicts() {
        String key = UUID.randomUUID().toString();
        var upload = listsFile(new SettingsExport.Lists(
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

    // 내보내기와 같은 JSON 형태로 목록 업로드 파일을 만든다.
    private MockMultipartFile listsFile(SettingsExport.Lists lists) {
        byte[] content = mapper.writeValueAsBytes(new SettingsExport(1, "lists", lists));
        return new MockMultipartFile("file", "portal-lists.json", "application/json", content);
    }
}
