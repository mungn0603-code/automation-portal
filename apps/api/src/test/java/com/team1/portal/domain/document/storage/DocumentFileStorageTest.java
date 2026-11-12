package com.team1.portal.domain.document.storage;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocumentFileStorageTest {
    @TempDir
    private Path temporary;

    // 시작 시 폴더를 만들지 않고 같은 이름의 PDF도 서로 독립 저장·열람·삭제한다.
    @Test
    void storesIndependentFilesAndDeletesIdempotently() throws IOException {
        Path directory = temporary.resolve("uploads");
        var storage = storage(directory, 1024);
        assertFalse(Files.exists(directory));
        var file = file("C:\\fakepath\\안내.PDF", "%PDF-1.7\nexample");
        var first = storage.store(file);
        var second = storage.store(file);
        assertNotEquals(first.key(), second.key());
        assertEquals("안내.PDF", first.originalFilename());
        assertEquals(file.getSize(), first.size());
        try (var input = storage.open(first.key())) {
            assertArrayEquals(file.getBytes(), input.readAllBytes());
        }
        storage.delete(first.key());
        storage.delete(first.key());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> storage.open(first.key())).getErrorCode());
        try (var input = storage.open(second.key())) {
            assertArrayEquals(file.getBytes(), input.readAllBytes());
        }
    }

    // 같은 업로드 제한값을 사용하며 실제 바이트 수의 경계까지 허용한다.
    @Test
    void enforcesExactSizeBoundary() throws IOException {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("storage-test", Map.of(
                    "portal.documents.storage-dir", temporary.toString(),
                    "spring.servlet.multipart.max-file-size", "12B"
            )));
            context.getBeanFactory().setConversionService(new ApplicationConversionService());
            context.register(DocumentFileStorage.class);
            context.refresh();
            var storage = context.getBean(DocumentFileStorage.class);
            assertEquals(12, storage.store(file("valid.pdf", "%PDF-1234567")).size());
            var failure = assertThrows(BusinessException.class,
                    () -> storage.store(file("large.pdf", "%PDF-12345678")));
            assertEquals(ErrorCode.VALIDATION_ERROR, failure.getErrorCode());
            assertEquals(1, fileCount(temporary));
        }
    }

    // 크기 메타데이터를 신뢰하지 않고 읽은 바이트 수로 제한하며 초과 파일을 정리한다.
    @ParameterizedTest
    @ValueSource(longs = {3, 12})
    void rejectsUnderreportedSizeWithoutLeavingPartialFile(long limit) throws IOException {
        var storage = storage(temporary, limit);
        var file = new MockMultipartFile("file", "large.pdf", "application/pdf",
                "%PDF-1234567890123456789".getBytes(StandardCharsets.US_ASCII)) {
            // 입력 메타데이터가 실제 내용보다 작은 상황을 재현한다.
            @Override
            public long getSize() {
                return 1;
            }
        };
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class, () -> storage.store(file)).getErrorCode());
        assertEquals(0, fileCount(temporary));
    }

    // 확장자·헤더·빈 파일·표시 이름의 제어 문자가 잘못된 입력은 파일을 남기지 않는다.
    @ParameterizedTest
    @CsvSource(value = {"manual.txt|%PDF-1.7", "manual.pdf|not-pdf", "manual.pdf|%PDF",
            "manual.pdf|''", "bad\tname.pdf|%PDF-1.7", "|%PDF-1.7"}, delimiter = '|')
    void rejectsInvalidFileMetadataOrHeader(String name, String content) throws IOException {
        var storage = storage(temporary, 1024);
        var failure = assertThrows(BusinessException.class,
                () -> storage.store(file(name, content == null ? "" : content)));
        assertEquals(ErrorCode.VALIDATION_ERROR, failure.getErrorCode());
        assertEquals("file", failure.getFieldErrors().getFirst().field());
        assertEquals(0, fileCount(temporary));
    }

    // 파일을 만든 뒤 읽기 실패가 나면 부분 파일을 지우고 내부 원인은 응답에 담지 않는다.
    @Test
    void removesPartialFileAfterReadFailure() throws IOException {
        var storage = storage(temporary, 1024);
        var file = new MockMultipartFile("file", "manual.pdf", "application/pdf", "%PDF-1.7".getBytes()) {
            // PDF 헤더 다음 청크부터 외부 스트림이 끊기는 상황을 재현한다.
            @Override
            public InputStream getInputStream() throws IOException {
                return new FilterInputStream(new ByteArrayInputStream(getBytes())) {
                    private int count;

                    // 헤더는 읽히고 본문을 복사할 때만 실패하게 한다.
                    @Override
                    public int read(byte[] bytes, int offset, int length) throws IOException {
                        if (length > 0 && count >= 5) {
                            throw new IOException("sensitive-path");
                        }
                        int read = super.read(bytes, offset, length);
                        count += Math.max(0, read);
                        return read;
                    }
                };
            }
        };
        var failure = assertThrows(BusinessException.class, () -> storage.store(file));
        assertEquals(ErrorCode.INTERNAL_ERROR, failure.getErrorCode());
        assertNull(failure.getCause());
        assertEquals(0, fileCount(temporary));
    }

    // 잘못된 저장 폴더를 기존 파일로 덮어쓰지 않고 서버 오류로 알린다.
    @Test
    void preservesExistingFileWhenDirectoryIsInvalid() throws IOException {
        Path path = temporary.resolve("existing");
        Files.writeString(path, "preserved");
        var storage = storage(path, 1024);
        var failure = assertThrows(BusinessException.class, () -> storage.store(file("manual.pdf", "%PDF-1.7")));
        assertEquals(ErrorCode.INTERNAL_ERROR, failure.getErrorCode());
        assertEquals("preserved", Files.readString(path));
    }

    // 저장 루트 밖 경로나 임의 파일명으로 열람·삭제할 수 없다.
    @ParameterizedTest
    @ValueSource(strings = {"../outside.pdf", "/tmp/outside.pdf", "manual.pdf", "", "../"})
    void rejectsNonGeneratedStorageKeys(String key) throws IOException {
        var storage = storage(temporary.resolve("uploads"), 1024);
        Path outside = temporary.resolve("outside.pdf");
        Files.writeString(outside, "preserved");
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> storage.open(key)).getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> storage.delete(key)).getErrorCode());
        assertEquals("preserved", Files.readString(outside));
    }

    // 저장 키 모양의 심볼릭 링크도 따라가지 않고 삭제 시 링크 대상은 보존한다.
    @Test
    void doesNotFollowSymbolicLink() throws IOException {
        Path directory = temporary.resolve("uploads");
        Files.createDirectories(directory);
        Path outside = temporary.resolve("outside.pdf");
        Files.writeString(outside, "preserved");
        String key = "00000000-0000-0000-0000-000000000001.pdf";
        Files.createSymbolicLink(directory.resolve(key), outside);
        var storage = storage(directory, 1024);
        assertThrows(BusinessException.class, () -> storage.open(key));
        storage.delete(key);
        assertEquals("preserved", Files.readString(outside));
    }

    // 시드 원본은 정규화 형식과 무관하게 열고 삭제 요청으로 공유 자원을 지우지 않는다.
    @Test
    void readsSeedPdfAcrossUnicodeNormalization() throws IOException {
        var storage = storage(temporary, 1024);
        String key = "seed/dummy-pack/08_문서/사내생활안내서_예시.pdf";
        for (String value : new String[]{key, "seed/dummy-pack/08_문서/"
                + java.text.Normalizer.normalize("사내생활안내서_예시.pdf", java.text.Normalizer.Form.NFD)}) {
            assertTrue(storage.resource(value).contentLength() > 5);
            try (var input = storage.open(value)) {
                assertEquals("%PDF-", new String(input.readNBytes(5), StandardCharsets.US_ASCII));
            }
            storage.delete(value);
            assertTrue(storage.resource(value).exists());
        }
    }

    // 실제 폴더와 바이트 제한을 사용하는 저장소를 만든다.
    private DocumentFileStorage storage(Path directory, long limit) {
        return new DocumentFileStorage(directory, DataSize.ofBytes(limit));
    }

    // MIME 값에 의존하지 않는 파일 검사를 위해 일반 텍스트 MIME으로 전달한다.
    private MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.US_ASCII));
    }

    // 스트림을 닫으면서 실제 남은 파일 수를 확인한다.
    private long fileCount(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.count();
        }
    }
}
