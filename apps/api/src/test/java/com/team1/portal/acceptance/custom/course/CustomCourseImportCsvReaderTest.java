package com.team1.portal.acceptance.custom.course;

import com.team1.portal.domain.course.service.CourseImportCsvReader;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CustomCourseImportCsvReaderTest {

    private static final String HEADER = "external_key,business,name,start_date,end_date,org_unit";
    private static final String ROW = "C-1,사업 1,예시 과정,2027-01-31,2027-03-31,조직 1";
    private final CourseImportCsvReader reader = new CourseImportCsvReader();

    // T017(업로드 파서 부분): 엑셀 UTF-8 BOM과 CRLF를 읽어 첫 열·한글·마지막 빈 셀 보존
    // 엑셀에서 저장한 BOM 포함 UTF-8 CSV - 첫 열 이름이 깨지지 않고 정상 인식
    @Test
    void T017_readsUtf8BomAndCrLfWithoutCorruptingFirstHeader() {
        var parsed = read("\uFEFF" + HEADER + ",capacity\r\n" + ROW + ",\r\n");

        assertEquals(1, parsed.rows().size());
        var row = parsed.rows().getFirst();
        assertEquals(2, row.rowNumber());
        assertEquals("C-1", row.values().get("external_key"));
        assertEquals("예시 과정", row.values().get("name"));
        assertEquals("", row.values().get("capacity"));
    }

    // T018(업로드 파서 부분): 열 순서가 달라도 이름으로 해석하고 선택 열 생략과 빈 값 구분
    // 열 순서를 바꾼 CSV - 열 이름으로 읽어 정상 처리
    @Test
    void T018_readsReorderedHeadersAndKeepsOptionalColumnPresence() {
        var parsed = read("org_unit,end_date,external_key,name,business,start_date,length_type\n"
                + " 조직 1 ,2027-03-31, C-1 , 예시 과정 ,사업 1,2027-01-31,\n");

        var values = parsed.rows().getFirst().values();
        assertEquals("C-1", values.get("external_key"));
        assertEquals("조직 1", values.get("org_unit"));
        assertEquals("2027-01-31", values.get("start_date"));
        assertEquals("", values.get("length_type"));
        assertFalse(values.containsKey("capacity"));
        assertEquals("org_unit", parsed.headers().getFirst());
    }

    // T020(이메일 입력 해석 부분): 공동 담당 이메일 파싱을 검증하며 실제 배정 저장은 별도 통합 테스트에서 검증
    // 담당자 칸에 ';'로 여러 명 입력 - 공동 담당으로 등록
    @Test
    void T020_normalizesSharedAssigneeEmailsAndDistinguishesOmittedColumn() {
        var parsed = read(HEADER + ",assignee_area1,assignee_area2\n" + ROW
                + ", USER2@EXAMPLE.COM ; user1@example.com;user2@example.com; ,\n");

        var row = parsed.rows().getFirst();
        assertEquals(List.of("user1@example.com", "user2@example.com"), row.assigneeEmails("area1"));
        assertEquals(List.of(), row.assigneeEmails("area2"));
        assertNull(read(HEADER + "\n" + ROW).rows().getFirst().assigneeEmails("area1"));
    }

    // 활성 영역 두 개를 사용하는 UTF-8 업로드 입력 구성
    private CourseImportCsvReader.ParsedCsv read(String csv) {
        return reader.read(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), Set.of("area1", "area2"));
    }
}
