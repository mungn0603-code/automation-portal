package com.team1.portal.domain.course.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CourseImportCsvReaderTest {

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

    // PostgreSQL text·JSONB에 저장할 수 없는 NUL을 파일 검증에서 거부
    @Test
    void rejectsNulBeforePreviewPersistence() {
        var error = assertThrows(BusinessException.class,
                () -> read(HEADER + "\n" + ROW.replace("예시 과정", "예시\0과정")));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        assertEquals("file", error.getFieldErrors().getFirst().field());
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

    // 셀 안의 쉼표·이스케이프 따옴표·여러 줄을 보존하고 빈 줄을 건너뛰어 원래 레코드 번호 유지
    @Test
    void readsQuotedFieldsAndCountsRecordsInsteadOfPhysicalLines() {
        String first = "C-1,사업 1,\"과정, \"\"기본\"\"\r\n2차\",2027-01-31,2027-03-31,조직 1";
        var parsed = read(HEADER + "\r\n" + first + "\r\n   \r\n" + ROW + "\r\n");

        assertEquals(List.of(2, 4), parsed.rows().stream().map(CourseImportCsvReader.Row::rowNumber).toList());
        assertEquals("과정, \"기본\"\r\n2차", parsed.rows().getFirst().values().get("name"));
        assertEquals("C-1", parsed.rows().getLast().values().get("external_key"));
    }

    // 따옴표 바깥 공백은 제거하되 닫힌 따옴표 뒤 임의 문자는 파일 오류로 거부
    @Test
    void trimsOuterWhitespaceWithoutAcceptingTextAfterClosedQuote() {
        var parsed = read(HEADER + "\nC-1,사업 1,  \" 예시 과정 \"  ,2027-01-31,2027-03-31,조직 1");
        assertEquals("예시 과정", parsed.rows().getFirst().values().get("name"));

        for (String name : List.of("\"닫히지 않음", "과\"정", "\"과정\"추가", "\"과정\" \"추가\"")) {
            assertFileError(HEADER + "\nC-1,사업 1," + name + ",2027-01-31,2027-03-31,조직 1");
        }
    }

    // 필수 헤더 누락·중복·미지원 열·활성 목록에 없는 영역 열은 파일 전체 오류
    @Test
    void rejectsInvalidHeadersBeforeProducingRows() {
        for (String header : List.of(
                "external_key,business,name,start_date,end_date",
                HEADER + ",name",
                HEADER + ", name ",
                HEADER + ",unknown",
                HEADER + ",assignee_inactive",
                HEADER + ",assignee_"
        )) {
            assertFileError(header + "\n" + ROW);
        }
    }

    // 행의 열 개수가 맞지 않으면 일부 행 결과를 반환하지 않고 파일 전체를 거부
    @Test
    void rejectsTooFewOrTooManyColumnsEvenAfterAValidRow() {
        for (String invalid : List.of("C-2,사업 1", ROW + ",extra", ROW + ",")) {
            assertFileError(HEADER + "\n" + ROW + "\n" + invalid);
        }
    }

    // 빈 파일·헤더만 있는 파일은 거부하고 구분자가 있는 빈 행은 후속 값 검증을 위해 유지
    @Test
    void distinguishesEmptyRecordsFromRowsWithMissingRequiredValues() {
        for (String csv : List.of("", "\uFEFF", HEADER, HEADER + "\n\r\n   \n", "\n" + HEADER + "\n" + ROW)) {
            assertFileError(csv);
        }
        var parsed = read(HEADER + "\n,,,,,\n,사업 1,예시 과정,잘못된날짜,2027-03-31,조직 1\n");
        assertEquals(2, parsed.rows().size());
        assertEquals("", parsed.rows().getFirst().values().get("external_key"));
        assertEquals("잘못된날짜", parsed.rows().getLast().values().get("start_date"));
    }

    // 잘못된 UTF-8을 대체 문자로 저장하지 않고 파일 입력 오류로 거부
    @Test
    void rejectsMalformedUtf8AndReadFailuresWithoutLeakingInput() {
        byte[] prefix = (HEADER + "\nC-1,사업 1,").getBytes(StandardCharsets.UTF_8);
        byte[] malformed = Arrays.copyOf(prefix, prefix.length + 2);
        malformed[prefix.length] = (byte) 0xc3;
        malformed[prefix.length + 1] = (byte) 0x28;
        assertFileError(new ByteArrayInputStream(malformed));

        var failing = new InputStream() {
            // 파일 시스템 예외 문구가 API 안내로 유출되지 않는지 확인할 입력 스트림
            @Override
            public int read() throws IOException {
                throw new IOException("private-storage-path");
            }
        };
        var error = assertThrows(BusinessException.class,
                () -> reader.read(failing, Set.of("area1", "area2")));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        assertEquals("file", error.getFieldErrors().getFirst().field());
        assertFalse(error.getFieldErrors().getFirst().message().contains("private-storage-path"));
    }

    // 정확히 10MiB인 파일은 형식 해석을 허용하고 1바이트 초과하면 디코딩 전에 거부
    @Test
    void enforcesUploadByteBoundary() {
        byte[] prefix = (HEADER + "\nC-1,B,").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ",2027-01-31,2027-03-31,O".getBytes(StandardCharsets.UTF_8);
        byte[] allowed = new byte[CourseImportCsvReader.MAX_BYTES];
        Arrays.fill(allowed, (byte) 'x');
        System.arraycopy(prefix, 0, allowed, 0, prefix.length);
        System.arraycopy(suffix, 0, allowed, allowed.length - suffix.length, suffix.length);

        assertEquals(1, reader.read(new ByteArrayInputStream(allowed), Set.of()).rows().size());
        assertFileError(new ByteArrayInputStream(new byte[CourseImportCsvReader.MAX_BYTES + 1]));
    }

    // 데이터 10,000행까지 허용하며 빈 레코드는 제한에서 제외하고 초과는 전체 거부
    @Test
    void enforcesDataRowBoundaryWithoutCountingBlankRecords() {
        String allowed = HEADER + "\n" + (ROW + "\n\n").repeat(CourseImportCsvReader.MAX_ROWS);
        var parsed = read(allowed);
        assertEquals(CourseImportCsvReader.MAX_ROWS, parsed.rows().size());
        assertEquals(20_000, parsed.rows().getLast().rowNumber());
        assertFileError(allowed + ROW);
    }

    // 반환한 입력을 호출자가 변경해 이후 미리보기 비교 기준을 훼손하지 못하게 함
    @Test
    void parsedInputIsImmutable() {
        var parsed = read(HEADER + ",assignee_area1\n" + ROW + ",user1@example.com");
        assertThrows(UnsupportedOperationException.class, () -> parsed.headers().clear());
        assertThrows(UnsupportedOperationException.class, () -> parsed.rows().clear());
        var row = parsed.rows().getFirst();
        assertThrows(UnsupportedOperationException.class, () -> row.values().put("name", "다른 값"));
        assertThrows(UnsupportedOperationException.class, () -> row.assigneeEmails("area1").clear());
    }

    // 활성 영역 두 개를 사용하는 UTF-8 업로드 입력 구성
    private CourseImportCsvReader.ParsedCsv read(String csv) {
        return reader.read(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), Set.of("area1", "area2"));
    }

    // 잘못된 CSV 문자열을 파일 오류 검증에 전달
    private void assertFileError(String csv) {
        assertFileError(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
    }

    // 파일 단위 오류가 공통 400 코드와 file 필드로 일관되게 반환되는지 검증
    private void assertFileError(InputStream input) {
        var error = assertThrows(BusinessException.class,
                () -> reader.read(input, Set.of("area1", "area2")));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        assertEquals(1, error.getFieldErrors().size());
        assertEquals("file", error.getFieldErrors().getFirst().field());
    }
}
