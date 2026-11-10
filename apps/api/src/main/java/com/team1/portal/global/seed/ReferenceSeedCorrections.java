package com.team1.portal.global.seed;

import java.util.List;
import java.util.Map;

final class ReferenceSeedCorrections {
    // 승인된 원본 시드 정정 목록만 보관하며 인스턴스 생성은 막음
    private ReferenceSeedCorrections() {
    }

    // 운영 FAQ에서 복수 영역은 예시 데이터 오류로 확인되어 영역 1만 유지하도록 승인됨
    // 원본 users.csv는 보존하고 담당 영역 매핑에만 적용하며 과정 배정·역할은 변경하지 않음
    static final Map<String, List<String>> USER_AREAS = Map.of(
            "user13@example.com", List.of("영역 1")
    );
}
