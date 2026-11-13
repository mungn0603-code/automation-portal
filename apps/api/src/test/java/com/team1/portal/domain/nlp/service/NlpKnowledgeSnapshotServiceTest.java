package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpKnowledgeSnapshotServiceTest {
    private final NlpKnowledgeStateRepository state = mock(NlpKnowledgeStateRepository.class);
    private final NlpKnowledgeRepository repository = mock(NlpKnowledgeRepository.class);
    private final NlpKnowledgeSnapshotService service = new NlpKnowledgeSnapshotService(state, repository);

    // 같은 판의 전체 목록을 그대로 보존하고 읽기 중 판을 증가시키지 않는다.
    @Test
    void preservesCompleteSnapshotWithoutAdvancingRevision() {
        var snapshot = snapshot(List.of(intent("QA", "")), List.of(example()), List.of(qa("")));
        when(state.find()).thenReturn(new NlpKnowledgeRevisionResponse(12, Instant.EPOCH));
        when(repository.findSnapshot(12)).thenReturn(snapshot);

        assertSame(snapshot, service.snapshot());
        var order = inOrder(state, repository);
        order.verify(state).find();
        order.verify(repository).findSnapshot(12);
        verifyNoMoreInteractions(state, repository);
    }

    // 분류 불가능·Q&A 연결 불가·지정 사업 누락 원본은 부분 전송 대신 실패시킨다.
    @ParameterizedTest
    @MethodSource("invalidSnapshots")
    void rejectsUnusableKnowledge(NlpKnowledgeRequest snapshot) {
        when(state.find()).thenReturn(new NlpKnowledgeRevisionResponse(12, Instant.EPOCH));
        when(repository.findSnapshot(12)).thenReturn(snapshot);

        assertThrows(NlpKnowledgeSnapshotService.InvalidKnowledgeException.class, service::snapshot);
    }

    // Q&A가 없을 때는 화면 의도와 예시만으로도 전체 교체할 수 있다.
    @Test
    void allowsScreenOnlyKnowledge() {
        var snapshot = snapshot(List.of(intent("SCREEN", "")), List.of(example()), List.of());
        when(state.find()).thenReturn(new NlpKnowledgeRevisionResponse(12, Instant.EPOCH));
        when(repository.findSnapshot(12)).thenReturn(snapshot);

        assertSame(snapshot, service.snapshot());
    }

    // NLP 계약과 공개 범위를 만족하지 못하는 서로 다른 입력을 준비한다.
    private static Stream<NlpKnowledgeRequest> invalidSnapshots() {
        return Stream.of(
                snapshot(List.of(), List.of(), List.of()),
                snapshot(List.of(intent("SCREEN", "")), List.of(), List.of()),
                snapshot(List.of(intent("SCREEN", "")), List.of(example()), List.of(qa(""))),
                snapshot(List.of(intent("QA", null)), List.of(example()), List.of(qa(""))),
                snapshot(List.of(intent("QA", "")), List.of(example()), List.of(qa(null)))
        );
    }

    // 전송 가능 여부를 검사할 전체 목록을 구성한다.
    private static NlpKnowledgeRequest snapshot(
            List<NlpKnowledgeRequest.Intent> intents,
            List<NlpKnowledgeRequest.Example> examples,
            List<NlpKnowledgeRequest.Qa> qa
    ) {
        return new NlpKnowledgeRequest(12, intents, examples, qa);
    }

    // 대상 종류와 공개 범위를 달리한 대표 의도를 만든다.
    private static NlpKnowledgeRequest.Intent intent(String type, String business) {
        return new NlpKnowledgeRequest.Intent("test", "시험", business, type,
                "QA".equals(type) ? "QA-01" : "/tasks");
    }

    // 대표 의도에 연결된 예시를 만든다.
    private static NlpKnowledgeRequest.Example example() {
        return new NlpKnowledgeRequest.Example("test", "시험 질문");
    }

    // 공개 범위가 다른 대표 Q&A를 만든다.
    private static NlpKnowledgeRequest.Qa qa(String business) {
        return new NlpKnowledgeRequest.Qa("QA-01", business, "질문", "답변", "", null);
    }
}
