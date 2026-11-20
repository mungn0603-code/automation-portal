package com.team1.portal.domain.settingstransfer.service;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.business.dto.CreateBusinessRequest;
import com.team1.portal.domain.business.dto.UpdateBusinessRequest;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.business.service.BusinessManagementService;
import com.team1.portal.domain.nlp.dto.QuestionRetentionRequest;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import com.team1.portal.domain.organization.dto.CreateAreaRequest;
import com.team1.portal.domain.organization.dto.CreateOrgUnitRequest;
import com.team1.portal.domain.organization.dto.UpdateAreaRequest;
import com.team1.portal.domain.organization.dto.UpdateOrgUnitRequest;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.organization.service.AreaManagementService;
import com.team1.portal.domain.organization.service.OrgUnitManagementService;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.dto.SettingsImportApplied;
import com.team1.portal.domain.settingstransfer.repository.SettingsReferenceRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse.FieldError;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@Service
@RequiredArgsConstructor
public class SettingsImportApplyService {
    private final SettingsImportPreviewService preview;
    private final BusinessRepository businessRepository;
    private final AreaRepository areaRepository;
    private final OrgUnitRepository orgUnitRepository;
    private final BusinessManagementService businesses;
    private final AreaManagementService areas;
    private final OrgUnitManagementService orgUnits;
    private final QuestionRetentionService retention;
    private final SettingsReferenceRepository references;
    private final TaskTemplateService templates;

    // 재검증 뒤 파일 전체를 같은 트랜잭션에서 적용한다.
    @Transactional
    public SettingsImportApplied apply(UserInfo user, String kind, MultipartFile file) {
        preview.requireAdmin(user);
        if (kind == null || !List.of("lists", "settings", "templates").contains(kind)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new FieldError("kind", "현재 목록·템플릿·설정값 파일만 적용할 수 있습니다.")));
        }

        var prepared = preview.prepare(kind, file);
        if (prepared.data() instanceof SettingsExport.Lists lists) {
            applyLists(user, lists);
        } else if (prepared.data() instanceof SettingsExport.Values values) {
            var current = retention.get(user);
            retention.update(user, new QuestionRetentionRequest(current.version(), values.questionRetentionDays()));
        } else if (prepared.data() instanceof List<?> rows) {
            for (int index = 0; index < rows.size(); index++) {
                applyTemplate(user, SettingsExport.Template.class.cast(rows.get(index)), "data[" + index + "]");
            }
        }
        return new SettingsImportApplied(kind, prepared.itemCount());
    }

    // 환경별 참조를 현재 ID로 바꿔 템플릿 등록·재계산 흐름에 연결한다.
    private void applyTemplate(UserInfo user, SettingsExport.Template row, String path) {
        var business = businessRepository.findByName(row.businessName())
                .orElseThrow(() -> missing(path + ".businessName", "대상 환경에 사업이 없습니다."));
        var area = areaRepository.findByCode(row.areaCode())
                .orElseThrow(() -> missing(path + ".areaCode", "대상 환경에 영역이 없습니다."));
        var tags = row.tagNames().stream()
                .map(name -> references.findTagId(row.businessName(), name)
                        .orElseThrow(() -> missing(path + ".tagNames", "대상 사업에 연결 태그가 없습니다.")))
                .toList();
        var documents = row.documentTitles().stream()
                .map(title -> references.findDocumentId(title, row.businessName())
                        .orElseThrow(() -> missing(path + ".documentTitles", "대상 사업에 공개된 연결 문서가 없습니다.")))
                .toList();
        var request = new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), row.templateKey(), row.title(), row.phase(),
                row.referenceType(), row.defaultOffsetDays(), row.longOffsetDays(), row.shortOffsetDays(),
                row.performer(), row.systemName(), row.displayText(), row.requiresReview(), row.sortOrder(),
                tags, documents
        );
        templates.importTemplate(user, request, row.isActive());
    }

    // 적용 시점에 없어진 참조의 파일 위치를 반환한다.
    private BusinessException missing(String path, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new FieldError(path, message)));
    }

    // 목록 파일의 순서대로 항목을 찾아 추가하거나 변경한다.
    private void applyLists(UserInfo user, SettingsExport.Lists lists) {
        lists.businesses().forEach(row -> applyBusiness(user, row));
        lists.areas().forEach(row -> applyArea(user, row));
        lists.orgUnits().forEach(row -> applyOrgUnit(user, row));
    }

    // 사업의 기존 ID와 연결은 유지하고 표시 상태만 반영한다.
    private void applyBusiness(UserInfo user, SettingsExport.Business row) {
        businessRepository.findByName(row.name()).ifPresentOrElse(
                current -> businesses.update(user, current.getId().toString(), new UpdateBusinessRequest(
                        current.getVersion(), row.name(), row.sortOrder(), row.isActive()
                )),
                () -> businesses.create(user, new CreateBusinessRequest(row.name(), row.sortOrder(), row.isActive()))
        );
    }

    // 영역 코드를 유지하며 표시 정보와 다른 영역 열람 설정을 반영한다.
    private void applyArea(UserInfo user, SettingsExport.Area row) {
        areaRepository.findByCode(row.code()).ifPresentOrElse(
                current -> areas.update(user, current.getId().toString(), new UpdateAreaRequest(
                        current.getVersion(), row.name(), row.sortOrder(), row.isActive(), row.allowCrossAreaView()
                )),
                () -> areas.createWithCode(user, row.code(), new CreateAreaRequest(
                        row.name(), row.sortOrder(), row.isActive(), row.allowCrossAreaView()
                ))
        );
    }

    // 조직의 설정과 폐쇄 상태를 반영하고 소속·과정 연결을 유지한다.
    private void applyOrgUnit(UserInfo user, SettingsExport.OrgUnit row) {
        orgUnitRepository.findByName(row.name()).ifPresentOrElse(
                current -> orgUnits.updateWithClosure(user, current.getId().toString(), new UpdateOrgUnitRequest(
                        current.getVersion(), row.name(), row.sortOrder(), row.isActive()
                ), row.isClosed()),
                () -> orgUnits.createWithClosure(user, new CreateOrgUnitRequest(
                        row.name(), row.sortOrder(), row.isActive()
                ), row.isClosed())
        );
    }
}
