package com.team1.portal.global.seed;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SeedCsvReader {
    // 개발용 고정 형식 CSV를 공통으로 읽는 유틸리티
    private SeedCsvReader() {
    }

    // 클래스패스에 묶인 개발용 CSV를 작업 디렉터리와 무관하게 읽음
    public static List<List<String>> resource(
            String filename, // seed/development 아래 파일 이름
            String header // 기대하는 열 이름과 순서
    ) {
        var stream = SeedCsvReader.class.getResourceAsStream("/seed/development/" + filename);
        if (stream == null) {
            throw new IllegalArgumentException("개발용 시드 CSV를 찾을 수 없습니다: " + filename);
        }
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            return parse(reader.lines().toList(), header);
        } catch (IOException exception) {
            throw new UncheckedIOException("개발용 CSV를 읽을 수 없습니다.", exception);
        }
    }

    // 저장소의 운영 원본을 직접 읽으며 별도 복사본은 사용하지 않음
    public static List<List<String>> readOriginal(
            String filename, // 운영 원본 CSV 파일 이름
            String header // 기대하는 열 이름과 순서
    ) {
        return originalFile(filename, header);
    }

    // IntelliJ 자체 빌드에서도 저장소 루트 또는 apps/api 기준으로 원본을 직접 읽음
    private static List<List<String>> originalFile(String filename, String header) {
        for (Path directory : List.of(Path.of("seed/dummy-pack"), Path.of("../../seed/dummy-pack"))) {
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (var paths = Files.walk(directory)) {
                var matches = paths.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().equals(filename)).toList();
                if (matches.size() == 1) {
                    return parse(Files.readAllLines(matches.getFirst(), StandardCharsets.UTF_8), header);
                }
                if (matches.size() > 1) {
                    throw new IllegalArgumentException("원본 시드 파일 이름이 중복됩니다: " + filename);
                }
            } catch (IOException exception) {
                throw new UncheckedIOException("원본 시드 CSV를 읽을 수 없습니다.", exception);
            }
        }
        throw new IllegalArgumentException("원본 시드 CSV를 찾을 수 없습니다: " + filename);
    }

    // 단순 CSV의 BOM·열 개수를 확인하고 셀 앞뒤 공백 정리
    static List<List<String>> parse(
            List<String> lines, // 읽은 CSV 전체 행
            String header // 첫 행과 비교할 헤더
    ) {
        if (lines.isEmpty() || !lines.getFirst().replaceFirst("^\uFEFF", "").equals(header)) {
            throw new IllegalArgumentException("개발용 CSV 헤더를 확인해 주세요.");
        }
        int width = header.split(",", -1).length;
        List<List<String>> result = new ArrayList<>();
        for (int index = 1; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isBlank()) {
                continue;
            }
            String[] cells = line.split(",", -1);
            if (line.contains("\"") || cells.length != width) {
                throw new IllegalArgumentException("개발용 CSV " + (index + 1) + "행의 열 형식을 확인해 주세요.");
            }
            result.add(java.util.Arrays.stream(cells).map(String::strip).toList());
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("개발용 CSV에 입력할 항목이 없습니다.");
        }
        return List.copyOf(result);
    }
}
