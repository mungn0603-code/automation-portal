package com.team1.portal.domain.settingstransfer.dto;

import com.team1.portal.domain.template.entity.ReferenceType;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

public record SettingsExport(
        int schemaVersion, // 파일 구조의 버전

        String kind, // 파일에 담긴 설정 종류

        Object data // 종류별 설정 데이터
) {
    public record Lists(
            @NotNull
            @Valid
            List<@NotNull Business> businesses, // 사업 목록

            @NotNull
            @Valid
            List<@NotNull Area> areas, // 영역 목록

            @NotNull
            @Valid
            List<@NotNull OrgUnit> orgUnits // 조직 단위 목록
    ) {
    }

    public record Business(
            @NotBlank
            @Size(max = 100)
            String name, // 환경 간 사업 식별에 쓰는 이름

            @PositiveOrZero
            int sortOrder, // 화면 표시 순서

            boolean isActive // 사업 활성 여부
    ) {
    }

    public record Area(
            @NotBlank
            @Size(max = 50)
            String code, // 환경 간 영역 식별에 쓰는 코드

            @NotBlank
            @Size(max = 100)
            String name, // 영역 표시 이름

            @PositiveOrZero
            int sortOrder, // 화면 표시 순서

            boolean isActive, // 영역 활성 여부

            boolean allowCrossAreaView // 담당자의 다른 영역 열람 허용 여부
    ) {
    }

    public record OrgUnit(
            @NotBlank
            @Size(max = 100)
            String name, // 환경 간 조직 단위 식별에 쓰는 이름

            @PositiveOrZero
            int sortOrder, // 화면 표시 순서

            boolean isActive, // 조직 단위 활성 여부

            boolean isClosed // 조직 폐쇄 여부
    ) {
    }

    public record Template(
            @NotBlank
            @Size(max = 100)
            String businessName, // 템플릿 소속 사업 이름

            @NotBlank
            @Size(max = 50)
            String areaCode, // 담당 영역 코드

            @NotBlank
            @Size(max = 100)
            String templateKey, // 사업 내 템플릿 키

            @NotBlank
            @Size(max = 255)
            String title, // 할 일 제목

            @Size(max = 50)
            String phase, // 단계, 없으면 null

            @NotNull
            ReferenceType referenceType, // 마감 계산 기준

            Integer defaultOffsetDays, // 기본 오프셋 일수, 없으면 null

            Integer longOffsetDays, // 장기 과정 오프셋 일수, 없으면 null

            Integer shortOffsetDays, // 단기 과정 오프셋 일수, 없으면 null

            String performer, // 수행 주체 표시, 없으면 null

            String systemName, // 관련 시스템 이름, 없으면 null

            String displayText, // 추가 표시 문구, 없으면 null

            boolean requiresReview, // 리더 확인 필요 여부

            @PositiveOrZero
            int sortOrder, // 화면 표시 순서

            boolean isActive, // 템플릿 활성 여부

            @NotNull
            @Size(max = 100)
            List<@NotBlank @Size(max = 50) String> tagNames, // 같은 사업의 연결 태그 이름

            @NotNull
            @Size(max = 100)
            List<@NotBlank @Size(max = 255) String> documentTitles // 삭제되지 않은 연결 문서 제목
    ) {
    }

    public record Values(
            @Positive
            Integer questionRetentionDays // 질문 기록 보관 일수, null이면 자동 삭제 안 함
    ) {
    }

    public record Intent(
            @NotBlank
            @Size(max = 100)
            String intentKey, // 환경 간 의도 식별 키

            @NotBlank
            @Size(max = 255)
            String name, // 의도 이름

            @NotNull
            @Pattern(regexp = "ALL|SELECTED")
            String businessScope, // 전체 또는 선택 사업 공개

            @NotNull
            List<@NotBlank @Size(max = 100) String> businessNames, // 선택 공개 사업 이름, 전체 공개면 빈 배열

            @NotNull
            @Pattern(regexp = "QA|DOC|SCREEN")
            String targetType, // 답변 대상 유형 QA·DOC·SCREEN

            String qaKey, // QA 대상 키, 다른 유형이면 null

            @Valid
            DocumentReference document, // DOC 대상 문서, 다른 유형이면 null

            String screenPath, // SCREEN 대상 경로, 다른 유형이면 null

            boolean isActive, // 의도 활성 여부

            @NotNull
            List<@NotBlank @Size(max = 500) String> exampleQuestions // 등록 순서의 예시 질문
    ) {
    }

    public record Qa(
            @NotBlank
            @Size(max = 100)
            String qaKey, // 환경 간 Q&A 식별 키

            @NotBlank
            String question, // 등록된 대표 질문

            @NotBlank
            String answer, // 등록된 답변

            @NotNull
            @Pattern(regexp = "ALL|SELECTED")
            String businessScope, // 전체 또는 선택 사업 공개

            @NotNull
            List<@NotBlank @Size(max = 100) String> businessNames, // 선택 공개 사업 이름, 전체 공개면 빈 배열

            @Valid
            DocumentReference sourceDocument, // 출처 문서, 없으면 null

            @Positive
            Integer sourcePage, // 출처 페이지, 없으면 null

            boolean isActive // Q&A 활성 여부
    ) {
    }

    public record DocumentReference(
            @NotBlank
            @Size(max = 255)
            String title, // 환경 간 참조를 찾을 문서 제목

            boolean isDeleted // 내보내는 환경에서 참조한 원본의 삭제 여부
    ) {
    }
}
