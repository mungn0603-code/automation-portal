package com.team1.portal.domain.settingstransfer.service;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.dto.SettingsImportPreview;
import com.team1.portal.domain.settingstransfer.repository.SettingsReferenceRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse.FieldError;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SettingsImportPreviewService {
    private static final long MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ITEMS = 10_000;
    private static final int SCHEMA_VERSION = 1;

    private final TaskReadPolicy policy;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final BusinessRepository businesses;
    private final AreaRepository areas;
    private final SettingsReferenceRepository references;

    // 관리자 요청을 검증하고 현재 환경에서 필요한 참조를 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SettingsImportPreview preview(UserInfo user, String kind, String dryRun, MultipartFile file) {
        requireAdmin(user);
        if (!"true".equals(dryRun)) {
            throw invalid("dryRun", "dryRun에는 true 또는 false를 명시해 주세요.");
        }
        var prepared = prepare(kind, file);
        return new SettingsImportPreview(SCHEMA_VERSION, kind, prepared.itemCount());
    }

    // 미리보기와 적용에 같은 관리자 권한을 요구한다.
    void requireAdmin(UserInfo user) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 같은 파싱과 검증 결과를 적용 서비스에서도 사용한다.
    Prepared prepare(String kind, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
            throw invalid("file", "비어 있지 않은 최대 10MiB JSON 파일을 첨부해 주세요.");
        }

        Input input = readInput(file);
        if (input.schemaVersion() != SCHEMA_VERSION) {
            throw invalid("schemaVersion", "지원하는 설정 파일 버전은 1입니다.");
        }
        if (kind == null || !kind.equals(input.kind())) {
            throw invalid("kind", "요청과 파일의 설정 종류가 일치해야 합니다.");
        }

        return switch (kind) {
            case "lists" -> {
                var lists = read(input.data(), SettingsExport.Lists.class, "data");
                yield new Prepared(lists, validateLists(lists));
            }
            case "templates" -> {
                var templates = readItems(input.data(), SettingsExport.Template.class);
                yield new Prepared(templates, validateTemplates(templates));
            }
            case "settings" -> new Prepared(read(input.data(), SettingsExport.Values.class, "data"), 1);
            case "intents" -> {
                var intents = readItems(input.data(), SettingsExport.Intent.class);
                yield new Prepared(intents, validateIntents(intents));
            }
            case "qa" -> {
                var qa = readItems(input.data(), SettingsExport.Qa.class);
                yield new Prepared(qa, validateQa(qa));
            }
            default -> throw invalid("kind", "지원하지 않는 설정 종류입니다.");
        };
    }

    record Prepared(
            Object data, // 파일 종류에 맞게 검증한 값
            int itemCount // 파일에서 확인한 항목 수
    ) {
    }

    // 중복 키와 추가 JSON 문서를 거부하며 파일을 서버에 보관하지 않는다.
    private Input readInput(MultipartFile file) {
        try (var stream = file.getInputStream()) {
            JsonNode root = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(stream);
            if (root == null || !root.isObject()) {
                throw invalid("file", "설정 파일은 JSON 객체여야 합니다.");
            }
            return read(root, Input.class, "file");
        } catch (IOException | JacksonException exception) {
            throw invalid("file", "JSON 형식을 확인해 주세요.");
        }
    }

    // 정의된 필드가 모두 있는 객체를 읽고 필드 제약을 검사한다.
    private <T> T read(JsonNode node, Class<T> type, String path) {
        if (node == null || !node.isObject()) {
            throw invalid(path, "JSON 객체를 입력해 주세요.");
        }
        T value;
        try {
            value = mapper.readerFor(type)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                            DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .with(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .readValue(node);
        } catch (JacksonException exception) {
            throw invalid(path, "필드명과 값의 형식을 확인해 주세요.");
        }
        var errors = validator.validate(value).stream()
                .map(error -> new FieldError(path + "." + error.getPropertyPath(), error.getMessage()))
                .sorted(Comparator.comparing(FieldError::field))
                .toList();
        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, errors);
        }
        return value;
    }

    // 배열의 각 항목을 검증하고 오류에 0부터 시작하는 행 번호를 붙인다.
    private <T> List<T> readItems(JsonNode data, Class<T> type) {
        if (data == null || !data.isArray() || data.size() > MAX_ITEMS) {
            throw invalid("data", "최대 10,000개 항목을 담은 배열을 입력해 주세요.");
        }
        List<T> items = new ArrayList<>(data.size());
        for (int index = 0; index < data.size(); index++) {
            items.add(read(data.get(index), type, "data[" + index + "]"));
        }
        return items;
    }

    // 목록 파일에서 동일한 식별 키 또는 영역 이름의 중복을 확인한다.
    private int validateLists(SettingsExport.Lists lists) {
        int count = lists.businesses().size() + lists.areas().size() + lists.orgUnits().size();
        if (count > MAX_ITEMS) {
            throw invalid("data", "목록 파일에는 최대 10,000개 항목을 담을 수 있습니다.");
        }
        requireDistinct(lists.businesses().stream().map(SettingsExport.Business::name).toList(), "data.businesses");
        requireDistinct(lists.areas().stream().map(SettingsExport.Area::code).toList(), "data.areas.code");
        requireDistinct(lists.areas().stream().map(SettingsExport.Area::name).toList(), "data.areas.name");
        requireDistinct(lists.orgUnits().stream().map(SettingsExport.OrgUnit::name).toList(), "data.orgUnits");
        return count;
    }

    // 사업·영역과 태그·문서 연결을 확인하고 기존 템플릿의 마감 규칙을 재사용한다.
    private int validateTemplates(List<SettingsExport.Template> items) {
        var keys = new HashSet<List<String>>();
        for (int index = 0; index < items.size(); index++) {
            var row = items.get(index);
            String path = "data[" + index + "]";
            if (!keys.add(List.of(row.businessName(), row.templateKey()))) {
                throw invalid(path + ".templateKey", "같은 사업의 템플릿 키가 중복됩니다.");
            }
            var business = businesses.findByName(row.businessName())
                    .orElseThrow(() -> invalid(path + ".businessName", "대상 환경에 사업이 없습니다."));
            var area = areas.findByCode(row.areaCode())
                    .orElseThrow(() -> invalid(path + ".areaCode", "대상 환경에 영역이 없습니다."));
            var template = new CreateTemplateRequest(
                    business.getId().toString(), area.getId().toString(), row.templateKey(), row.title(), row.phase(),
                    row.referenceType(), row.defaultOffsetDays(), row.longOffsetDays(), row.shortOffsetDays(),
                    row.performer(), row.systemName(), row.displayText(), row.requiresReview(), row.sortOrder(),
                    List.of(), List.of()
            );
            try {
                template.validateOffsets();
            } catch (BusinessException exception) {
                var errors = exception.getFieldErrors().stream()
                        .map(error -> new FieldError(path + "." + error.field(), error.message())).toList();
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, errors);
            }
            requireDistinct(row.tagNames(), path + ".tagNames");
            requireDistinct(row.documentTitles(), path + ".documentTitles");
            for (String tag : row.tagNames()) {
                if (!references.hasTag(row.businessName(), tag)) {
                    throw invalid(path + ".tagNames", "대상 사업에 연결 태그가 없습니다.");
                }
            }
            for (String title : row.documentTitles()) {
                if (!references.hasDocument(title, row.businessName())) {
                    throw invalid(path + ".documentTitles", "대상 사업에 공개된 연결 문서가 없습니다.");
                }
            }
        }
        return items.size();
    }

    // 의도 대상은 유형별로 하나이고 Q&A나 문서 참조는 현재 환경에 있어야 한다.
    private int validateIntents(List<SettingsExport.Intent> items) {
        requireDistinct(items.stream().map(SettingsExport.Intent::intentKey).toList(), "data.intentKey");
        for (int index = 0; index < items.size(); index++) {
            var row = items.get(index);
            String path = "data[" + index + "]";
            validateScope(row.businessScope(), row.businessNames(), path);
            requireDistinct(row.exampleQuestions(), path + ".exampleQuestions");
            boolean validTarget = switch (row.targetType()) {
                case "QA" -> row.qaKey() != null && references.hasQa(row.qaKey())
                        && row.document() == null && row.screenPath() == null;
                case "DOC" -> row.qaKey() == null && visibleDocument(row.document())
                        && row.screenPath() == null;
                case "SCREEN" -> row.qaKey() == null && row.document() == null && validScreen(row.screenPath());
                default -> false;
            };
            if (!validTarget) {
                throw invalid(path + ".targetType", "대상 종류에 맞는 기존 자료 또는 내부 화면 경로를 지정해 주세요.");
            }
        }
        return items.size();
    }

    // Q&A의 공개 사업과 출처 문서의 존재를 확인한다.
    private int validateQa(List<SettingsExport.Qa> items) {
        requireDistinct(items.stream().map(SettingsExport.Qa::qaKey).toList(), "data.qaKey");
        for (int index = 0; index < items.size(); index++) {
            var row = items.get(index);
            String path = "data[" + index + "]";
            validateScope(row.businessScope(), row.businessNames(), path);
            if ((row.sourceDocument() != null && !visibleDocument(row.sourceDocument()))
                    || (row.sourceDocument() == null && row.sourcePage() != null)) {
                throw invalid(path + ".sourceDocument", "대상 환경의 출처 문서를 확인해 주세요.");
            }
        }
        return items.size();
    }

    // 공개 범위와 사업 이름 목록이 일치하는지 확인한다.
    private void validateScope(String scope, List<String> names, String path) {
        if ("ALL".equals(scope) != names.isEmpty()) {
            throw invalid(path + ".businessNames", "선택 공개인 경우에만 사업을 하나 이상 지정해 주세요.");
        }
        requireDistinct(names, path + ".businessNames");
        for (String name : names) {
            if (businesses.findByName(name).isEmpty()) {
                throw invalid(path + ".businessNames", "대상 환경에 지정한 사업이 없습니다.");
            }
        }
    }

    // 삭제 이력과 같은 제목의 새 문서를 서로 다른 참조로 취급한다.
    private boolean visibleDocument(SettingsExport.DocumentReference document) {
        return document != null && !document.isDeleted() && references.hasDocument(document.title(), null);
    }

    // 화면 연결에는 외부 주소나 제어 문자가 없는 내부 경로만 허용한다.
    private boolean validScreen(String path) {
        return path != null && path.startsWith("/") && !path.startsWith("//")
                && !path.contains("://") && !path.contains("\\") && path.chars().noneMatch(Character::isISOControl);
    }

    // 업로드 파일에 같은 식별자가 반복되면 적용 대상을 모호하게 만들지 않는다.
    private void requireDistinct(List<String> keys, String path) {
        if (new HashSet<>(keys).size() != keys.size()) {
            throw invalid(path, "중복 항목이 있습니다.");
        }
    }

    // 업로드 원문을 응답에 포함하지 않고 검증 위치를 반환한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new FieldError(field, message)));
    }

    private record Input(
            int schemaVersion, // 업로드 파일 구조의 버전

            String kind, // 파일에 저장된 설정 종류

            JsonNode data // 선택한 종류의 설정 데이터
    ) {
    }
}
