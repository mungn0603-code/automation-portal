package com.team1.portal.domain.course.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
public class CourseImportCsvReader {

    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final int MAX_ROWS = 10_000;

    private static final Set<String> REQUIRED_HEADERS = Set.of(
            "external_key", "business", "name", "start_date", "end_date", "org_unit"
    );
    private static final Set<String> OPTIONAL_HEADERS = Set.of("capacity", "length_type");

    // 스트림은 호출자가 닫으며 파일 한도를 먼저 검사한 뒤 UTF-8·헤더·레코드 형식만 해석
    public ParsedCsv read(
            InputStream input, // 업로드 파일 스트림
            Set<String> activeAreaCodes // 헤더에 사용할 수 있는 현재 활성 영역 코드
    ) {
        Objects.requireNonNull(input);
        var codes = Set.copyOf(activeAreaCodes);
        byte[] bytes;
        try {
            bytes = input.readNBytes(MAX_BYTES + 1);
        } catch (IOException exception) {
            throw invalid("파일을 읽을 수 없습니다.");
        }
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw invalid("비어 있지 않은 10MiB 이하 CSV 파일을 선택해 주세요.");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException exception) {
            throw invalid("UTF-8 형식의 CSV 파일을 선택해 주세요.");
        }
        if (text.indexOf('\0') >= 0) {
            throw invalid("CSV 파일에는 NUL 문자를 포함할 수 없습니다.");
        }
        return new Parser(codes).parse(text);
    }

    public record ParsedCsv(
            List<String> headers, // 입력 순서의 헤더, 선택 열 생략 여부를 유지

            List<Row> rows // 빈 레코드를 제외한 원래 순서의 데이터 행
    ) {
        // 검증한 헤더·행 목록을 호출자가 바꾸지 못하게 복사
        public ParsedCsv {
            headers = List.copyOf(headers);
            rows = List.copyOf(rows);
        }
    }

    public record Row(
            int rowNumber, // 헤더가 1인 레코드 번호, 셀 안 줄바꿈은 세지 않음

            Map<String, String> values // 선택 열 생략은 키 없음, 입력한 빈 셀은 빈 문자열
    ) {
        // 열 순서와 선택 열의 존재 여부를 유지한 불변 입력 보존
        public Row {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        // 공동 담당 이메일을 정규화하며 null은 열 생략, 빈 목록은 명시적 배정 해제
        public List<String> assigneeEmails(String areaCode) {
            String value = values.get("assignee_" + areaCode);
            if (value == null) {
                return null;
            }
            return Arrays.stream(value.split(";", -1))
                    .map(String::strip)
                    .filter(email -> !email.isEmpty())
                    .map(email -> email.toLowerCase(Locale.ROOT))
                    .distinct()
                    .sorted()
                    .toList();
        }
    }

    private static class Parser {

        private final Set<String> areaCodes;
        private final List<Row> rows = new ArrayList<>();
        private final List<String> cells = new ArrayList<>();
        private final StringBuilder cell = new StringBuilder();
        private List<String> headers;
        private int rowNumber = 1;
        private boolean quoted;
        private boolean closedQuote;
        private boolean hasCsvSyntax;

        // 파일별 상태를 독립적으로 만들어 동시 업로드가 파서 상태를 공유하지 않게 함
        private Parser(Set<String> areaCodes) {
            this.areaCodes = areaCodes;
        }

        // 따옴표 안의 쉼표·줄바꿈을 셀로 유지하고 밖의 구분자로만 레코드 분리
        private ParsedCsv parse(String text) {
            int start = text.startsWith("\uFEFF") ? 1 : 0;
            for (int index = start; index < text.length(); index++) {
                char value = text.charAt(index);
                if (quoted) {
                    if (value == '"') {
                        if (index + 1 < text.length() && text.charAt(index + 1) == '"') {
                            cell.append('"');
                            index++;
                        } else {
                            quoted = false;
                            closedQuote = true;
                        }
                    } else {
                        cell.append(value);
                    }
                } else if (value == ',') {
                    finishCell();
                    hasCsvSyntax = true;
                    if (cells.size() >= columnLimit()) {
                        throw invalid("CSV " + rowNumber + "행의 열 개수를 확인해 주세요.");
                    }
                } else if (value == '\r' || value == '\n') {
                    finishRecord();
                    if (value == '\r' && index + 1 < text.length() && text.charAt(index + 1) == '\n') {
                        index++;
                    }
                } else if (closedQuote) {
                    if (!Character.isWhitespace(value)) {
                        throw invalid("CSV " + rowNumber + "행의 따옴표 형식을 확인해 주세요.");
                    }
                } else if (value == '"') {
                    if (!cell.toString().isBlank()) {
                        throw invalid("CSV " + rowNumber + "행의 따옴표 형식을 확인해 주세요.");
                    }
                    cell.setLength(0);
                    quoted = true;
                    hasCsvSyntax = true;
                } else {
                    cell.append(value);
                }
            }
            if (quoted) {
                throw invalid("CSV " + rowNumber + "행의 닫히지 않은 따옴표를 확인해 주세요.");
            }
            if (!cells.isEmpty() || !cell.isEmpty() || hasCsvSyntax) {
                finishRecord();
            }
            if (headers == null || rows.isEmpty()) {
                throw invalid("헤더와 데이터 행이 있는 CSV 파일을 선택해 주세요.");
            }
            return new ParsedCsv(headers, rows);
        }

        // 셀 공백을 정리하고 다음 셀의 따옴표 상태 초기화
        private void finishCell() {
            cells.add(cell.toString().strip());
            cell.setLength(0);
            closedQuote = false;
        }

        // 빈 줄은 건너뛰되 구분자가 있는 빈 값 행은 검증 대상으로 유지
        private void finishRecord() {
            finishCell();
            boolean blank = !hasCsvSyntax && cells.size() == 1 && cells.getFirst().isEmpty();
            if (headers == null) {
                validateHeaders();
                headers = List.copyOf(cells);
            } else if (!blank) {
                if (cells.size() != headers.size()) {
                    throw invalid("CSV " + rowNumber + "행의 열 개수를 확인해 주세요.");
                }
                if (rows.size() >= MAX_ROWS) {
                    throw invalid("CSV 데이터는 10,000행 이하로 입력해 주세요.");
                }
                Map<String, String> values = new LinkedHashMap<>();
                for (int column = 0; column < headers.size(); column++) {
                    values.put(headers.get(column), cells.get(column));
                }
                rows.add(new Row(rowNumber, values));
            }
            rowNumber++;
            cells.clear();
            hasCsvSyntax = false;
        }

        // 열 이름으로 필수·선택·활성 영역 열을 판별하고 중복과 알 수 없는 열 거부
        private void validateHeaders() {
            Set<String> seen = new HashSet<>();
            for (String header : cells) {
                boolean assignee = header.startsWith("assignee_")
                        && areaCodes.contains(header.substring("assignee_".length()));
                if (!seen.add(header) || (!REQUIRED_HEADERS.contains(header)
                        && !OPTIONAL_HEADERS.contains(header) && !assignee)) {
                    throw invalid("중복되거나 지원하지 않는 CSV 헤더가 있습니다.");
                }
            }
            if (!seen.containsAll(REQUIRED_HEADERS)) {
                throw invalid("CSV 필수 헤더를 모두 입력해 주세요.");
            }
        }

        // 과도한 구분자로 메모리를 소모하지 않도록 가능한 열 개수에서 즉시 차단
        private int columnLimit() {
            return headers == null ? REQUIRED_HEADERS.size() + OPTIONAL_HEADERS.size() + areaCodes.size()
                    : headers.size();
        }
    }

    // 파일 내용을 노출하지 않고 업로드 입력 필드에 오류 연결
    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError("file", message)));
    }
}
