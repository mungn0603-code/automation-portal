package com.team1.portal.domain.template.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskTemplateService {
    private final TaskTemplateRepository templates;
    private final BusinessRepository businesses;
    private final AreaRepository areas;

    private final CourseRepository courses;
    private final TaskRecalculationService recalculation;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final Validator validator;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final TemplateManagementLock templateChanges;
    private final DocumentRepository documents;
    private final TagRepository tags;

    // 관리자 등록과 참조·오프셋 검증을 한 트랜잭션으로 처리
    @Transactional
    public TemplateResponse create(
            AuthResponse.UserInfo user,
            CreateTemplateRequest request
    ) {
        requireAdmin(user);
        return create(request, true, false);
    }

    // 이관은 원본 상태로 새 템플릿을 만들거나 기존 수정 흐름을 사용한다.
    @Transactional
    public void importTemplate(AuthResponse.UserInfo user, CreateTemplateRequest request, boolean active) {
        requireAdmin(user);
        templateChanges.forChange();
        long businessId = id(request.businessId(), "businessId");
        var existing = templates.findByBusiness_IdAndTemplateKey(businessId, request.templateKey());
        if (existing.isEmpty()) {
            create(request, active, true);
            return;
        }
        var current = existing.get();
        update(user, current.getId().toString(),
                UpdateTemplateRequest.replacement(current.getVersion(), request, active), true);
    }

    // 등록과 이관의 공통 유효성 검사 및 충돌 처리를 수행한다.
    private TemplateResponse create(CreateTemplateRequest request, boolean active, boolean importing) {
        validate(request);
        request.validateOffsets();
        if (!importing) {
            templateChanges.forChange();
        }

        long businessId = id(request.businessId(), "businessId");
        var business = businesses.findById(businessId)
                .filter(value -> importing || value.isActive())
                .orElseThrow(() -> invalid("businessId", "활성 사업을 선택해 주세요."));
        var area = areas.findById(id(request.areaId(), "areaId"))
                .filter(value -> importing || value.isActive())
                .orElseThrow(() -> invalid("areaId", "활성 영역을 선택해 주세요."));

        validateDocuments(businessId, request.documentIds(), Set.of(), importing);
        var linkedTags = validateTags(businessId, request.tagIds(), Set.of(), importing);
        if (templates.existsByBusiness_IdAndTemplateKey(businessId, request.templateKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        try {
            return new TemplateResponse(
                    TemplateResponse.TemplateInfo.from(
                            templates.saveAndFlush(new TaskTemplate(business, area, request, linkedTags, active))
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

    // 관리자 변경·기존 업무 반영·감사를 하나의 트랜잭션으로 저장
    @Transactional
    public TemplateResponse.Updated update(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String templateId, // 활성·비활성 변경 대상
            UpdateTemplateRequest request // 조회 버전과 선택 변경값
    ) {
        requireAdmin(user);
        return update(user, templateId, request, false);
    }

    // 기존 템플릿의 변경과 업무 재계산을 하나로 적용한다.
    private TemplateResponse.Updated update(
            AuthResponse.UserInfo user, String templateId, UpdateTemplateRequest request, boolean importing
    ) {
        validate(request);
        long parsedId = id(templateId, "templateId");
        if (!importing) {
            templateChanges.forChange();
        }
        long businessId = templates.findBusinessId(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var targets = courses.findAllLockedByBusinessId(businessId);
        var template = templates.findLockedById(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (template.getVersion() != request.getVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (!request.hasChanges()) {
            throw invalid("version", "변경할 필드를 하나 이상 지정해 주세요.");
        }
        var merged = request.merge(template);
        validate(merged);
        merged.validateOffsets();
        var area = template.getArea();
        if (!area.getId().toString().equals(merged.areaId())) {
            area = areas.findById(id(merged.areaId(), "areaId"))
                    .filter(value -> importing || value.isActive())
                    .orElseThrow(() -> invalid("areaId", "활성 영역을 선택해 주세요."));
        }
        validateDocuments(businessId, merged.documentIds(), template.getDocumentIds(), importing);
        var linkedTags = validateTags(businessId, merged.tagIds(),
                template.getTags().stream().map(TemplateTag::getId).collect(java.util.stream.Collectors.toSet()), importing);
        var before = TemplateResponse.TemplateInfo.from(template);
        var result = new TaskRecalculationService.Result(0, 0, 0, 0, 0, 0);
        if (template.changeSettings(area, merged, request.activeOrCurrent(template), linkedTags)) {
            var actor = users.findById(id(user.id(), "userId"))
                    .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
            templates.flush();
            for (var course : targets) {
                result = result.plus(recalculation.recalculateTemplate(course.getId(), template));
            }
            var after = new Change(TemplateResponse.TemplateInfo.from(template), result, UserRoleType.ADMIN);
            audits.saveAndFlush(new AuditLog(
                    actor, "TEMPLATE_UPDATE", "TEMPLATE", template.getId(),
                    mapper.writeValueAsString(before), mapper.writeValueAsString(after),
                    clock.instant().truncatedTo(ChronoUnit.MICROS)
            ));
        }
        return new TemplateResponse.Updated(
                TemplateResponse.TemplateInfo.from(template),
                new TemplateResponse.Recalculation(
                        result.updatedTaskCount(),
                        result.deadlineChangedTaskCount(),
                        result.createdTaskCount(),
                        result.supersededTaskCount(),
                        result.preservedCompletedTaskCount(),
                        result.mismatchCount()
                )
        );
    }

    // 중복·범위 오류를 거부하고 템플릿과 같은 사업의 태그만 연결한다.
    private List<TemplateTag> validateTags(
            long businessId, List<String> requested, Set<Long> existing, boolean importing
    ) {
        var ids = requested.stream().map(value -> id(value, "tagIds")).sorted().toList();
        if (ids.stream().distinct().count() != ids.size()) {
            throw invalid("tagIds", "태그 ID를 중복 지정할 수 없습니다.");
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        var selected = tags.findForBusiness(businessId, ids);
        if (selected.size() != ids.size()
                || (!importing && selected.stream().anyMatch(tag -> !tag.isActive() && !existing.contains(tag.getId())))) {
            throw invalid("tagIds", "같은 사업의 활성 태그를 선택해 주세요.");
        }
        return selected;
    }

    // 기존 연결은 유지할 수 있지만 새 연결은 중복 없이 현재 사업에 공개된 미삭제 문서만 허용한다.
    private void validateDocuments(
            long businessId, List<String> requested, Set<Long> existing, boolean importing
    ) {
        if (requested == null) {
            return;
        }
        var ids = requested.stream().map(value -> id(value, "documentIds")).toList();
        if (ids.stream().distinct().count() != ids.size()) {
            throw invalid("documentIds", "문서 ID를 중복 지정할 수 없습니다.");
        }
        var added = ids.stream().filter(value -> !existing.contains(value)).sorted().toList();
        if (!added.isEmpty()) {
            var visible = importing ? documents.visibleTitles(businessId, added, true, false)
                    : documents.visibleTitles(businessId, added, true);
            if (visible.size() != added.size()) {
                throw invalid("documentIds", "선택 사업에 공개된 미삭제 문서를 선택해 주세요.");
            }
        }
    }

    // 수정값과 현재 값을 합친 객체도 등록과 같은 필드 제약으로 검사
    private void validate(Object request) {
        var errors = validator.validate(request).stream()
                .map(value -> new ErrorResponse.FieldError(value.getPropertyPath().toString(), value.getMessage()))
                .sorted(java.util.Comparator.comparing(ErrorResponse.FieldError::field))
                .toList();
        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, errors);
        }
    }

    private record Change(
            TemplateResponse.TemplateInfo template, // 변경 후 설정과 버전

            TaskRecalculationService.Result recalculation, // 전체 대상 과정의 반영 건수

            UserRoleType actorRole // 실제 변경 역할
    ) {
    }

    // 상태별 템플릿을 정렬한 뒤 페이지 응답으로 변환
    public TemplateResponse.TemplatePage list(
            AuthResponse.UserInfo user,
            String businessId,
            String state, // active·inactive·all, 기본 active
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

        if (state == null || !List.of("active", "inactive", "all").contains(state)) {
            throw invalid("state", "active·inactive·all 중 하나를 선택해 주세요.");
        }

        long parsedId = id(businessId, "businessId");

        if (!businesses.existsById(parsedId)) {
            throw invalid("businessId", "존재하는 사업을 선택해 주세요.");
        }

        var pageable = PageRequest.of(page, size, Sort.by("sortOrder", "id"));
        var result = switch (state) {
            case "active" -> templates.findAllByBusiness_IdAndActiveTrue(parsedId, pageable);
            case "inactive" -> templates.findAllByBusiness_IdAndActiveFalse(parsedId, pageable);
            default -> templates.findAllByBusiness_Id(parsedId, pageable);
        };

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

        var template = templates.findById(id(templateId, "templateId"))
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
