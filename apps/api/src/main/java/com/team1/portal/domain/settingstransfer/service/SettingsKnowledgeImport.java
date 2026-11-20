package com.team1.portal.domain.settingstransfer.service;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.nlp.service.NlpIntentService;
import com.team1.portal.domain.nlp.service.NlpQaService;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.repository.SettingsReferenceRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse.FieldError;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
class SettingsKnowledgeImport {
    private final BusinessRepository businesses;
    private final SettingsReferenceRepository references;
    private final NlpKnowledgeStateRepository knowledge;
    private final NlpQaRepository qaRepository;
    private final NlpQaService qa;
    private final NlpIntentService intents;

    // 이관 항목을 대상 환경의 참조로 바꿔 기존 지식 저장 흐름에 전달한다.
    void apply(UserInfo user, String kind, List<?> rows) {
        for (int index = 0; index < rows.size(); index++) {
            String path = "data[" + index + "]";
            long revision = knowledge.lockRevision();
            if ("qa".equals(kind)) {
                applyQa(user, revision, SettingsExport.Qa.class.cast(rows.get(index)), path);
            } else {
                applyIntent(user, revision, SettingsExport.Intent.class.cast(rows.get(index)), path);
            }
        }
    }

    // Q&A 공개 사업과 출처를 현재 식별자로 연결한다.
    private void applyQa(UserInfo user, long revision, SettingsExport.Qa row, String path) {
        qa.importEntry(user, new NlpQaSaveRequest(
                revision, row.qaKey(), row.question(), row.answer(), row.businessScope(),
                businessIds(row.businessNames(), path), documentId(row.sourceDocument(), path + ".sourceDocument"),
                row.sourcePage(), row.isActive()
        ));
    }

    // 의도의 대상 Q&A·문서를 현재 식별자로 연결하고 예시 순서를 전달한다.
    private void applyIntent(UserInfo user, long revision, SettingsExport.Intent row, String path) {
        String qaId = row.qaKey() == null ? null : qaRepository.findIdByKey(row.qaKey())
                .orElseThrow(() -> missing(path + ".qaKey", "대상 환경에 연결할 Q&A가 없습니다."));
        intents.importIntent(user, new NlpIntentCreateRequest(
                revision, row.intentKey(), row.name(), row.businessScope(), businessIds(row.businessNames(), path),
                row.targetType(), qaId, documentId(row.document(), path + ".document"), row.screenPath(),
                row.isActive(), row.exampleQuestions()
        ));
    }

    // 현재 환경에서 공개 사업 이름에 해당하는 ID를 읽는다.
    private List<String> businessIds(List<String> names, String path) {
        return names.stream().map(name -> businesses.findByName(name)
                .orElseThrow(() -> missing(path + ".businessNames", "대상 환경에 지정한 사업이 없습니다."))
                .getId().toString()).toList();
    }

    // 미삭제 문서 제목으로 현재 ID를 찾되 삭제된 원본은 새 문서에 연결하지 않는다.
    private String documentId(SettingsExport.DocumentReference ref, String path) {
        if (ref == null) {
            return null;
        }
        if (ref.isDeleted()) {
            throw missing(path, "삭제되지 않은 원본 문서 참조가 필요합니다.");
        }
        return references.findDocumentId(ref.title(), null)
                .orElseThrow(() -> missing(path, "대상 환경에 연결할 문서가 없습니다."));
    }

    // 적용 직전에 없어진 참조의 파일 위치를 반환한다.
    private BusinessException missing(String path, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new FieldError(path, message)));
    }
}
