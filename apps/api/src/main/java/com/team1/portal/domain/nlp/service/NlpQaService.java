package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class NlpQaService {
    private final NlpQaRepository repository;
    private final NlpKnowledgeStateRepository knowledge;

    // 실제 관리자에게 비활성을 포함한 Q&A 관리 목록을 제공한다.
    public NlpQaListResponse list(AuthResponse.UserInfo user, NlpPageQuery query) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        return repository.findAll(query);
    }

    // 전체 지식 판·Q&A·공개 사업을 하나의 DB 스냅샷에서 조회한다.
    public NlpQaDetailResponse detail(AuthResponse.UserInfo user, String qaId) {
        QuestionLogService.requireAdmin(user);
        long id;
        try {
            if (qaId == null || !qaId.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            id = Long.parseLong(qaId);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("qaId", "올바른 Q&A ID를 입력해 주세요.")));
        }
        return repository.findDetail(id, knowledge.find().revision())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
