package com.team1.portal.domain.document.storage;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class DocumentFileStorage {
    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern KEY = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.pdf"
    );

    private final Path directory;
    private final long maxBytes;

    // 저장 경로만 준비하고 애플리케이션 시작 시 파일·폴더를 생성하지 않는다.
    public DocumentFileStorage(
            @Value("${portal.documents.storage-dir}") Path directory, // 영속 파일을 보관할 운영 폴더
            @Value("${spring.servlet.multipart.max-file-size:10MB}") DataSize maxSize // 서버 업로드 제한과 같은 크기
    ) {
        if (maxSize.toBytes() <= 0) {
            throw new IllegalArgumentException("문서 파일 크기 제한은 0보다 커야 합니다.");
        }
        this.directory = directory.toAbsolutePath().normalize();
        this.maxBytes = maxSize.toBytes();
    }

    // 이름과 PDF 헤더를 검사하고 서버가 만든 독립 키로 저장하며 중간 실패 파일은 제거한다.
    public StoredFile store(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > maxBytes) {
            throw invalidFile();
        }
        String filename = originalFilename(file.getOriginalFilename());
        Path target = null;
        try (InputStream input = file.getInputStream()) {
            byte[] header = input.readNBytes(PDF_HEADER.length);
            if (header.length > maxBytes || !Arrays.equals(header, PDF_HEADER)) {
                throw invalidFile();
            }
            Files.createDirectories(directory);
            String key = UUID.randomUUID() + ".pdf";
            Path destination = directory.resolve(key);
            long bytes = header.length;
            try (OutputStream output = Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW)) {
                // 새 파일을 만든 뒤에만 정리 대상으로 지정해 기존 파일은 삭제하지 않는다.
                target = destination;
                output.write(header);
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (read > maxBytes - bytes) {
                        throw invalidFile();
                    }
                    output.write(buffer, 0, read);
                    bytes += read;
                }
            }
            return new StoredFile(key, filename, bytes);
        } catch (IOException exception) {
            removeIncomplete(target);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        } catch (RuntimeException exception) {
            removeIncomplete(target);
            if (exception instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
    }

    // 인증·공개 범위를 확인한 호출자만 파일을 열고 반환 스트림을 반드시 닫는다.
    public InputStream open(String key) {
        Path path = resolve(key);
        try {
            return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException exception) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
    }

    // DB·색인 처리 흐름에서 확정한 파일만 삭제하며 이미 없는 파일은 그대로 둔다.
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
    }

    // 외부 입력이나 과거 시드 경로를 저장 루트의 실제 경로로 직접 해석하지 않는다.
    private Path resolve(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return directory.resolve(key);
    }

    // 브라우저가 보낸 경로는 표시용 파일명만 남기고 확장자·제어 문자를 검사한다.
    private String originalFilename(String value) {
        if (value == null) {
            throw invalidFile();
        }
        String name = value.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || !name.toLowerCase(Locale.ROOT).endsWith(".pdf")
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw invalidFile();
        }
        return name;
    }

    // 원본 파일명·경로·내용을 노출하지 않는 공통 파일 입력 오류를 만든다.
    private BusinessException invalidFile() {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                new ErrorResponse.FieldError("file", "크기 제한 이하의 비어 있지 않은 PDF 파일을 선택해 주세요.")
        ));
    }

    // 저장 도중 생성한 파일만 정리하고 정리가 실패하면 서버 오류로 처리한다.
    private void removeIncomplete(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
    }

    public record StoredFile(
            String key, // 서버가 생성한 저장 키. 클라이언트가 경로로 지정하지 않음

            String originalFilename, // 경로·제어 문자를 제거하거나 거부한 표시용 이름

            long size // 실제로 저장한 바이트 수
    ) {
    }
}
