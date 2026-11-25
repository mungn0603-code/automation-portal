package com.team1.portal.domain.document.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.document.dto.DocumentSearchRequest;
import com.team1.portal.domain.document.dto.DocumentSearchResponse;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.nlp.client.NlpSearchClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class DocumentSearchServiceTest {
    private final DocumentService documents = mock(DocumentService.class);
    private final DocumentRepository repository = mock(DocumentRepository.class);
    private final NlpSearchClient client = mock(NlpSearchClient.class);
    private final DocumentSearchService service = new DocumentSearchService(documents, repository, client);
    private final AuthResponse.UserInfo user = mock(AuthResponse.UserInfo.class);

    // 검색 가능한 문서가 없으면 NLP를 호출하지 않고 빈 페이지를 반환한다.
    @Test
    void skipsNlpWhenNoDocumentsCanBeSearched() {
        when(documents.requireReadableBusiness(user, "1")).thenReturn(1L);
        when(repository.searchableGenerations(1L)).thenReturn(Map.of());

        assertEquals(new DocumentSearchResponse(List.of(), false, List.of()),
                service.search(user, new DocumentSearchRequest("1", "정산", null, null)));
        verifyNoInteractions(client);
    }

    // NLP 호출 중 색인 세대가 바뀌거나 공개 범위에서 빠진 문서는 응답에서 제외한다.
    @Test
    void filtersChangedAndInvisibleDocumentsWithoutChangingPagination() {
        when(documents.requireReadableBusiness(user, "1")).thenReturn(1L);
        var before = Map.of("12", 1L, "13", 1L, "14", 1L, "15", 1L);
        when(repository.searchableGenerations(1L))
                .thenReturn(before)
                .thenReturn(Map.of("12", 2L, "13", 1L, "15", 1L));
        when(client.search("정산", List.copyOf(before.keySet()), 3, 6)).thenReturn(new NlpSearchClient.SearchResult(
                List.of(new NlpSearchClient.SearchHit("12", "이전 문서", 1, "이전 구절", 0.9),
                        new NlpSearchClient.SearchHit("13", "정산 안내", 3, "현재 구절", 0.8)),
                true, List.of("14", "15")
        ));

        assertEquals(new DocumentSearchResponse(
                        List.of(new DocumentSearchResponse.Passage("13", "정산 안내", 3, "현재 구절", 0.8)),
                        true, List.of("15")),
                service.search(user, new DocumentSearchRequest("1", "정산", 3, 6)));
    }
}
