package com.team1.portal.domain.settingstransfer.dto;

public record SettingsImportPreview(
        int schemaVersion, // 검증한 파일 버전

        String kind, // 검증한 설정 종류

        int itemCount // 파일에 담긴 설정 항목 수
) {
}
