package com.team1.portal.domain.course.service;

import com.team1.portal.domain.course.entity.LengthType;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class CourseImportRowValidator {

    // 파일 형식 검사를 마친 행에서 값 오류를 모두 모으며 DB 참조와 기존 과정은 변경하지 않음
    public List<Result> validate(
            CourseImportCsvReader.ParsedCsv csv, // 헤더·셀 공백을 정리한 파서 결과
            String businessName // 상위 서비스가 활성 여부를 확인한 선택 사업 이름
    ) {
        Map<String, Integer> keyCounts = new HashMap<>();
        for (var row : csv.rows()) {
            keyCounts.merge(row.values().get("external_key"), 1, Integer::sum);
        }
        return csv.rows().stream().map(row -> validate(row, businessName, keyCounts)).toList();
    }

    // 날짜·정원·장단기와 같은 파일 내 중복 키를 행 오류 또는 경고로 판정
    private Result validate(
            CourseImportCsvReader.Row row, // 원래 번호와 열 생략 여부를 보존한 행
            String businessName, // 선택한 사업 이름
            Map<String, Integer> keyCounts // 파일 전체의 외부 키별 출현 횟수
    ) {
        var values = row.values();
        var errors = new ArrayList<Issue>();
        var warnings = new ArrayList<Issue>();
        required(values, "external_key", 100, errors);
        required(values, "name", 255, errors);
        required(values, "business", null, errors);
        required(values, "org_unit", null, errors);

        String key = values.get("external_key");
        if (!key.isEmpty() && keyCounts.get(key) > 1) {
            errors.add(new Issue("DUPLICATE_EXTERNAL_KEY", "external_key", "파일 안에 같은 외부 키가 있습니다."));
        }
        if (!values.get("business").isEmpty() && !values.get("business").equals(businessName)) {
            errors.add(new Issue("BUSINESS_MISMATCH", "business", "선택한 사업과 일치하지 않습니다."));
        }

        LocalDate start = date(values.get("start_date"), "start_date", errors);
        LocalDate end = date(values.get("end_date"), "end_date", errors);
        LengthType lengthType = null;
        if (start != null && end != null) {
            if (end.isBefore(start)) {
                errors.add(new Issue("INVALID_VALUE", "end_date", "종료일은 시작일보다 빠를 수 없습니다."));
            } else {
                lengthType = LengthType.from(start, end);
            }
        }

        Integer capacity = capacity(values.get("capacity"), errors);
        String suppliedLength = values.getOrDefault("length_type", "");
        if (!suppliedLength.isEmpty()) {
            if (!suppliedLength.equals("장기") && !suppliedLength.equals("단기")) {
                errors.add(new Issue("INVALID_VALUE", "length_type", "장기 또는 단기를 입력해 주세요."));
            } else if (lengthType != null) {
                String actual = lengthType == LengthType.LONG ? "장기" : "단기";
                if (!suppliedLength.equals(actual)) {
                    warnings.add(new Issue("LENGTH_TYPE_MISMATCH", "length_type",
                            "입력한 구분 대신 날짜로 계산한 " + actual + "를 사용합니다."));
                }
            }
        }
        return new Result(row, start, end, capacity, lengthType, errors, warnings);
    }

    // 비어 있는 필수값과 저장 가능한 문자열 길이를 검사
    private static void required(
            Map<String, String> values, // 파서가 제공한 행 값
            String field, // CSV 헤더명
            Integer maxLength, // 길이 제한이 없으면 null
            List<Issue> errors // 이 행에서 수집한 오류
    ) {
        String value = values.get(field);
        if (value.isEmpty() || (maxLength != null && value.length() > maxLength)) {
            errors.add(new Issue("INVALID_VALUE", field, maxLength == null
                    ? "필수값을 입력해 주세요." : "1~" + maxLength + "자로 입력해 주세요."));
        }
    }

    // 엄격한 네 자리 연도 날짜를 읽고 존재하지 않는 날과 DB가 지원하지 않는 0년은 거부
    private static LocalDate date(String value, String field, List<Issue> errors) {
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new DateTimeParseException("잘못된 날짜 형식", value, 0);
            }
            LocalDate parsed = LocalDate.parse(value);
            if (parsed.getYear() == 0) {
                throw new DateTimeParseException("0년은 지원하지 않음", value, 0);
            }
            return parsed;
        } catch (DateTimeParseException exception) {
            errors.add(new Issue("INVALID_VALUE", field, "유효한 YYYY-MM-DD 날짜를 입력해 주세요."));
            return null;
        }
    }

    // 정원 열 생략·빈 값은 null로 두고 음수·소수·정수 범위 초과를 행 오류로 수집
    private static Integer capacity(String value, List<Issue> errors) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            if (!value.matches("[0-9]+")) {
                throw new NumberFormatException();
            }
            return Integer.valueOf(value);
        } catch (NumberFormatException exception) {
            errors.add(new Issue("INVALID_VALUE", "capacity", "0 이상 정수 범위의 정원을 입력해 주세요."));
            return null;
        }
    }

    public record Result(
            CourseImportCsvReader.Row source, // 원래 입력과 열 생략 여부, 아직 DB 참조 검증 전
            LocalDate startDate, // 형식 오류이면 null
            LocalDate endDate, // 형식 오류이면 null
            Integer capacity, // 열 생략·빈 값·오류이면 null, source와 errors로 구분
            LengthType lengthType, // 날짜 오류·역전이면 null, 그 외 서버 계산값
            List<Issue> errors, // 행 값 오류, 파일 형식 오류와 구분
            List<Issue> warnings // 장단기 불일치 등 적용 전 확인할 안내
    ) {
        // 결과의 오류·경고 목록을 외부에서 변경하지 못하게 보존
        public Result {
            errors = List.copyOf(errors);
            warnings = List.copyOf(warnings);
        }
    }

    public record Issue(
            String code, // 행 오류 또는 경고의 내부 식별 코드
            String field, // 해당 CSV 헤더명
            String message // 사용자에게 보여 줄 사유
    ) {
    }
}
