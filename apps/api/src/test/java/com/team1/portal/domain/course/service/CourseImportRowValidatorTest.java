package com.team1.portal.domain.course.service;

import com.team1.portal.domain.course.entity.LengthType;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CourseImportRowValidatorTest {

    private final CourseImportRowValidator validator = new CourseImportRowValidator();

    // 정상 필수값은 원래 행 번호를 유지하며 날짜·장단기 계산값으로 변환
    @Test
    void readsValidValuesAndKeepsOriginalRowNumber() {
        var source = row(4, Map.of());
        var result = validate(source);

        assertSame(source, result.source());
        assertEquals(4, result.source().rowNumber());
        assertEquals(LocalDate.of(2027, 1, 1), result.startDate());
        assertEquals(LocalDate.of(2027, 6, 28), result.endDate());
        assertEquals(LengthType.SHORT, result.lengthType());
        assertNull(result.capacity());
        assertTrue(result.errors().isEmpty());
        assertTrue(result.warnings().isEmpty());
    }

    // 양끝 포함 180일이면 장기, 179일이면 단기로 입력 구분과 무관하게 계산
    @Test
    void calculatesInclusiveLengthBoundaryAndWarnsAboutMismatch() {
        var longCourse = validate(row(2, Map.of("end_date", "2027-06-29", "length_type", "단기")));
        var shortCourse = validate(row(3, Map.of("length_type", "장기")));

        assertEquals(LengthType.LONG, longCourse.lengthType());
        assertEquals(LengthType.SHORT, shortCourse.lengthType());
        for (var result : List.of(longCourse, shortCourse)) {
            assertTrue(result.errors().isEmpty());
            assertEquals(1, result.warnings().size());
            assertEquals("LENGTH_TYPE_MISMATCH", result.warnings().getFirst().code());
            assertEquals("length_type", result.warnings().getFirst().field());
        }
    }

    // 잘못된 여러 셀은 첫 오류에서 중단하지 않고 같은 행의 모든 사유를 수집
    @Test
    void collectsIndependentErrorsWithoutStoppingAtFirstField() {
        var result = validate(row(2, Map.of(
                "external_key", "", "name", "", "business", "다른 사업", "org_unit", "",
                "start_date", "2027-02-29", "end_date", "2027/03/01",
                "capacity", "-1", "length_type", "중기"
        )));

        assertEquals(Set.of("external_key", "name", "business", "org_unit", "start_date",
                        "end_date", "capacity", "length_type"),
                result.errors().stream().map(CourseImportRowValidator.Issue::field)
                        .collect(java.util.stream.Collectors.toSet()));
        assertNull(result.startDate());
        assertNull(result.endDate());
        assertNull(result.lengthType());
        assertTrue(result.warnings().isEmpty());
    }

    // 파일 파서가 정리한 중복 키는 관련 행 모두 오류이며 대소문자가 다른 키는 별개
    @Test
    void rejectsEveryDuplicateKeyAndKeepsCaseSensitiveDistinctKeys() {
        String input = "external_key,business,name,start_date,end_date,org_unit\n"
                + " C-1 ,사업 1,과정,2027-01-01,2027-03-31,조직 1\n"
                + "\nC-1,사업 1,과정,2027-01-01,2027-03-31,조직 1\n"
                + "c-1,사업 1,과정,2027-01-01,2027-03-31,조직 1\n";
        var parsed = new CourseImportCsvReader().read(
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), Set.of());

        var results = validator.validate(parsed, "사업 1");

        assertEquals(List.of(2, 4, 5), results.stream().map(value -> value.source().rowNumber()).toList());
        for (var result : results.subList(0, 2)) {
            assertEquals(List.of("DUPLICATE_EXTERNAL_KEY"),
                    result.errors().stream().map(CourseImportRowValidator.Issue::code).toList());
        }
        assertTrue(results.getLast().errors().isEmpty());
    }

    // 잘못된 형식·존재하지 않는 날·0년은 거부하되 윤년 날짜는 허용
    @Test
    void validatesStrictDateFormatAndActualCalendarDates() {
        for (String invalid : List.of("", "2027-1-01", "2027-02-29", "2027-04-31",
                "0000-01-01", "+2027-01-01", "2027-01-01T00:00:00", "2027-01-01 ")) {
            var result = validate(row(2, Map.of("start_date", invalid)));
            assertTrue(result.errors().stream().anyMatch(issue -> issue.field().equals("start_date")), invalid);
            assertNull(result.lengthType());
        }
        var valid = validate(row(2, Map.of("start_date", "2028-02-29", "end_date", "2028-03-01")));
        assertTrue(valid.errors().isEmpty());
        assertEquals(LocalDate.of(2028, 2, 29), valid.startDate());
    }

    // 역전된 날짜는 행 오류이고 하루 과정은 정상 단기로 계산
    @Test
    void rejectsReversedDatesButAllowsSingleDayCourse() {
        var reversed = validate(row(2, Map.of("end_date", "2026-12-31")));
        assertEquals("end_date", reversed.errors().getFirst().field());
        assertNull(reversed.lengthType());
        var single = validate(row(2, Map.of("end_date", "2027-01-01")));
        assertTrue(single.errors().isEmpty());
        assertEquals(LengthType.SHORT, single.lengthType());
    }

    // 정원은 0·정수 최댓값을 허용하고 음수·소수·범위 초과를 거부
    @Test
    void validatesCapacityIntegerBoundaries() {
        for (String value : List.of("0", "2147483647", "001")) {
            var result = validate(row(2, Map.of("capacity", value)));
            assertTrue(result.errors().isEmpty());
            assertEquals(Integer.valueOf(value), result.capacity());
        }
        for (String value : List.of("-1", "+1", "1.5", "2147483648", "인원")) {
            var result = validate(row(2, Map.of("capacity", value)));
            assertEquals("capacity", result.errors().getFirst().field());
            assertNull(result.capacity());
        }
    }

    // 정원 열 생략과 명시적 빈 값은 입력 원본에서 계속 구분 가능
    @Test
    void preservesOmittedAndExplicitlyEmptyCapacity() {
        var omitted = validate(row(2, Map.of()));
        var empty = validate(row(2, Map.of("capacity", "")));

        assertNull(omitted.capacity());
        assertNull(empty.capacity());
        assertFalse(omitted.source().values().containsKey("capacity"));
        assertTrue(empty.source().values().containsKey("capacity"));
        assertTrue(empty.errors().isEmpty());
    }

    // 저장 가능한 외부 키·이름 길이를 검사하고 빈 필수값도 오류로 남김
    @Test
    void validatesRequiredValuesAndStorageLengthBoundaries() {
        var valid = validate(row(2, Map.of("external_key", "가".repeat(100), "name", "나".repeat(255))));
        assertTrue(valid.errors().isEmpty());
        for (String field : List.of("external_key", "name", "business", "org_unit")) {
            var empty = validate(row(2, Map.of(field, "")));
            assertTrue(empty.errors().stream().anyMatch(issue -> issue.field().equals(field)));
        }
        var oversized = validate(row(2, Map.of("external_key", "가".repeat(101), "name", "나".repeat(256))));
        assertEquals(2, oversized.errors().size());
    }

    // 장단기 생략·빈 값·일치 값은 경고 없이 날짜 계산값을 사용
    @Test
    void acceptsMissingEmptyOrMatchingLengthType() {
        for (var input : List.of(Map.<String, String>of(), Map.of("length_type", ""), Map.of("length_type", "단기"))) {
            var result = validate(row(2, input));
            assertTrue(result.errors().isEmpty());
            assertTrue(result.warnings().isEmpty());
            assertEquals(LengthType.SHORT, result.lengthType());
        }
    }

    // 결과 목록과 오류·경고는 불변이고 원본 행도 검증 중 덮어쓰지 않음
    @Test
    void keepsInputAndValidationResultsImmutable() {
        var source = row(2, Map.of("length_type", "장기", "capacity", "-1"));
        var results = validator.validate(new CourseImportCsvReader.ParsedCsv(
                List.copyOf(source.values().keySet()), List.of(source)), "사업 1");
        var result = results.getFirst();

        assertEquals("장기", source.values().get("length_type"));
        assertEquals("-1", source.values().get("capacity"));
        assertThrows(UnsupportedOperationException.class, () -> results.clear());
        assertThrows(UnsupportedOperationException.class, () -> result.errors().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.warnings().clear());
    }

    // 선택 사업과 단일 행을 묶어 값 검증 결과 반환
    private CourseImportRowValidator.Result validate(CourseImportCsvReader.Row row) {
        return validator.validate(new CourseImportCsvReader.ParsedCsv(
                List.copyOf(row.values().keySet()), List.of(row)), "사업 1").getFirst();
    }

    // 파서 출력과 같은 필수 열을 준비하고 시험할 값만 교체
    private CourseImportCsvReader.Row row(int number, Map<String, String> overrides) {
        var values = new LinkedHashMap<>(Map.of(
                "external_key", "C-1", "business", "사업 1", "name", "예시 과정",
                "start_date", "2027-01-01", "end_date", "2027-06-28", "org_unit", "조직 1"
        ));
        values.putAll(overrides);
        return new CourseImportCsvReader.Row(number, values);
    }
}
