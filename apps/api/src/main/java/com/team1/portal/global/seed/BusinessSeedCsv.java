package com.team1.portal.global.seed;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public final class BusinessSeedCsv {
    // 고정 형식의 사업 시드 CSV만 읽으므로 객체 생성 불필요
    private BusinessSeedCsv() {
    }

    // 같은 개발용 CSV 경로에서 사업 목록을 읽고 전체 검증
    public static List<Row> readDefault() {
        return validate(SeedCsvReader.resource("businesses.csv", "name,order,active"));
    }

    // 테스트나 별도 검증에 사용할 사업 CSV 읽기
    public static List<Row> read(Path path) throws IOException {
        return validate(SeedCsvReader.parse(Files.readAllLines(path, StandardCharsets.UTF_8), "name,order,active"));
    }

    // 사업 이름·순서·활성 여부와 중복 검사
    private static List<Row> validate(List<List<String>> values) {
        List<Row> rows = new ArrayList<>();
        var names = new HashSet<String>();
        for (var fields : values) {
            String name = fields.get(0);
            String active = fields.get(2);
            if (name.isEmpty() || name.length() > 100 || !names.add(name)
                    || !(active.equals("Y") || active.equals("N"))) {
                throw new IllegalArgumentException("개발용 사업 CSV의 이름·활성 여부·중복을 확인해 주세요.");
            }
            try {
                rows.add(new Row(name, Integer.parseInt(fields.get(1)), active.equals("Y")));
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("개발용 사업 CSV의 정렬 순서는 정수여야 합니다.");
            }
        }
        return List.copyOf(rows);
    }

    public record Row(
            String name, // 중복 확인과 입력에 사용할 사업 이름
            int sortOrder, // 화면 표시 순서
            boolean active // Y이면 활성, N이면 비활성
    ) {
    }
}
