package com.team1.portal.global.seed;

import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import com.team1.portal.domain.template.entity.ReferenceType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SeedCsvReaderTest {

    // 시드 전용 검증: 공통 파서가 BOM·빈 줄·마지막 빈 선택값을 보존
    // 엑셀에서 저장한 BOM 포함 UTF-8 CSV - 첫 열 이름이 깨지지 않고 정상 인식
    @Test
    void preservesEmptyOptionalCells() {
        var rows = SeedCsvReader.parse(List.of("\uFEFFa,b,c", "", " x ,y,"), "a,b,c");
        assertEquals(List.of(List.of("x", "y", "")), rows);
    }

    // 잘못된 헤더·열 수·따옴표 형식은 부분 입력 전에 거부
    @Test
    void rejectsUnsupportedInput() {
        for (var lines : List.of(
                List.of("wrong", "a,b"),
                List.of("a,b", "x"),
                List.of("a,b", "\"x\",y"),
                List.of("a,b")
        )) {
            assertThrows(IllegalArgumentException.class, () -> SeedCsvReader.parse(lines, "a,b"));
        }
    }

    // Q&A의 인용 쉼표·따옴표·줄바꿈을 보존하고 잘못된 인용은 거부한다.
    @Test
    void readsQuotedKnowledgeCsv() {
        assertEquals(List.of(List.of("x,y", "a\"b\nz")), SeedCsvReader.parseQuoted(
                "\uFEFFa,b\r\n\"x,y\",\"a\"\"b\nz\"\r\n", "a,b"
        ));
        for (String invalid : List.of("a,b\nx,\"y", "a,b\n\"x\"z,y", "a,b\nx")) {
            assertThrows(IllegalArgumentException.class, () -> SeedCsvReader.parseQuoted(invalid, "a,b"));
        }
        var qa = SeedCsvReader.readQuotedOriginal(
                "qa.csv", "qa_key,business,question,answer,source_doc,source_page"
        );
        assertEquals(14, qa.size());
        assertEquals("사업 1;사업 2", qa.getFirst().get(1));
        assertEquals("", qa.get(1).get(1));
        assertTrue(qa.get(1).get(3).contains(","));
        assertEquals(5, SeedCsvReader.readQuotedOriginal(
                "documents.csv", "title,doc_type,business,effective_date,file,url"
        ).size());
        assertEquals(16, SeedCsvReader.readQuotedOriginal(
                "intents.csv", "intent_key,name,business,target_type,target"
        ).size());
        assertEquals(128, SeedCsvReader.readQuotedOriginal("intent_examples.csv", "intent_key,example").size());
    }

    // 원본 계정·복수 역할·목록·공휴일을 누락 없이 읽음
    @Test
    void readsOriginalDummyPack() {
        ReferenceSeedCsv.validate();
        assertEquals(4, ReferenceSeedCsv.ORG_UNITS.size());
        assertEquals(3, ReferenceSeedCsv.AREAS.size());
        assertEquals(21, ReferenceSeedCsv.USERS.size());
        assertEquals(20, ReferenceSeedCsv.ROLES.size());
        assertEquals("강가온", ReferenceSeedCsv.USERS.stream()
                .filter(row -> row.email().equals("user01@example.com")).findFirst().orElseThrow().name());
        assertEquals(2, ReferenceSeedCsv.ROLES.stream()
                .filter(row -> row.email().equals("lead01@example.com")).count());
        var holidays = ReferenceSeedCsv.holidays();
        assertEquals(41, holidays.size());
        assertTrue(holidays.stream().anyMatch(row -> row.date().toString().equals("2027-04-02")
                && row.source() == com.team1.portal.domain.calendar.entity.HolidaySource.MANUAL));
    }

    // 원본 파일은 보존하고 승인된 계정의 담당 영역만 정정하며 다른 계정은 그대로 유지
    @Test
    void appliesApprovedAreaCorrectionWithoutChangingOriginalCsvOrOtherUsers() {
        var originals = SeedCsvReader.readOriginal("users.csv", "email,name,status,org_unit,areas");
        assertEquals("영역 1;영역 3", originals.stream()
                .filter(row -> row.getFirst().equals("user13@example.com"))
                .findFirst().orElseThrow().get(4));
        for (var original : originals) {
            var actual = ReferenceSeedCsv.USERS.stream()
                    .filter(row -> row.email().equals(original.getFirst())).findFirst().orElseThrow();
            var expected = original.getFirst().equals("user13@example.com")
                    ? List.of("영역 1")
                    : original.get(4).isEmpty() ? List.<String>of() : List.of(original.get(4).split(";"));
            assertEquals(expected, actual.areaNames(), original.getFirst());
            assertEquals(original.get(1), actual.name(), original.getFirst());
        }
    }

    // 누락된 리소스는 조용히 빈 목록으로 처리하지 않음
    @Test
    void missingResourceFails() {
        assertThrows(IllegalArgumentException.class, () -> SeedCsvReader.readOriginal("missing.csv", "name"));
    }
    // 원본 28개 템플릿·20개 과정·119개 처리 기록이 누락 없이 읽히는지 확인
    @Test
    void readsOriginalCoursesTemplatesAndLogs() {
        assertEquals(28, CourseSeedCsv.templates().size());
        assertEquals(20, CourseSeedCsv.courses().size());
        assertEquals(119, CourseSeedCsv.logs().size());
        var joint = CourseSeedCsv.courses().stream()
                .filter(row -> row.externalKey().equals("C-0007~1")).findFirst().orElseThrow();
        assertEquals(java.util.List.of("user11@example.com", "user12@example.com"),
                joint.assignments().get("area3"));
        assertTrue(CourseSeedCsv.courses().stream().anyMatch(row ->
                row.assignments().values().stream().anyMatch(emails -> emails.contains("nobody@example.com"))));
    }

    // 원본의 모든 처리 기록이 실제 생성될 과정·템플릿·월 주기와 연결되는지 확인
    @Test
    void everyLogResolvesToAGeneratedOccurrence() {
        var templates = CourseSeedCsv.templates();
        var courses = CourseSeedCsv.courses().stream()
                .collect(Collectors.toMap(CourseSeedCsv.CourseRow::externalKey, row -> row));
        Set<String> users = ReferenceSeedCsv.USERS.stream().map(ReferenceSeedCsv.UserData::email)
                .collect(Collectors.toSet());
        for (var log : CourseSeedCsv.logs()) {
            var course = courses.get(log.courseKey());
            assertNotNull(course, log.courseKey());
            var template = templates.stream().filter(row -> row.business().equals(course.business())
                    && row.key().equals(log.templateKey())).findFirst().orElseThrow();
            assertNotEquals(ReferenceType.ALWAYS, template.base());
            assertTrue(users.contains(log.actor()));
            if (template.base() == ReferenceType.MONTH_END) {
                int cycles = new MonthlyCycleCalculator().calculate(course.start(), course.end()).size();
                assertTrue(log.cycle() > 0 && log.cycle() <= cycles, log.toString());
            } else {
                assertEquals(0, log.cycle());
            }
        }
    }

    // 원본 파싱 단계에서는 취소자·시각을 변경하지 않음
    @Test
    void preservesHistoricalCancellationActorAndSource() {
        var cancellation = CourseSeedCsv.logs().stream()
                .filter(row -> row.action().equals("CANCEL_COMPLETION")).findFirst().orElseThrow();
        assertEquals("user09@example.com", cancellation.actor());
        assertEquals("취소", cancellation.original().get("action"));
        assertEquals("2026-09-22T12:04:00+09:00", cancellation.original().get("at"));
    }
    // 운영 제공 CSV를 그대로 읽어 두 사업의 이름·순서·활성 상태 확인
    @Test
    void readsProvidedCsv() {
        var rows = ReferenceSeedCsv.businesses();
        assertEquals(List.of(
                new ReferenceSeedCsv.BusinessRow("사업 1", 1, true),
                new ReferenceSeedCsv.BusinessRow("사업 2", 2, true)
        ), rows);
    }

    // 시드 전용 검증: 엑셀 UTF-8 BOM·빈 줄·비활성 값을 올바르게 읽음
    // 엑셀에서 저장한 BOM 포함 UTF-8 CSV - 첫 열 이름이 깨지지 않고 정상 인식
    @Test
    void supportsBomAndInactiveRow() {
        var rows = ReferenceSeedCsv.parseBusinesses(
                SeedCsvReader.parse(List.of("\uFEFFname,order,active", "", " 사업 1 ,2,N"), "name,order,active")
        );
        assertEquals(List.of(new ReferenceSeedCsv.BusinessRow("사업 1", 2, false)), rows);
    }

    // 뒤쪽 행이 잘못돼도 부분 목록을 반환하지 않음
    @Test
    void rejectsMalformedRowsAndDuplicates() {
        for (String body : List.of(
                "name,order,active\n사업 1,1,Y\n사업 2,x,Y",
                "name,order,active\n사업 1,1,Y\n사업 1,2,Y",
                "name,order,active\n사업 1,1,YES",
                "name,order,active\n,1,Y",
                "name,order,active\n\"사업 1\",1,Y",
                "wrong,order,active\n사업 1,1,Y",
                "name,order,active\n"
        )) {
            assertThrows(IllegalArgumentException.class, () -> ReferenceSeedCsv.parseBusinesses(
                    SeedCsvReader.parse(body.lines().toList(), "name,order,active")
            ));
        }
    }
}
