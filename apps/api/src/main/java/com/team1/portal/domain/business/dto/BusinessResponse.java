package com.team1.portal.domain.business.dto;

import com.team1.portal.domain.business.entity.Business;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record BusinessResponse(
        BusinessInfo business // 저장 후 사업 설정과 현재 과정 수
) {
    public record BusinessInfo(
            String id, // 변경되지 않는 사업 ID

            String name, // 현재 사업 이름

            int sortOrder, // 표시 순서, 같으면 ID 순

            boolean isActive, // false면 일반 사업 선택 목록에서 숨김

            long version, // 동시 변경 검사에 사용하는 버전

            long courseCount, // 보관을 포함한 연결 과정 수

            @Schema(description = "과정 외 참조도 포함한 사용 여부. true면 삭제 대신 숨김 사용")
            boolean isInUse // 다른 참조도 포함한 사용 여부, true면 삭제 불가
    ) {
        // 현재 사업과 별도로 집계한 과정 수를 응답으로 만든다.
        public static BusinessInfo from(Business business, long courseCount, boolean inUse) {
            return new BusinessInfo(business.getId().toString(), business.getName(), business.getSortOrder(),
                    business.isActive(), business.getVersion(), courseCount, inUse);
        }
    }

    @Schema(name = "BusinessDeletionResponse")
    public record Deleted(
            String businessId // 실제 삭제된 사업 ID
    ) {
    }

    public record BusinessList(
            List<BusinessInfo> items // 표시 순서·ID순 관리 목록
    ) {
        // 응답 생성 이후 목록 변경을 막는다.
        public BusinessList {
            items = List.copyOf(items);
        }
    }
}
