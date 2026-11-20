package com.team1.portal.domain.settingstransfer.service;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.repository.QuestionRetentionRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.repository.SettingsExportRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SettingsExportService {
    private static final int SCHEMA_VERSION = 1;

    private final TaskReadPolicy policy;
    private final BusinessRepository businesses;
    private final AreaRepository areas;
    private final OrgUnitRepository orgUnits;
    private final SettingsExportRepository exports;
    private final QuestionRetentionRepository retention;

    // 실제 관리자에게 같은 시점의 설정을 내보낸다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SettingsExport export(UserInfo user, String kind) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }

        Object data = switch (kind) {
            case "lists" -> lists();
            case "templates" -> exports.findTemplates();
            case "settings" -> new SettingsExport.Values(retention.find(false).retentionDays());
            case "intents" -> exports.findIntents();
            case "qa" -> exports.findQa();
            default -> throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        };
        return new SettingsExport(SCHEMA_VERSION, kind, data);
    }

    // 비활성과 폐쇄 상태를 포함해 목록 자체의 설정을 보존한다.
    private SettingsExport.Lists lists() {
        return new SettingsExport.Lists(
                businesses.findAllByOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new SettingsExport.Business(value.getName(), value.getSortOrder(), value.isActive()))
                        .toList(),
                areas.findAllByOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new SettingsExport.Area(
                                value.getCode(), value.getName(), value.getSortOrder(),
                                value.isActive(), value.isAllowCrossAreaView()
                        ))
                        .toList(),
                orgUnits.findAllByOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new SettingsExport.OrgUnit(
                                value.getName(), value.getSortOrder(), value.isActive(), value.isClosed()
                        ))
                        .toList()
        );
    }
}
