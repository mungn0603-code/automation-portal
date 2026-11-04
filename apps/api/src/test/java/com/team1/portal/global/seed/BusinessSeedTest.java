package com.team1.portal.global.seed;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BusinessSeedTest {
    @TempDir
    Path directory;

    // 운영 제공 CSV를 그대로 읽어 두 사업의 이름·순서·활성 상태 확인
    @Test
    void readsProvidedCsv() throws IOException {
        var rows = BusinessSeedCsv.readDefault();
        assertEquals(List.of(
                new BusinessSeedCsv.Row("사업 1", 1, true),
                new BusinessSeedCsv.Row("사업 2", 2, true)
        ), rows);
    }

    // 엑셀 UTF-8 BOM·빈 줄·비활성 값을 올바르게 읽음
    @Test
    void supportsBomAndInactiveRow() throws IOException {
        var rows = BusinessSeedCsv.read(csv("\uFEFFname,order,active\n\n 사업 1 ,2,N\n"));
        assertEquals(List.of(new BusinessSeedCsv.Row("사업 1", 2, false)), rows);
    }

    // 뒤쪽 행이 잘못돼도 부분 목록을 반환하지 않음
    @Test
    void rejectsMalformedRowsAndDuplicates() throws IOException {
        for (String body : List.of(
                "name,order,active\n사업 1,1,Y\n사업 2,x,Y",
                "name,order,active\n사업 1,1,Y\n사업 1,2,Y",
                "name,order,active\n사업 1,1,YES",
                "name,order,active\n,1,Y",
                "name,order,active\n\"사업 1\",1,Y",
                "wrong,order,active\n사업 1,1,Y",
                "name,order,active\n"
        )) {
            Path path = csv(body);
            assertThrows(IllegalArgumentException.class, () -> BusinessSeedCsv.read(path));
        }
    }

    // 입력을 재실행해도 기존 값을 덮어쓰거나 중복 생성하지 않음
    @Test
    void repeatedSeedKeepsExistingData() {
        var repository = mock(BusinessRepository.class);
        var stored = new HashMap<String, Business>();
        var existing = new Business("사업 1", 99, false);
        stored.put("사업 1", existing);
        when(repository.findByName(any())).thenAnswer(invocation ->
                Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.save(any())).thenAnswer(invocation -> {
            Business value = invocation.getArgument(0);
            ReflectionTestUtils.setField(value, "id", 2L);
            stored.put(value.getName(), value);
            return value;
        });
        var service = new BusinessSeedService(repository);
        var rows = List.of(
                new BusinessSeedCsv.Row("사업 1", 1, true),
                new BusinessSeedCsv.Row("사업 2", 2, true)
        );

        var first = service.apply(rows);
        assertEquals(List.of(2L), first.createdIds());
        assertEquals(1, first.skippedCount());
        var second = service.apply(rows);
        assertTrue(second.createdIds().isEmpty());
        assertEquals(2, second.skippedCount());
        assertFalse(existing.isActive());
        assertEquals(99, existing.getSortOrder());
        verify(repository, times(1)).save(any());
        verify(repository, times(2)).flush();
    }

    // 다른 시드나 Spring 옵션을 프로그램 인자로 잘못 전달하면 기동 전 차단
    @Test
    void rejectsExtraCommandArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> DevelopmentSeedCommand.main(new String[]{"one", "two"}));
    }

    // 테스트별 CSV 파일을 생성해 입력 형식 검증에 사용
    private Path csv(String text) throws IOException {
        Path path = directory.resolve("businesses.csv");
        Files.writeString(path, text);
        return path;
    }
}
