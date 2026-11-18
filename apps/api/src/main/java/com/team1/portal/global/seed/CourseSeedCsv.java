package com.team1.portal.global.seed;

import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.template.entity.ReferenceType;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CourseSeedCsv {
    private static final String TEMPLATE_HEADER =
            "business,template_key,name,stage,area,tags,base,offset,offset_long,offset_short,performer,system,linked_doc,review_required";
    private static final String LOG_HEADER =
            "external_key,template_key,cycle_no,action,actor,on_behalf_of,at,memo";

    // 운영 원본 과정 관련 CSV 변환만 제공
    private CourseSeedCsv() {
    }

    // 원본 템플릿의 제목·오프셋·표시 정보를 유지
    public static List<TemplateRow> templates() {
        return SeedCsvReader.readOriginal("task_templates.csv", TEMPLATE_HEADER).stream()
                .map(row -> new TemplateRow(
                        row.get(0), row.get(1), row.get(2), row.get(3), row.get(4), row.get(5),
                        switch (row.get(6)) {
                            case "시작일" -> ReferenceType.COURSE_START;
                            case "종료일" -> ReferenceType.COURSE_END;
                            case "월주기종료일" -> ReferenceType.MONTH_END;
                            case "상시" -> ReferenceType.ALWAYS;
                            default -> throw new IllegalArgumentException("원본 템플릿 기준일을 확인해 주세요.");
                        }, number(row.get(7)), number(row.get(8)), number(row.get(9)),
                        row.get(10), row.get(11), row.get(12), flag(row.get(13))
                )).toList();
    }

    // 영역 코드로 배정 열을 찾아 원본의 공동 담당자·미등록 이메일을 유지
    public static List<CourseRow> courses() {
        String header = "external_key,business,name,start_date,end_date,capacity,length_type,org_unit"
                + ReferenceSeedCsv.AREAS.stream().map(area -> ",assignee_" + area.code())
                .collect(java.util.stream.Collectors.joining());
        return SeedCsvReader.readOriginal("courses.csv", header).stream().map(row -> {
            Map<String, List<String>> assignments = new LinkedHashMap<>();
            for (int i = 0; i < ReferenceSeedCsv.AREAS.size(); i++) {
                assignments.put(ReferenceSeedCsv.AREAS.get(i).code(), row.get(8 + i).isEmpty()
                        ? List.of() : List.of(row.get(8 + i).split(";")));
            }
            var start = LocalDate.parse(row.get(3));
            var end = LocalDate.parse(row.get(4));
            Integer capacity = number(row.get(5));
            if (end.isBefore(start) || capacity != null && capacity < 0) {
                throw new IllegalArgumentException("원본 과정 날짜·정원을 확인해 주세요.");
            }
            return new CourseRow(row.get(0), row.get(1), row.get(2), start, end, capacity,
                    switch (row.get(6)) {
                        case "장기" -> LengthType.LONG;
                        case "단기" -> LengthType.SHORT;
                        default -> throw new IllegalArgumentException("원본 과정 장단기를 확인해 주세요.");
                    }, row.get(7), Map.copyOf(assignments));
        }).toList();
    }

    // 원본 처리 시각 순서로 이력을 재생하며 같은 시각에는 파일 순서 유지
    public static List<LogRow> logs() {
        var columns = List.of(LOG_HEADER.split(","));
        return SeedCsvReader.readOriginal("completion_logs.csv", LOG_HEADER).stream().map(row -> {
            Map<String, String> original = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                original.put(columns.get(i), row.get(i));
            }
            return new LogRow(row.get(0), row.get(1), Integer.parseInt(row.get(2)),
                    switch (row.get(3)) {
                        case "완료" -> "COMPLETE";
                        case "확인" -> "REVIEW";
                        case "취소" -> "CANCEL_COMPLETION";
                        default -> throw new IllegalArgumentException("원본 처리 동작을 확인해 주세요.");
                    }, row.get(4), row.get(5), OffsetDateTime.parse(row.get(6)), row.get(7),
                    java.util.Collections.unmodifiableMap(original));
        }).sorted(java.util.Comparator.comparing(LogRow::at)).toList();
    }

    // 선택 숫자의 빈 값을 null로 보존
    private static Integer number(String value) {
        return value.isEmpty() ? null : Integer.valueOf(value);
    }

    // 확인 여부를 원본 Y/N 값으로만 읽음
    private static boolean flag(String value) {
        return switch (value) {
            case "Y" -> true;
            case "N" -> false;
            default -> throw new IllegalArgumentException("원본 확인 여부를 확인해 주세요.");
        };
    }

    public record TemplateRow(
            String business, // 사업 이름
            String key, // 사업 내 템플릿 키
            String name, // 원본 제목
            String stage, // 업무 단계
            String area, // 영역 이름
            String tags, // 원본 태그, 시드 자동 연결은 미지원
            ReferenceType base, // 기준일 유형
            Integer offset, // 기본 오프셋, 상시 null
            Integer longOffset, // 장기 오프셋, 없으면 null
            Integer shortOffset, // 단기 오프셋, 없으면 null
            String performer, // 수행자 표시
            String system, // 시스템 표시
            String linkedDoc, // 원본 문서명, 시드 자동 연결은 미지원
            boolean review // 확인 대상 여부
    ) {
    }

    public record CourseRow(
            String externalKey, // 원본 과정 키
            String business, // 사업 이름
            String name, // 과정 이름
            LocalDate start, // 시작일
            LocalDate end, // 종료일
            Integer capacity, // 정원, 미지정 null
            LengthType lengthType, // 원본에 명시된 장단기
            String org, // 조직 이름
            Map<String, List<String>> assignments // 영역 코드별 이메일
    ) {
    }

    public record LogRow(
            String courseKey, // 대상 과정 키
            String templateKey, // 대상 템플릿 키
            int cycle, // 월 주기 번호, 단일 0
            String action, // 내부 처리 동작
            String actor, // 실제 처리자 이메일
            String onBehalfOf, // 원본 대리 처리 대상, 없으면 빈 값
            OffsetDateTime at, // 원본 처리 시각
            String memo, // 원본 메모
            Map<String, String> original // 출처를 보존할 원본 행
    ) {
    }
}
