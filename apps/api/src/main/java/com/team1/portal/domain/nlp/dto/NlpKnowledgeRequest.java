package com.team1.portal.domain.nlp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record NlpKnowledgeRequest(
        long revision, // 전체 원본 지식 판 번호

        List<Intent> intents, // 활성 의도 전체

        List<Example> examples, // 전송 의도에 연결된 예시 전체

        List<Qa> qa // 활성 Q&A 전체. 없으면 빈 목록
) {
    // 전송 중 호출자가 원본 목록을 변경하지 못하도록 복사한다.
    public NlpKnowledgeRequest {
        intents = List.copyOf(intents);
        examples = List.copyOf(examples);
        qa = List.copyOf(qa);
    }

    public record Intent(
            @JsonProperty("intent_key")
            String intentKey, // 의도 고유 키

            String name, // 표시 이름

            String business, // 전체 공통은 빈 문자열, 지정 사업명은 세미콜론으로 연결

            @JsonProperty("target_type")
            String targetType, // QA·DOC·SCREEN

            String target // Q&A 키·문서 제목·화면 경로
    ) {
    }

    public record Example(
            @JsonProperty("intent_key")
            String intentKey, // 연결 의도 키

            String example // 예시 질문
    ) {
    }

    public record Qa(
            @JsonProperty("qa_key")
            String qaKey, // Q&A 고유 키

            String business, // 전체 공통은 빈 문자열, 지정 사업명은 세미콜론으로 연결

            String question, // 대표 질문

            String answer, // 등록 답변

            @JsonProperty("source_doc")
            String sourceDoc, // 출처 문서 제목. 없으면 빈 문자열

            @JsonProperty("source_page")
            Integer sourcePage // 출처 쪽수. 없으면 null
    ) {
    }
}
