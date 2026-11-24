package com.team1.portal.domain.document.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.document.dto.DocumentSearchRequest;
import com.team1.portal.domain.document.dto.DocumentSearchResponse;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.nlp.client.NlpSearchClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.team1.portal.domain.nlp.service.NlpManagementValidator.invalid;

@Service
@RequiredArgsConstructor
public class DocumentSearchService {
    private final DocumentService documents;
    private final DocumentRepository repository;
    private final NlpSearchClient client;

    // 외부 호출 동안 DB 트랜잭션을 유지하지 않고 응답 직전에 공개 범위와 색인 세대를 다시 확인한다.
    public DocumentSearchResponse search(
            AuthResponse.UserInfo user, // 검색을 요청한 활성 사용자
            DocumentSearchRequest request // 사업, 검색어, 구절 범위
    ) {
        long businessId = documents.requireReadableBusiness(user, request.businessId());
        String query = request.query();
        if (query == null || query.isBlank() || query.codePointCount(0, query.length()) > 500) {
            throw invalid("query");
        }

        var before = repository.searchableGenerations(businessId);
        if (before.isEmpty()) {
            return new DocumentSearchResponse(List.of(), false, List.of());
        }

        var result = client.search(query, List.copyOf(before.keySet()), request.limit(), request.offset());
        var after = repository.searchableGenerations(businessId);
        var passages = result.results().stream()
                .filter(hit -> before.get(hit.documentId()).equals(after.get(hit.documentId())))
                .map(hit -> new DocumentSearchResponse.Passage(
                        hit.documentId(), hit.documentTitle(), hit.page(), hit.quote(), hit.score()
                ))
                .toList();
        var missing = result.notIndexedDocumentIds().stream()
                .filter(id -> before.get(id).equals(after.get(id)))
                .toList();
        return new DocumentSearchResponse(passages, result.hasMore(), missing);
    }
}
