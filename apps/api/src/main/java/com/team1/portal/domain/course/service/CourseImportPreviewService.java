package com.team1.portal.domain.course.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.entity.CourseImportRow.Disposition;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.team1.portal.domain.course.service.CourseImportRowValidator.Issue;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseImportPreviewService {
    private final CourseImportRowValidator validator;
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignees;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;
    private final UserRepository users;
    private final Clock clock;

    // 관리자 업로드 서비스가 전달할 파서 결과를 대조하며 과정·배정·미리보기 작업은 저장하지 않음
    public Preview preview(Business business, CourseImportCsvReader.ParsedCsv csv) {
        var values = validator.validate(csv, business.getName());
        var keys = csv.rows().stream().map(row -> row.values().get("external_key")).collect(Collectors.toSet());
        var existing = courses.findAllByExternalKeyIn(keys).stream()
                .collect(Collectors.toMap(Course::getExternalKey, Function.identity()));
        var targetIds = existing.values().stream()
                .filter(course -> course.getBusiness().getId().equals(business.getId()))
                .map(Course::getId).toList();
        var assignments = targetIds.isEmpty() ? List.<CourseAssignee>of()
                : assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(targetIds);
        var organizations = orgUnits.findAllByNameIn(csv.rows().stream()
                        .map(row -> row.values().get("org_unit")).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(OrgUnit::getName, Function.identity()));
        var activeAreas = areas.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                .collect(Collectors.toMap(Area::getCode, Function.identity()));
        var emails = csv.rows().stream().flatMap(row -> row.values().keySet().stream()
                        .filter(field -> field.startsWith("assignee_"))
                        .flatMap(field -> row.assigneeEmails(field.substring(9)).stream()))
                .collect(Collectors.toSet());
        var people = new HashMap<String, User>();
        var orderedEmails = emails.stream().sorted().toList();
        for (int offset = 0; offset < orderedEmails.size(); offset += 1000) {
            // 한 셀의 공동 담당 수를 임의로 제한하지 않고 DB 바인딩 한도를 피함
            users.findAllByEmailIn(orderedEmails.subList(offset, Math.min(offset + 1000, orderedEmails.size())))
                    .forEach(person -> people.put(person.getEmail(), person));
        }
        assignments.forEach(assignment -> people.putIfAbsent(assignment.getUser().getEmail(), assignment.getUser()));
        var context = new Context(existing, organizations, activeAreas, people,
                assignments.stream().collect(Collectors.groupingBy(value -> value.getCourse().getId())),
                LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))), new HashMap<>());
        var rows = values.stream().map(value -> row(business, value, context)).toList();
        var missing = courses.findAllByBusiness_IdAndDeletedAtIsNullOrderByIdAsc(business.getId()).stream()
                .filter(course -> !keys.contains(course.getExternalKey()))
                .map(course -> new MissingCourse(course.getId(), course.getExternalKey(), course.getName())).toList();
        return new Preview(rows, missing);
    }

    // 다른 사업 정보는 노출하지 않고 같은 사업의 기존 값과 정규화한 입력을 비교
    private RowPreview row(Business business, CourseImportRowValidator.Result value, Context context) {
        var source = value.source();
        var errors = new ArrayList<>(value.errors());
        var warnings = new ArrayList<>(value.warnings());
        var changes = new ArrayList<Change>();
        String key = source.values().get("external_key");
        Course old = context.existing().get(key);
        if (old != null && !old.getBusiness().getId().equals(business.getId())) {
            errors.add(new Issue("EXTERNAL_KEY_CONFLICT", "external_key", "사용할 수 없는 외부 키입니다."));
            return result(value, null, null, value.capacity(), Map.of(), changes, errors, warnings);
        }
        Integer capacity = !source.values().containsKey("capacity") && old != null
                ? old.getCapacity() : value.capacity();
        if (old != null && old.getDeletedAt() != null) {
            errors.add(new Issue("ARCHIVED_COURSE", "external_key", "보관된 과정은 다시 등록하거나 수정할 수 없습니다."));
        }
        if (old == null && !business.isActive()) {
            errors.add(new Issue("INVALID_BUSINESS", "business", "이 사업은 비활성 상태입니다. 새 과정을 등록할 수 없습니다."));
        }
        OrgUnit org = context.organizations().get(source.values().get("org_unit"));
        boolean moved = old != null && org != null && !old.getOrgUnit().getId().equals(org.getId());
        if (org == null) {
            if (!source.values().get("org_unit").isEmpty()) {
                errors.add(new Issue("UNKNOWN_ORG_UNIT", "org_unit", "등록된 조직을 입력해 주세요."));
            }
        } else if (old == null || moved) {
            if (org.isClosed()) {
                errors.add(new Issue("INVALID_ORG_UNIT", "org_unit", "이 조직은 폐쇄된 상태입니다."));
            } else if (!org.isActive()) {
                errors.add(new Issue("INVALID_ORG_UNIT", "org_unit", "이 조직은 비활성 상태입니다."));
            }
        }
        var before = new TreeMap<String, List<User>>();
        for (var assignment : old == null ? List.<CourseAssignee>of()
                : context.assignments().getOrDefault(old.getId(), List.of())) {
            before.computeIfAbsent(assignment.getArea().getCode(), ignored -> new ArrayList<>())
                    .add(assignment.getUser());
        }
        var after = new TreeMap<>(before);
        for (String field : source.values().keySet()) {
            if (!field.startsWith("assignee_")) {
                continue;
            }
            String code = field.substring(9);
            if (!context.activeAreas().containsKey(code)) {
                errors.add(new Issue("INVALID_AREA", field, "현재 활성 영역이 아닙니다. 새 파일 미리보기가 필요합니다."));
                continue;
            }
            var supplied = source.assigneeEmails(code);
            var unknown = supplied.stream().filter(email -> !context.people().containsKey(email)).toList();
            if (!unknown.isEmpty()) {
                warnings.add(new Issue("UNKNOWN_ASSIGNEE", field,
                        "등록되지 않아 배정에서 제외됩니다: " + String.join(", ", unknown)));
            }
            after.put(code, supplied.stream().map(context.people()::get).filter(Objects::nonNull).toList());
        }
        for (var entry : after.entrySet()) {
            String code = entry.getKey();
            if (!moved && !source.values().containsKey("assignee_" + code)) {
                continue; // 생략된 열은 기존 배정을 유지하며 조직 이동일 때만 목적지 조건을 다시 검사
            }
            if (org != null && !eligible(org, code, entry.getValue(), before.getOrDefault(code, List.of()),
                    moved, context)) {
                boolean omittedInactiveArea = moved && !source.values().containsKey("assignee_" + code)
                        && !context.activeAreas().containsKey(code);
                errors.add(new Issue("INVALID_ASSIGNEE",
                        omittedInactiveArea ? "org_unit" : "assignee_" + code,
                        omittedInactiveArea
                                ? "조직 이동 시 유지되는 기존 배정의 영역(" + code + ")이 비활성 상태입니다. "
                                        + "기존 배정을 해제한 뒤 다시 미리보기해 주세요."
                                : "해당 조직·영역의 활성 담당자만 새로 배정할 수 있습니다."));
            }
        }
        if (old != null) {
            change(changes, "name", old.getName(), source.values().get("name"));
            if (value.startDate() != null) {
                change(changes, "start_date", old.getStartDate().toString(), value.startDate().toString());
            }
            if (value.endDate() != null) {
                change(changes, "end_date", old.getEndDate().toString(), value.endDate().toString());
            }
            if (value.lengthType() != null) {
                change(changes, "length_type", old.getLengthType().name(), value.lengthType().name());
            }
            if (value.errors().stream().noneMatch(issue -> issue.field().equals("capacity"))) {
                change(changes, "capacity", old.getCapacity(), capacity);
            }
            if (org != null) {
                change(changes, "org_unit", old.getOrgUnit().getName(), org.getName());
            }
            after.forEach((code, people) -> change(changes, "assignee_" + code,
                    emails(before.getOrDefault(code, List.of())), emails(people)));
            if (old.getEndDate().isBefore(context.today()) && !changes.isEmpty()) {
                errors.add(new Issue("ENDED_COURSE", "external_key", "종료된 과정은 변경 없는 재입력만 가능합니다."));
            }
        }
        var normalizedAssignments = new LinkedHashMap<String, List<Long>>();
        after.forEach((code, people) -> normalizedAssignments.put(code,
                people.stream().map(User::getId).distinct().sorted().toList()));
        return result(value, old, org, capacity, normalizedAssignments, changes, errors, warnings);
    }

    // 같은 조직·영역의 후보 조회를 재사용하며 기존 비활성 배정 유지 예외는 조직 이동에 적용하지 않음
    private boolean eligible(
            OrgUnit org, // 반영할 과정 조직
            String code, // 배정 영역 코드
            List<User> after, // 이메일을 해석한 반영 대상
            List<User> before, // 해당 영역의 기존 배정
            boolean moved, // 조직 이동이면 기존 배정도 신규 후보와 동일하게 검사
            Context context // 파일 단위 참조와 후보 조회 캐시
    ) {
        if (after.isEmpty()) {
            return true;
        }
        Area area = context.activeAreas().get(code);
        if (area == null) {
            return false;
        }
        String cacheKey = org.getId() + ":" + area.getId();
        var eligibleIds = context.eligibleIds().computeIfAbsent(cacheKey, ignored -> {
            var ids = context.people().values().stream().map(User::getId).distinct().toList();
            var eligible = new java.util.HashSet<Long>();
            for (int offset = 0; offset < ids.size(); offset += 1000) {
                users.findEligibleAssignees(ids.subList(offset, Math.min(offset + 1000, ids.size())),
                                org.getId(), area.getId(), UserStatus.ACTIVE, UserRoleType.ASSIGNEE)
                        .forEach(person -> eligible.add(person.getId()));
            }
            return eligible;
        });
        var oldIds = before.stream().map(User::getId).collect(Collectors.toSet());
        return after.stream().allMatch(person -> eligibleIds.contains(person.getId())
                || (!moved && person.getStatus() == UserStatus.INACTIVE && oldIds.contains(person.getId())));
    }

    // 비교와 판정에 사용한 값·대상 버전·오류·경고를 엔티티 참조 없이 반환
    private static RowPreview result(
            CourseImportRowValidator.Result value, // 값 검증 결과와 원래 입력
            Course old, // 같은 사업의 기존 과정, 신규·타 사업이면 null
            OrgUnit org, // 해석한 목적지 조직, 실패하면 null
            Integer capacity, // 열 생략 시 기존 값 유지까지 반영한 정원
            Map<String, List<Long>> assignments, // 생략 열 유지까지 반영한 영역별 사용자 ID
            List<Change> changes, // 기존 과정에서 달라지는 값
            List<Issue> errors, // 값·참조·상태 오류
            List<Issue> warnings // 적용 전 확인할 경고
    ) {
        var source = value.source();
        var input = new Input(source, value.startDate(), value.endDate(), capacity,
                value.lengthType(), org == null ? null : org.getId(), assignments);
        var disposition = !errors.isEmpty() ? Disposition.ERROR : old == null ? Disposition.ADDED
                : changes.isEmpty() ? Disposition.UNCHANGED : Disposition.CHANGED;
        return new RowPreview(source.rowNumber(), source.values().get("external_key"), disposition,
                old == null ? null : old.getId(), old == null ? null : old.getVersion(), input,
                List.copyOf(changes), List.copyOf(errors), warnings.stream().map(issue -> new Warning(
                        source.rowNumber() + ":" + issue.field() + ":" + issue.code(),
                        issue.code(), issue.field(), issue.message())).toList());
    }

    // 실제로 다른 정규화 값만 변경 목록에 추가
    private static void change(List<Change> changes, String field, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            changes.add(new Change(field, before, after));
        }
    }

    // 공동 담당의 순서와 중복을 제거해 배정 집합으로 비교
    private static List<String> emails(List<User> people) {
        return people.stream().map(User::getEmail).distinct().sorted().toList();
    }

    private record Context(
            Map<String, Course> existing,
            Map<String, OrgUnit> organizations,
            Map<String, Area> activeAreas,
            Map<String, User> people,
            Map<Long, List<CourseAssignee>> assignments,
            LocalDate today,
            Map<String, Set<Long>> eligibleIds
    ) {
    }

    public record Preview(
            List<RowPreview> rows, // CSV 원래 순서의 행별 판정
            List<MissingCourse> missingCourses // 같은 사업에서 파일에 없는 미보관 과정, ID 순서
    ) {
    }

    public record RowPreview(
            int rowNumber, // 헤더를 1로 하는 원래 레코드 번호
            String externalKey, // 공백을 정리한 입력 외부 키
            Disposition disposition, // 추가·변경·변경 없음·오류 중 하나
            Long courseId, // 같은 사업의 기존 과정 ID, 신규·타 사업이면 null
            Long courseVersion, // 미리보기 비교 시점 버전, 기존 과정이 없으면 null
            Input normalizedInput, // 적용 계획에 사용할 입력과 해석 결과
            List<Change> changes, // 실제로 달라지는 정규화 값
            List<Issue> errors, // 적용을 막는 모든 행 오류
            List<Warning> warnings // 별도 확인이 필요한 경고
    ) {
    }

    public record Input(
            CourseImportCsvReader.Row source, // 생략 열·원래 셀 값 보존
            LocalDate startDate, // 올바른 시작일, 값 오류이면 null
            LocalDate endDate, // 올바른 종료일, 값 오류이면 null
            Integer capacity, // 생략된 기존 정원 유지 또는 명시적 제거 결과
            LengthType lengthType, // 날짜 기준 계산값, 날짜 오류이면 null
            Long orgUnitId, // 목적지 조직 ID, 미해결이면 null
            Map<String, List<Long>> assignments // 영역 코드별 반영할 사용자 ID, 빈 목록은 배정 해제
    ) {
        // 배정 목록과 영역별 결과를 외부 변경으로부터 보존
        public Input {
            var copy = new LinkedHashMap<String, List<Long>>();
            assignments.forEach((code, ids) -> copy.put(code, List.copyOf(ids)));
            assignments = java.util.Collections.unmodifiableMap(copy);
        }
    }

    @Schema(name = "CourseImportPreviewChange")
    public record Change(
            String field, // CSV 헤더명
            Object before, // 변경 전 문자열·숫자·배열·null
            Object after // 변경 후 문자열·숫자·배열·null
    ) {
    }

    public record Warning(
            String key, // 작업 안에서 유일한 경고 확인 키
            String code, // 경고 종류
            String field, // CSV 헤더명
            String message // 제외 이메일 등 사용자 안내
    ) {
    }

    public record MissingCourse(
            Long id, // 같은 사업의 과정 ID
            String externalKey, // 파일에서 누락된 외부 키
            String name // 과정 이름
    ) {
    }
}
