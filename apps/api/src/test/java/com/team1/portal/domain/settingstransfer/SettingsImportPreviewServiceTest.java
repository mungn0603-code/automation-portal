package com.team1.portal.domain.settingstransfer;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.settingstransfer.repository.SettingsReferenceRepository;
import com.team1.portal.domain.settingstransfer.service.SettingsImportPreviewService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class SettingsImportPreviewServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final SettingsReferenceRepository references = mock(SettingsReferenceRepository.class);
    private final AuthResponse.UserInfo admin = new AuthResponse.UserInfo(
            "1", "admin@example.test", "관리자", UserStatus.ACTIVE, null, List.of(),
            List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, null, null, null, null))
    );

    // 내보내기 파일과 같은 형식의 null 보관 설정은 추가 DB 조회 없이 미리보기를 반환한다.
    @Test
    void previewsRetentionSettingWithoutWriting() {
        try (var validators = Validation.buildDefaultValidatorFactory()) {
            var service = new SettingsImportPreviewService(
                    mock(TaskReadPolicy.class), JsonMapper.builder().build(), validators.getValidator(),
                    businesses, areas, references
            );
            var result = service.preview(admin, "settings", "true", file("""
                    {"schemaVersion":1,"kind":"settings","data":{"questionRetentionDays":null}}
                    """));
            assertThat(result.itemCount()).isEqualTo(1);
            verifyNoInteractions(businesses, areas, references);
        }
    }

    // 보관 일수 누락·중복 키·잘못된 일수와 추가 JSON 문서를 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"questionRetentionDays\":null,\"questionRetentionDays\":30}",
            "{\"questionRetentionDays\":0}",
            "{\"questionRetentionDays\":null}} {} {"
    })
    void rejectsInvalidFile(String data) {
        try (var validators = Validation.buildDefaultValidatorFactory()) {
            var service = new SettingsImportPreviewService(
                    mock(TaskReadPolicy.class), JsonMapper.builder().build(), validators.getValidator(),
                    businesses, areas, references
            );
            var input = file("{\"schemaVersion\":1,\"kind\":\"settings\",\"data\":" + data + "}");
            assertThatThrownBy(() -> service.preview(admin, "settings", "true", input))
                    .isInstanceOf(BusinessException.class);
            verifyNoInteractions(businesses, areas, references);
        }
    }

    // 의도가 참조하는 Q&A 키가 대상 환경에 없으면 해당 항목을 거부한다.
    @Test
    void rejectsIntentWithMissingQaTarget() {
        try (var validators = Validation.buildDefaultValidatorFactory()) {
            var service = new SettingsImportPreviewService(
                    mock(TaskReadPolicy.class), JsonMapper.builder().build(), validators.getValidator(),
                    businesses, areas, references
            );
            var input = file("""
                    {"schemaVersion":1,"kind":"intents","data":[{
                      "intentKey":"intent1","name":"테스트 의도","businessScope":"ALL","businessNames":[],
                      "targetType":"QA","qaKey":"missing","document":null,"screenPath":null,
                      "isActive":true,"exampleQuestions":[]
                    }]}
                    """);
            assertThatThrownBy(() -> service.preview(admin, "intents", "true", input))
                    .isInstanceOfSatisfying(BusinessException.class, error ->
                            assertThat(error.getFieldErrors()).singleElement()
                                    .satisfies(field -> assertThat(field.field()).isEqualTo("data[0].targetType")));
        }
    }

    // 문자열을 가져오기 미리보기의 업로드 파일로 변환한다.
    private MockMultipartFile file(String input) {
        return new MockMultipartFile("file", "settings.json", "application/json",
                input.getBytes(StandardCharsets.UTF_8));
    }
}
