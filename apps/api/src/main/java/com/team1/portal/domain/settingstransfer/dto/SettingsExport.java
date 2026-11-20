package com.team1.portal.domain.settingstransfer.dto;

import com.team1.portal.domain.template.entity.ReferenceType;

import java.util.List;

public record SettingsExport(
        int schemaVersion, // 파일 구조의 버전

        String kind, // 파일에 담긴 설정 종류

        Object data // 종류별 설정 데이터
) {
    public record Lists(
            List<Business> businesses, // 사업 목록

            List<Area> areas, // 영역 목록

            List<OrgUnit> orgUnits // 조직 단위 목록
    ) {
    }

    public record Business(
            String name, // 환경 간 사업 식별에 쓰는 이름

            int sortOrder, // 화면 표시 순서

            boolean isActive // 사업 활성 여부
    ) {
    }

    public record Area(
            String code, // 환경 간 영역 식별에 쓰는 코드

            String name, // 영역 표시 이름

            int sortOrder, // 화면 표시 순서

            boolean isActive, // 영역 활성 여부

            boolean allowCrossAreaView // 담당자의 다른 영역 열람 허용 여부
    ) {
    }

    public record OrgUnit(
            String name, // 환경 간 조직 단위 식별에 쓰는 이름

            int sortOrder, // 화면 표시 순서

            boolean isActive, // 조직 단위 활성 여부

            boolean isClosed // 조직 폐쇄 여부
    ) {
    }

    public record Template(
            String businessName, // 템플릿 소속 사업 이름

            String areaCode, // 담당 영역 코드

            String templateKey, // 사업 내 템플릿 키

            String title, // 할 일 제목

            String phase, // 단계, 없으면 null

            ReferenceType referenceType, // 마감 계산 기준

            Integer defaultOffsetDays, // 기본 오프셋 일수, 없으면 null

            Integer longOffsetDays, // 장기 과정 오프셋 일수, 없으면 null

            Integer shortOffsetDays, // 단기 과정 오프셋 일수, 없으면 null

            String performer, // 수행 주체 표시, 없으면 null

            String systemName, // 관련 시스템 이름, 없으면 null

            String displayText, // 추가 표시 문구, 없으면 null

            boolean requiresReview, // 리더 확인 필요 여부

            int sortOrder, // 화면 표시 순서

            boolean isActive, // 템플릿 활성 여부

            List<String> tagNames, // 같은 사업의 연결 태그 이름

            List<String> documentTitles // 삭제되지 않은 연결 문서 제목
    ) {
    }
}
