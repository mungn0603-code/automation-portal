package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NlpIntentService {
    private final NlpIntentRepository repository;

    // 실제 관리자에게 비활성을 포함한 전체 의도 관리 목록을 제공한다.
    public NlpIntentListResponse list(AuthResponse.UserInfo user, NlpPageQuery query) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        return repository.findAll(query);
    }

    // 관리자 권한·ID·페이지를 검사한 뒤 선택한 의도의 예시를 조회한다.
    public NlpIntentExamplesResponse examples(
            AuthResponse.UserInfo user,
            String intentId,
            NlpPageQuery query
    ) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        long id;
        try {
            if (intentId == null || !intentId.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            id = Long.parseLong(intentId);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("intentId", "올바른 의도 ID를 입력해 주세요.")));
        }
        return repository.findExamples(id, query)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
