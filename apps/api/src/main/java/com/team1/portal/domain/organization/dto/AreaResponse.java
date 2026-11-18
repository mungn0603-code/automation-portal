package com.team1.portal.domain.organization.dto;

import com.team1.portal.domain.organization.entity.Area;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record AreaResponse(
        AreaInfo area // 현재 표시 설정과 참조 집계
) {
    @Schema(name = "ManagedAreaInfo")
    public record AreaInfo(
            String id, // 기존 배정·역할·업무가 참조하는 영역 ID

            @Schema(description = "서버가 관리하는 읽기 전용 내부 코드. 이름 변경과 무관하게 유지")
            String code, // 생성 후 변경하지 않는 내부 식별 코드

            String name, // 현재 표시 이름

            int sortOrder, // 표시 순서, 같으면 ID 순

            boolean isActive, // false면 등록용·사용자 관리용 선택 목록에서 숨김

            boolean allowCrossAreaView, // 해당 영역을 지정받은 담당자의 배정 과정 내 타 영역 조회 허용

            long version, // 동시 변경 검사 버전

            long courseCount, // 배정·업무로 연결된 중복 없는 과정 수

            long userCount, // 담당·열람 영역 지정 사용자 수

            boolean isInUse // 지정 영역·리더 범위·배정·템플릿·업무 중 참조가 있으면 true
    ) {
        // 기존 영역과 현재 참조 집계를 관리 응답으로 변환한다.
        public static AreaInfo from(Area area, long courseCount, long userCount, boolean inUse) {
            return new AreaInfo(area.getId().toString(), area.getCode(), area.getName(), area.getSortOrder(),
                    area.isActive(), area.isAllowCrossAreaView(), area.getVersion(), courseCount, userCount, inUse);
        }
    }

    @Schema(name = "AreaDeletionResponse")
    public record Deleted(
            String areaId // 실제 삭제된 영역 ID
    ) {
    }

    public record AreaList(
            List<AreaInfo> items // 표시 순서·ID순 관리 목록
    ) {
        // 응답 생성 이후 목록 변경을 막는다.
        public AreaList {
            items = List.copyOf(items);
        }
    }
}
