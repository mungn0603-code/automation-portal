package com.team1.portal.domain.organization.dto;

import com.team1.portal.domain.organization.entity.OrgUnit;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record OrgUnitResponse(
        OrgUnitInfo orgUnit // 현재 조직 표시 설정과 참조 집계
) {
    @Schema(name = "ManagedOrgUnitInfo")
    public record OrgUnitInfo(
            String id, // 기존 소속·과정·역할이 참조하는 조직 ID

            String name, // 현재 표시 이름

            int sortOrder, // 작은 값부터 표시, 같으면 ID 순

            boolean isActive, // false면 등록용 선택 목록에서 숨김

            @Schema(description = "기존 폐쇄 여부. 이 API에서는 변경할 수 없음")
            boolean isClosed, // 담당자 조회·신규 등록 제한과 연결된 기존 정책

            long version, // 표시 설정의 동시 변경 검사 버전

            long courseCount, // 보관을 포함한 현재 과정 수

            long userCount, // 비활성·대기 상태를 포함한 소속 사용자 수

            boolean isInUse // 소속·과정·역할 중 하나라도 참조하면 true
    ) {
        // 조회한 조직과 같은 시점의 참조 집계를 응답에 담는다.
        public static OrgUnitInfo from(OrgUnit org, long courseCount, long userCount, boolean inUse) {
            return new OrgUnitInfo(org.getId().toString(), org.getName(), org.getSortOrder(), org.isActive(),
                    org.isClosed(), org.getVersion(), courseCount, userCount, inUse);
        }
    }

    @Schema(name = "OrgUnitDeletionResponse")
    public record Deleted(
            String orgUnitId // 실제 삭제된 조직 ID
    ) {
    }

    public record OrgUnitList(
            List<OrgUnitInfo> items // 표시 순서·ID순 관리 목록
    ) {
        // 응답 생성 이후 목록 변경을 막는다.
        public OrgUnitList {
            items = List.copyOf(items);
        }
    }
}
