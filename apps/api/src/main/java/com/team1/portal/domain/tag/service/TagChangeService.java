package com.team1.portal.domain.tag.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.tag.dto.TagResponse;
import com.team1.portal.domain.tag.dto.UpdateTagRequest;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TagChangeService {
    private final TagRepository tags;
    private final TemplateManagementLock changes;
    private final CourseRepository courses;
    private final TaskTemplateRepository templates;
    private final TaskRecalculationService recalculation;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 템플릿 변경과 같은 잠금 순서로 태그·미완료 업무·완료 불일치·감사를 함께 변경한다.
    @Transactional
    public TagResponse.Updated update(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String tagId, // 소속 사업을 바꿀 수 없는 태그
            UpdateTagRequest request // 조회 버전과 변경할 이름·상태
    ) {
        requireAdmin(user);
        if (request.getName() == null && request.getIsActive() == null) {
            throw invalid("version", "변경할 필드를 하나 이상 지정해 주세요.");
        }
        long id = parseId(tagId);
        changes.forChange();
        long businessId = tags.findBusinessId(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var templateIds = request.getName() == null ? List.<Long>of() : tags.linkedTemplateIds(id);
        var targets = templateIds.isEmpty() ? List.<Course>of()
                : courses.findAllLockedByBusinessId(businessId);
        var linked = new ArrayList<TaskTemplate>();
        for (long templateId : templateIds) {
            linked.add(templates.findLockedById(templateId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT)));
        }
        var tag = tags.findLocked(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (tag.getVersion() != request.getVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = info(tag);
        String name = request.getName() == null ? tag.getName() : request.getName();
        boolean active = request.getIsActive() == null ? tag.isActive() : request.getIsActive();
        boolean renamed = !tag.getName().equals(name);
        var result = new TaskRecalculationService.Result(0, 0, 0, 0, 0, 0);
        if (tag.changeSettings(name, active)) {
            try {
                if (renamed) {
                    linked.forEach(TaskTemplate::recordTagRename);
                }
                tags.flush();
                if (renamed) {
                    for (var course : targets) {
                        for (var template : linked) {
                            result = result.plus(recalculation.recalculateTemplate(course.getId(), template));
                        }
                    }
                }
                var after = response(tag, result);
                audits.saveAndFlush(new AuditLog(
                        users.getReferenceById(Long.parseLong(user.id())), "UPDATE", "TAG", id,
                        mapper.writeValueAsString(before), mapper.writeValueAsString(after), clock.instant()
                ));
            } catch (DataIntegrityViolationException exception) {
                for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                    if (cause instanceof ConstraintViolationException violation
                            && "tags_business_id_name_key".equals(violation.getConstraintName())) {
                        throw new BusinessException(ErrorCode.CONFLICT);
                    }
                }
                throw exception;
            }
        }
        return response(tag, result);
    }

    // 응답은 서비스 결과 타입 대신 기존 API 반영 건수 형식으로 구성한다.
    private TagResponse.Updated response(TemplateTag tag, TaskRecalculationService.Result result) {
        return new TagResponse.Updated(info(tag), new TemplateResponse.Recalculation(
                result.updatedTaskCount(), result.deadlineChangedTaskCount(), result.createdTaskCount(),
                result.supersededTaskCount(), result.preservedCompletedTaskCount(), result.mismatchCount()
        ));
    }

    // 엔티티 참조 없이 현재 태그 상태와 버전을 복사한다.
    private TagResponse.TagInfo info(TemplateTag tag) {
        return new TagResponse.TagInfo(tag.getId().toString(), tag.getBusiness().getId().toString(),
                tag.getName(), tag.isActive(), tag.getVersion());
    }

    // 실제 활성 관리자만 이름·선택 상태를 변경할 수 있다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 경로 ID의 형식·Long 범위를 공통 필드 오류로 반환한다.
    private long parseId(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("tagId", "올바른 태그 ID를 입력해 주세요.");
        }
    }

    // 입력 오류에 해당 요청 필드를 유지한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
