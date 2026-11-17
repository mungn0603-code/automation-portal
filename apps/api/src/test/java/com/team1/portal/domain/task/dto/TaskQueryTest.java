package com.team1.portal.domain.task.dto;

import com.team1.portal.global.exception.BusinessException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class TaskQueryTest {
    // 생략한 범위·페이지는 명세의 기본값을 적용
    @Test
    void normalizesDefaults() {
        var query = query("1", null, null, null, null, null, null, null, null);
        assertEquals("mine", query.scope());
        assertNull(query.tagId());
        assertEquals(0, query.page());
        assertEquals(20, query.size());
        assertDoesNotThrow(query::validateFilters);
    }

    // 필수 ID·범위·상태·페이지 형식은 Bean Validation으로 거부
    @Test
    void rejectsInvalidQueryFields() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertFalse(validator.validate(query(null, "mine", null, null, null, null, null, 0, 20)).isEmpty());
            assertFalse(validator.validate(query("1", "any", "0", "abc", null, null, "UNKNOWN", -1, 101)).isEmpty());
            assertTrue(validator.validate(query("1", "all", "2", "3", null, null, "TODO", 0, 100)).isEmpty());
        }
    }

    // Long 범위를 넘는 ID는 정확한 요청 필드 오류 반환
    @ParameterizedTest
    @ValueSource(strings = {"courseId", "tagId"})
    void rejectsIdOverflow(String field) {
        var input = new TaskQuery("1", "all", "courseId".equals(field) ? "9223372036854775808" : null,
                null, null, null, null, 0, 20, "tagId".equals(field) ? "9223372036854775808" : null);
        var exception = assertThrows(BusinessException.class, input::validateFilters);
        assertEquals(field, exception.getFieldErrors().getFirst().field());
    }

    // 같은 날짜·한쪽 날짜만 지정은 허용하고 역전된 날짜는 끝 필드 오류 반환
    @Test
    void validatesInclusiveDateRange() {
        var day = LocalDate.of(2027, 3, 31);
        assertDoesNotThrow(() -> query("1", null, null, null, day, day, null, null, null).validateFilters());
        assertDoesNotThrow(() -> query("1", null, null, null, null, day, null, null, null).validateFilters());
        var exception = assertThrows(BusinessException.class, () ->
                query("1", null, null, null, day, day.minusDays(1), null, null, null).validateFilters());
        assertEquals("dueDateTo", exception.getFieldErrors().getFirst().field());
    }

    // 정수 곱셈 오버플로 없이 허용 offset 경계까지 처리하고 초과한 페이지는 거부
    @Test
    void validatesPageOffsetBoundary() {
        assertDoesNotThrow(() -> query("1", "all", null, null, null, null, null,
                Integer.MAX_VALUE, 1).validateFilters());
        assertDoesNotThrow(() -> query("1", "all", null, null, null, null, null,
                Integer.MAX_VALUE / 100, 100).validateFilters());
        var exception = assertThrows(BusinessException.class, () ->
                query("1", "all", null, null, null, null, null,
                        Integer.MAX_VALUE / 100 + 1, 100).validateFilters());
        assertEquals("page", exception.getFieldErrors().getFirst().field());
        assertThrows(BusinessException.class, () -> query("1", "all", null, null, null, null, null,
                Integer.MAX_VALUE, 100).validateFilters());
    }

    // 조회 조건별 시험 입력 생성
    private static TaskQuery query(
            String businessId, // 사업 필터
            String scope, // mine 또는 all
            String courseId, // 과정 필터
            String areaId, // 영역 필터
            LocalDate from, // 마감 시작일
            LocalDate to, // 마감 종료일
            String status, // 상태 필터
            Integer page, // 페이지 번호
            Integer size // 페이지 크기
    ) {
        return new TaskQuery(businessId, scope, courseId, areaId, from, to, status, page, size, null);
    }
}
