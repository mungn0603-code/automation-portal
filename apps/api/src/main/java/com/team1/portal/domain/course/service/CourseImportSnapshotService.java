package com.team1.portal.domain.course.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.entity.CourseImportRow.Disposition;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseImportSnapshotService {
    private final TaskRepository tasks;
    private final TaskTemplateRepository templates;
    private final HolidayRepository holidays;
    private final AreaRepository areas;

    // 행 입력은 별도 저장하고 적용 직전 대조할 대상·계산 의존성만 엔티티 없이 고정
    public Snapshot capture(
            Business business, // 미리보기에서 검증한 사업
            List<String> headers, // 생략 열과 명시적 빈 셀을 구분할 원래 헤더
            CourseImportPreviewService.Preview preview // 같은 사업의 대상 ID·버전과 행 판정
    ) {
        var targets = preview.rows().stream().map(row -> new Target(
                row.rowNumber(), row.courseId(), row.courseVersion(), row.disposition())).toList();
        var courseIds = preview.rows().stream().filter(row -> recalculatesSchedule(row.disposition(), row.changes()))
                .map(CourseImportPreviewService.RowPreview::courseId).filter(java.util.Objects::nonNull)
                .distinct().sorted().toList();
        var taskStates = new ArrayList<TaskState>();
        for (int offset = 0; offset < courseIds.size(); offset += 1000) {
            tasks.findCurrentByCourseIds(courseIds.subList(offset, Math.min(offset + 1000, courseIds.size())))
                    .forEach(task -> taskStates.add(new TaskState(
                            task.getCourse().getId(), task.getId(), task.getVersion(), task.getStatus(),
                            TemplateState.from(task.getTemplate()))));
        }
        // 저장소 반환 순서와 무관하게 ID 순으로 고정하고 JSONB 필드 순서에는 의존하지 않음
        taskStates.sort(Comparator.comparing(TaskState::courseId).thenComparing(TaskState::id));
        boolean calculatesTasks = !courseIds.isEmpty()
                || preview.rows().stream().anyMatch(row -> row.disposition() == Disposition.ADDED);
        var active = calculatesTasks
                ? templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(business.getId()).stream()
                        .map(TemplateState::from).sorted(Comparator.comparing(TemplateState::id)).toList()
                : List.<TemplateState>of();
        var areaStates = areas.findAll().stream().map(area -> new AreaState(
                        area.getId(), area.getCode(), area.isActive()))
                .sorted(Comparator.comparing(AreaState::id)).toList();
        return new Snapshot(3, business.getId(), business.getName(), headers, targets,
                taskStates, active, calculatesTasks
                        ? holidays.findHolidayDates().stream().sorted().map(Object::toString).toList() : List.of(),
                areaStates);
    }

    // 기존 업무의 계산 결과를 바꾸는 시작일·종료일 변경만 업무 상태 재검사 대상으로 판정
    public static boolean recalculatesSchedule(
            Disposition disposition, // 저장된 행 판정
            List<CourseImportPreviewService.Change> changes // 미리보기에서 확인한 변경 항목
    ) {
        return disposition == Disposition.CHANGED && changes.stream()
                .anyMatch(change -> change.field().equals("start_date") || change.field().equals("end_date"));
    }

    public record Snapshot(
            int schemaVersion, // 3: 일정 변경 대상에만 업무 의존성 보존, 이전 형식은 새 미리보기 필요
            Long businessId, // 선택 사업 ID
            String businessName, // CSV 사업명 대조 기준
            List<String> headers, // 원래 CSV 열 순서
            List<Target> targets, // UNCHANGED·오류 행을 포함한 모든 비교 대상
            List<TaskState> tasks, // 일정 변경 과정의 비대체 업무 ID·버전
            List<TemplateState> activeTemplates, // 신규·재계산에 사용할 활성 템플릿 집합
            List<String> holidayDates, // 마감 계산에 사용될 휴일, 날짜 오름차순
            List<AreaState> areas // 코드 해석과 활성 여부 대조 기준
    ) {
        // 저장 뒤 참조 변경이 섞이지 않도록 목록을 불변 복사
        public Snapshot {
            headers = List.copyOf(headers);
            targets = List.copyOf(targets);
            tasks = List.copyOf(tasks);
            activeTemplates = List.copyOf(activeTemplates);
            holidayDates = List.copyOf(holidayDates);
            areas = List.copyOf(areas);
        }
    }

    public record Target(
            int rowNumber, // 원래 CSV 레코드 번호
            Long courseId, // 신규·타 사업 행은 null
            Long version, // 기존 과정의 비교 시점 버전
            Disposition disposition // 저장할 행 판정
    ) {
    }

    public record TaskState(
            Long courseId, // 적용 대상 과정
            Long id, // 비대체 업무 ID
            long version, // 완료·취소·재계산 등의 갱신 감지
            String status, // 비교 당시 TODO·DONE·REVIEWED 상태
            TemplateState template // 업무가 참조하는 비활성 템플릿도 검사
    ) {
    }

    public record TemplateState(
            Long id, // 템플릿 ID
            long version, // 템플릿 변경 감지
            int revision, // 업무 계산 개정 번호
            boolean active // 활성 집합에서 빠지는 변경도 비교
    ) {
        // 현재 템플릿의 버전·개정 번호·활성 상태를 고정
        private static TemplateState from(TaskTemplate template) {
            return new TemplateState(template.getId(), template.getVersion(), template.getRevision(), template.isActive());
        }
    }

    public record AreaState(
            Long id, // 영역 ID
            String code, // CSV 헤더에 대응하는 코드
            boolean active // 신규 배정 가능 여부 검사
    ) {
    }
}
