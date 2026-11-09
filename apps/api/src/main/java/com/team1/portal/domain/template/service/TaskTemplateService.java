package com.team1.portal.domain.template.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskTemplateService {
    private final TaskTemplateRepository templates;
    private final BusinessRepository businesses;
    private final AreaRepository areas;

    // 관리자 등록과 참조·오프셋 검증을 한 트랜잭션으로 처리
    @Transactional
    public TemplateResponse create(
            AuthResponse.UserInfo user,
            CreateTemplateRequest request
    ) {
        requireAdmin(user);
        validateOffsets(request);

        long businessId = id(request.businessId(), "businessId");
        var business = businesses.findById(businessId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("businessId", "활성 사업을 선택해 주세요."));
        var area = areas.findById(id(request.areaId(), "areaId"))
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("areaId", "활성 영역을 선택해 주세요."));

        if (templates.existsByBusiness_IdAndTemplateKey(businessId, request.templateKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        try {
            return new TemplateResponse(
                    TemplateResponse.TemplateInfo.from(
                            templates.saveAndFlush(new TaskTemplate(business, area, request))
                    )
            );
        } catch (DataIntegrityViolationException exception) {
            // 사전 조회 뒤 동시 등록된 같은 키도 409로 반환
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "task_templates_business_id_template_key_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
    }

    // 활성 템플릿을 정렬한 뒤 페이지 응답으로 변환
    public TemplateResponse.TemplatePage list(
            AuthResponse.UserInfo user,
            String businessId,
            int page,
            int size
    ) {
        requireAdmin(user);

        if (page < 0) {
            throw invalid("page", "page는 0 이상이어야 합니다.");
        }

        if (size < 1 || size > 100) {
            throw invalid("size", "size는 1~100이어야 합니다.");
        }

        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }

        long parsedId = id(businessId, "businessId");

        if (!businesses.existsById(parsedId)) {
            throw invalid("businessId", "존재하는 사업을 선택해 주세요.");
        }

        var result = templates.findAllByBusiness_IdAndActiveTrue(
                parsedId,
                PageRequest.of(page, size, Sort.by("sortOrder", "id"))
        );

        return new TemplateResponse.TemplatePage(
                result.map(TemplateResponse.TemplateInfo::from).getContent(),
                page,
                size,
                result.getTotalElements(),
                result.getTotalPages()
        );
    }

    // 없는 상세 경로는 404로 반환
    public TemplateResponse detail(
            AuthResponse.UserInfo user,
            String templateId
    ) {
        requireAdmin(user);

        var template = templates.findByIdAndActiveTrue(id(templateId, "templateId"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        return new TemplateResponse(TemplateResponse.TemplateInfo.from(template));
    }

    // 로그인·계정 상태를 확인한 뒤 관리자 역할 검사
    private static void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }

        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }

        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }

        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 날짜 기준의 오프셋 조합과 상시 업무의 금지값 검사
    private static void validateOffsets(CreateTemplateRequest request) {
        if (request.referenceType() == ReferenceType.ALWAYS) {
            if (request.defaultOffsetDays() != null
                    || request.longOffsetDays() != null
                    || request.shortOffsetDays() != null) {
                throw invalid("referenceType", "상시 업무에는 오프셋을 지정할 수 없습니다.");
            }
            if (Boolean.TRUE.equals(request.requiresReview())) {
                throw invalid("requiresReview", "상시 업무는 확인 대상이 아닙니다.");
            }
        } else if (request.defaultOffsetDays() == null
                && (request.longOffsetDays() == null || request.shortOffsetDays() == null)) {
            throw invalid("defaultOffsetDays", "기본 오프셋 또는 장기·단기 오프셋을 모두 입력해 주세요.");
        }
    }

    // 문자열 ID를 양의 Long으로 변환하고 형식·범위 오류 처리
    private static long id(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 잘못 입력한 필드를 공통 검증 오류에 연결
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message))
        );
    }
}
