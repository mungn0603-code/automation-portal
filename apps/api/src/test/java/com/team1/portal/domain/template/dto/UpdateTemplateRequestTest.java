package com.team1.portal.domain.template.dto;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class UpdateTemplateRequestTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();

    // 일부 필드만 지정해도 나머지 설정·고정 식별자·활성 상태를 보존
    @Test
    void mergesOnlyProvidedFields() {
        var template = template();
        template.getDocumentIds().add(9L);
        var patch = mapper.readValue("""
                {"version":0,"title":"  새 제목  ","sortOrder":0,"requiresReview":false}
                """, UpdateTemplateRequest.class);
        var merged = patch.merge(template);

        assertTrue(patch.hasChanges());
        assertEquals(0L, patch.getVersion());
        assertEquals("새 제목", merged.title());
        assertEquals("1", merged.businessId());
        assertEquals("2", merged.areaId());
        assertEquals("T1", merged.templateKey());
        assertEquals("진행", merged.phase());
        assertEquals(ReferenceType.COURSE_END, merged.referenceType());
        assertEquals(7, merged.defaultOffsetDays());
        assertEquals(14, merged.longOffsetDays());
        assertEquals(3, merged.shortOffsetDays());
        assertEquals("담당자", merged.performer());
        assertEquals("포털", merged.systemName());
        assertEquals("안내", merged.displayText());
        assertEquals(0, merged.sortOrder());
        assertFalse(merged.requiresReview());
        assertTrue(patch.activeOrCurrent(template));
        assertEquals(java.util.List.of("9"), merged.documentIds());
        assertEquals("기존 제목", template.getTitle());
        assertEquals(1, template.getRevision());
        assertEquals(0, template.getVersion());
    }

    // 선택값 null은 제거하고 false·0도 명시적인 변경으로 보존
    @Test
    void clearsOptionalValuesAndKeepsExplicitFalseAndZero() {
        var patch = mapper.readValue("""
                {
                  "version":0,"phase":"  ","defaultOffsetDays":null,"longOffsetDays":0,
                  "performer":null,"systemName":null,"displayText":" ","isActive":false
                }
                """, UpdateTemplateRequest.class);
        var merged = patch.merge(template());

        assertNull(merged.phase());
        assertNull(merged.defaultOffsetDays());
        assertEquals(0, merged.longOffsetDays());
        assertEquals(3, merged.shortOffsetDays());
        assertNull(merged.performer());
        assertNull(merged.systemName());
        assertNull(merged.displayText());
        assertFalse(patch.activeOrCurrent(template()));
        assertDoesNotThrow(merged::validateOffsets);
    }

    // 기준 종류 전환 시 기존 오프셋·확인 설정도 합친 뒤 조합을 검증
    @Test
    void validatesOffsetsAfterMergingCurrentValues() {
        var incomplete = mapper.readValue("""
                {"version":0,"defaultOffsetDays":null,"longOffsetDays":null}
                """, UpdateTemplateRequest.class).merge(template());
        var exception = assertThrows(BusinessException.class, incomplete::validateOffsets);
        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());

        var always = mapper.readValue("""
                {"version":0,"referenceType":"ALWAYS"}
                """, UpdateTemplateRequest.class).merge(template());
        assertThrows(BusinessException.class, always::validateOffsets);

        var cleared = mapper.readValue("""
                {
                  "version":0,"referenceType":"ALWAYS","defaultOffsetDays":null,
                  "longOffsetDays":null,"shortOffsetDays":null,"requiresReview":false
                }
                """, UpdateTemplateRequest.class).merge(template());
        assertDoesNotThrow(cleared::validateOffsets);
    }

    // 필수 설정의 명시적 null은 생략으로 취급하지 않고 역직렬화에서 거부
    @ParameterizedTest
    @ValueSource(strings = {"areaId", "title", "referenceType", "requiresReview", "sortOrder", "isActive", "documentIds", "tagIds"})
    void rejectsNullForRequiredSettings(String field) {
        assertThrows(RuntimeException.class, () -> mapper.readValue(
                "{\"version\":0,\"" + field + "\":null}", UpdateTemplateRequest.class
        ));
    }

    // 사업·키·오타 등 지원하지 않는 필드를 조용히 무시하지 않음
    @ParameterizedTest
    @ValueSource(strings = {"businessId", "templateKey", "revision", "active", "unknown"})
    void rejectsUnsupportedFields(String field) {
        assertThrows(RuntimeException.class, () -> mapper.readValue(
                "{\"version\":0,\"" + field + "\":\"1\"}", UpdateTemplateRequest.class
        ));
    }

    // 수정 버전의 누락·null·음수는 필드 검증에서 거부
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"version\":null}", "{\"version\":-1}"})
    void rejectsMissingOrNegativeVersion(String json) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var patch = mapper.readValue(json, UpdateTemplateRequest.class);
            assertFalse(patch.hasChanges());
            assertFalse(factory.getValidator().validate(patch).isEmpty());
        }
    }

    // 버전만 지정한 요청과 지원 범위 안의 빈 연결 목록을 구분
    @Test
    void distinguishesVersionOnlyFromEmptyLinks() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var versionOnly = mapper.readValue("{\"version\":0}", UpdateTemplateRequest.class);
            assertTrue(validator.validate(versionOnly).isEmpty());
            assertFalse(versionOnly.hasChanges());

            var emptyLinks = mapper.readValue("""
                    {"version":0,"tagIds":[],"documentIds":[]}
                    """, UpdateTemplateRequest.class);
            assertTrue(emptyLinks.hasChanges());
            assertTrue(validator.validate(emptyLinks).isEmpty());
            var current = template();
            current.getDocumentIds().add(9L);
            var merged = emptyLinks.merge(current);
            assertTrue(validator.validate(merged).isEmpty());
            assertTrue(merged.documentIds().isEmpty());
            assertEquals(java.util.Set.of(9L), current.getDocumentIds());
        }
    }

    // 태그·문서 연결의 개수 경계는 수정 입력과 병합된 등록 제약에서 동일하게 적용한다.
    @ParameterizedTest
    @CsvSource({"documentIds,100,true", "documentIds,101,false", "tagIds,100,true", "tagIds,101,false"})
    void validatesLinkCountBoundary(String field, int count, boolean accepted) {
        String ids = IntStream.rangeClosed(1, count)
                .mapToObj(id -> "\"" + id + "\"")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        var patch = mapper.readValue("{\"version\":0,\"" + field + "\":" + ids + "}", UpdateTemplateRequest.class);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertEquals(accepted, validator.validate(patch).isEmpty());
            assertEquals(accepted, validator.validate(patch.merge(template())).isEmpty());
        }
    }

    // 현재 값과 합친 결과에서도 제목·영역·연결 ID의 등록 제약을 적용
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"version\":0,\"title\":\"   \"}",
            "{\"version\":0,\"areaId\":\"0\"}",
            "{\"version\":0,\"tagIds\":[\"0\"]}",
            "{\"version\":0,\"documentIds\":[\"0\"]}",
            "{\"version\":0,\"documentIds\":[null]}"
    })
    void rejectsInvalidMergedFields(String json) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var patch = mapper.readValue(json, UpdateTemplateRequest.class);
            assertFalse(factory.getValidator().validate(patch.merge(template())).isEmpty());
        }
    }

    // 생략과 제거를 구분할 수 있게 모든 선택값을 가진 기존 템플릿 준비
    private TaskTemplate template() {
        var business = new Business("사업", 0, true);
        var area = new Area("AREA", "영역", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        return new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "2", "T1", "기존 제목", "진행", ReferenceType.COURSE_END,
                7, 14, 3, "담당자", "포털", "안내", true, 5, null, null
        ));
    }
}
