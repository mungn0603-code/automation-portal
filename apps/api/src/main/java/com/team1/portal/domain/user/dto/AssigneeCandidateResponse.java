package com.team1.portal.domain.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record AssigneeCandidateResponse(
        @Schema(description = "현재 페이지의 배정 후보")
        List<Item> items, // 조건을 모두 만족한 활성 담당자 목록
        @Schema(description = "현재 페이지 번호", example = "0")
        int page, // 0부터 시작하는 페이지
        @Schema(description = "페이지당 최대 후보 수", example = "20")
        int size, // 요청한 페이지 크기
        @Schema(description = "검색 조건에 맞는 전체 후보 수", example = "1")
        long totalElements, // 현재 페이지가 아닌 전체 검색 결과 수
        @Schema(description = "전체 페이지 수", example = "1")
        int totalPages // 전체 검색 결과의 페이지 수
) {
    // 응답 목록을 복사해 결과 변경 차단
    public AssigneeCandidateResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "AssigneeCandidateItem")
    public record Item(
            @Schema(description = "후보 사용자 ID", example = "4")
            String id, // 배정 요청에 사용할 문자열 사용자 ID
            @Schema(description = "후보 이름", example = "담당자 A")
            String name, // 선택 화면 표시 이름
            @Schema(description = "후보 이메일", example = "user01@example.com")
            String email, // 동명이인을 구분할 이메일
            @Schema(description = "후보의 소속 조직 ID", example = "1")
            String orgUnitId, // 요청한 조직 조건과 같은 ID
            @Schema(description = "후보가 가진 활성 영역 ID 목록", example = "[\"1\"]")
            List<String> areaIds // 활성 영역만 숫자 ID 오름차순으로 반환
    ) {
        // 영역 목록을 복사해 사용자 정보의 외부 변경 차단
        public Item {
            areaIds = List.copyOf(areaIds);
        }
    }
}
