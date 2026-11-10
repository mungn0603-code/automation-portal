package com.team1.portal.domain.course.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseImportRow.Disposition;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class CourseImportSnapshotServiceTest {
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final CourseImportSnapshotService service = new CourseImportSnapshotService(tasks, templates, holidays, areas);
    private final Business business = new Business("사업 1", 0, true);
    private final JsonMapper mapper = JsonMapper.builder().build();

    // 저장소의 계산 의존성만 대체하고 스냅샷 구성·직렬화는 실제 구현 사용
    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(business, "id", 1L);
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(anyLong())).thenReturn(List.of());
        when(tasks.findCurrentByCourseIds(anyCollection())).thenReturn(List.of());
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        when(areas.findAll()).thenReturn(List.of());
    }

    // 신규·그대로·오류 행을 모두 보존하며 대상 없는 행의 타 사업 ID를 새로 조회하지 않음
    @Test
    void keepsEveryTargetWithoutReadingUnchangedTasks() {
        var result = capture(List.of(row(2, null, null, Disposition.ADDED),
                row(3, 21L, 5L, Disposition.UNCHANGED), row(4, null, null, Disposition.ERROR)));
        assertEquals(3, result.schemaVersion());
        assertEquals(3, result.targets().size());
        assertEquals(5L, result.targets().get(1).version());
        assertNull(result.targets().get(2).courseId());
        verifyNoInteractions(tasks);
    }

    // 업무·참조 템플릿 버전과 활성 집합·휴일 변경이 비교 가능한 값에 반영
    @Test
    void detectsCalculationDependencyChanges() {
        var template = mock(TaskTemplate.class);
        when(template.getId()).thenReturn(7L);
        when(template.getVersion()).thenReturn(3L);
        when(template.getRevision()).thenReturn(4);
        when(template.isActive()).thenReturn(true);
        var task = mock(Task.class);
        var course = mock(Course.class);
        when(course.getId()).thenReturn(21L);
        when(task.getCourse()).thenReturn(course);
        when(task.getId()).thenReturn(10L);
        when(task.getVersion()).thenReturn(2L);
        when(task.getStatus()).thenReturn("TODO");
        when(task.getTemplate()).thenReturn(template);
        when(tasks.findCurrentByCourseIds(List.of(21L))).thenReturn(List.of(task));
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(template));
        var rows = List.of(row(2, 21L, 0L, Disposition.CHANGED));
        var before = capture(rows);
        when(task.getVersion()).thenReturn(3L);
        when(task.getStatus()).thenReturn("DONE");
        assertNotEquals(before, capture(rows));
        when(task.getVersion()).thenReturn(2L);
        when(task.getStatus()).thenReturn("TODO");
        when(template.isActive()).thenReturn(false);
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of());
        var inactive = capture(rows);
        assertTrue(inactive.activeTemplates().isEmpty());
        assertFalse(inactive.tasks().getFirst().template().active());
        assertNotEquals(before, inactive);
        when(holidays.findHolidayDates()).thenReturn(Set.of(LocalDate.of(2027, 1, 1)));
        assertNotEquals(inactive, capture(rows));
    }

    // 원래 헤더 순서는 유지하고 의존성 순서는 고정하며 JSON 재조회 후 동일성 유지
    @Test
    void roundTripsDeterministicallyAndDefensivelyCopies() {
        var first = new Area("first", "영역 1", 0, true, false);
        var second = new Area("second", "영역 2", 1, false, false);
        ReflectionTestUtils.setField(first, "id", 1L);
        ReflectionTestUtils.setField(second, "id", 2L);
        when(areas.findAll()).thenReturn(List.of(second, first));
        when(holidays.findHolidayDates()).thenReturn(Set.of(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 1, 1)));
        var headers = new ArrayList<>(List.of("external_key", "assignee_first"));
        var value = service.capture(business, headers, new CourseImportPreviewService.Preview(List.of(row(2, null, null, Disposition.ADDED)), List.of()));
        headers.clear();
        assertEquals(List.of("external_key", "assignee_first"), value.headers());
        assertEquals(List.of(1L, 2L), value.areas().stream().map(CourseImportSnapshotService.AreaState::id).toList());
        assertEquals(List.of("2027-01-01", "2027-03-01"), value.holidayDates());
        assertEquals(value, mapper.readValue(mapper.writeValueAsString(value), CourseImportSnapshotService.Snapshot.class));
        assertThrows(UnsupportedOperationException.class, () -> value.targets().clear());
        verifyNoInteractions(tasks);
    }

    // 10,000행도 DB 바인딩 한도를 피하도록 과정 ID를 정렬·중복 제거 후 나눠 조회
    @Test
    void batchesDistinctCourseIds() {
        var rows = new ArrayList<CourseImportPreviewService.RowPreview>();
        for (int index = 1; index <= 1001; index++) {
            rows.add(row(index + 1, (long) index, 0L, Disposition.CHANGED));
        }
        rows.add(row(1003, 1L, 0L, Disposition.CHANGED));
        capture(rows);
        verify(tasks, times(2)).findCurrentByCourseIds(anyCollection());
    }

    // 정보·조직·배정만 바뀌면 업무·템플릿·휴일 변경이 불필요한 적용 충돌을 만들지 않음
    @Test
    void ignoresTaskDependenciesForNonScheduleChanges() {
        var rows = new ArrayList<CourseImportPreviewService.RowPreview>();
        for (String field : List.of("name", "capacity", "org_unit", "assignee_area1")) {
            rows.add(new CourseImportPreviewService.RowPreview(rows.size() + 2, "C-" + field,
                    Disposition.CHANGED, (long) rows.size() + 1, 0L, null,
                    List.of(new CourseImportPreviewService.Change(field, "old", "new")), List.of(), List.of()));
        }
        var result = capture(rows);
        assertEquals(4, result.targets().size());
        assertTrue(result.tasks().isEmpty());
        assertTrue(result.activeTemplates().isEmpty());
        assertTrue(result.holidayDates().isEmpty());
        verifyNoInteractions(tasks, templates, holidays);
    }

    // 같은 헤더를 사용해 대상 행 목록을 스냅샷으로 변환
    private CourseImportSnapshotService.Snapshot capture(List<CourseImportPreviewService.RowPreview> rows) {
        return service.capture(business, List.of("external_key"), new CourseImportPreviewService.Preview(rows, List.of()));
    }

    // 스냅샷이 사용하지 않는 공개 행 상세 대신 비교 대상만 구성
    private static CourseImportPreviewService.RowPreview row(int number, Long id, Long version, Disposition disposition) {
        return new CourseImportPreviewService.RowPreview(number, "C-" + number, disposition,
                id, version, null, disposition == Disposition.CHANGED
                ? List.of(new CourseImportPreviewService.Change("end_date", "2027-03-31", "2027-04-01"))
                : List.of(), List.of(), List.of());
    }
}
