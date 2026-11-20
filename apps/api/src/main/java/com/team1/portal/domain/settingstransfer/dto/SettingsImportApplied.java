package com.team1.portal.domain.settingstransfer.dto;

public record SettingsImportApplied(
        String kind, // 적용한 설정 종류

        int itemCount // 저장 결과에 반영된 파일 항목 수, 동일 값 포함
) {
}
