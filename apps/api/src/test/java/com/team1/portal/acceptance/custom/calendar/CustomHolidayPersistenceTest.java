package com.team1.portal.acceptance.custom.calendar;

import com.team1.portal.domain.calendar.HolidayPersistenceSupport;
import com.team1.portal.domain.calendar.dto.CreateHolidayRequest;
import com.team1.portal.domain.calendar.dto.HolidayQuery;
import com.team1.portal.domain.calendar.dto.HolidayResponse.Recalculation;
import com.team1.portal.domain.calendar.dto.UpdateHolidayRequest;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import com.team1.portal.domain.calendar.service.ShiftDetail;
import com.team1.portal.domain.calendar.service.ShiftReason;
import com.team1.portal.domain.task.entity.Task;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.YearMonth;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CustomHolidayPersistenceTest extends HolidayPersistenceSupport {
    // 회사 휴무일을 수동으로 추가한 날이 계산일 - 공휴일과 같게 전 영업일로 당김, 사유에 회사 휴무일 표시
    // 백엔드는 공통 HOLIDAY 사유와 별도 휴일 목록의 MANUAL 출처·이름을 제공한다.
    @Test
    void T003_manualHolidayMovesDeadlineAndRetainsSource() {
        var task = persistTask(course, "TODO");
        var saved = holidays.create(admin, new CreateHolidayRequest(RAW_DATE, "회사 휴무일"));

        assertThat(saved.recalculation()).isEqualTo(new Recalculation(1, 1));
        var stored = reload(task);
        assertThat(stored.getRawDueDate()).isEqualTo(RAW_DATE);
        assertThat(stored.getDueDate()).isEqualTo(RAW_DATE.minusDays(1));
        assertThat(stored.getDeadlineAdjustment().shiftDetails())
                .containsExactly(new ShiftDetail(RAW_DATE, Set.of(ShiftReason.HOLIDAY)));
        assertThat(holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items())
                .containsExactly(saved.holiday());
        assertThat(saved.holiday().source()).isEqualTo(HolidaySource.MANUAL);
        assertThat(saved.holiday().name()).isEqualTo("회사 휴무일");

        long id = Long.parseLong(saved.holiday().id());
        var updated = holidays.update(admin, id,
                new UpdateHolidayRequest(saved.holiday().version(), null, "변경한 휴무명"));
        assertThat(updated.holiday().version()).isEqualTo(saved.holiday().version() + 1);
        assertThat(updated.recalculation()).isEqualTo(Recalculation.NONE);

        var deleted = holidays.delete(admin, id, updated.holiday().version());
        assertThat(deleted.recalculation()).isEqualTo(new Recalculation(1, 1));
        assertThat(reload(task).getDueDate()).isEqualTo(RAW_DATE);
    }

    // 마감이 정해진 뒤 그날이 공휴일로 새로 추가됨 - 미완료 할 일의 마감 자동 재계산, 완료 건 유지
    @Test
    void T004_syncedHolidayMovesOnlyOpenTasksInNonArchivedCourses() {
        var todo = persistTask(course, "TODO");
        var done = persistTask(course, "DONE");
        done.complete();
        var reviewed = persistTask(course, "REVIEWED");
        reviewed.complete();
        reviewed.review();
        var archivedCourse = persistCourse("archive-" + UUID.randomUUID());
        var archivedTodo = persistTask(archivedCourse, "ARCHIVED_TODO");
        archivedCourse.archive(Instant.parse("2096-12-01T00:00:00Z"));
        em.flush();
        long doneVersion = done.getVersion();
        long reviewedVersion = reviewed.getVersion();
        long archivedVersion = archivedTodo.getVersion();

        sync.replaceMonth(YearMonth.from(RAW_DATE), Map.of(RAW_DATE, "신규 공휴일"));
        var storedTodo = reload(todo);

        assertThat(storedTodo.getDueDate()).isEqualTo(RAW_DATE.minusDays(1));
        assertThat(storedTodo.getRawDueDate()).isEqualTo(RAW_DATE);
        assertThat(storedTodo.getTemplateRevision()).isEqualTo(todo.getTemplateRevision());
        assertThat(em.find(Task.class, done.getId())).satisfies(stored -> {
            assertThat(stored.getStatus()).isEqualTo("DONE");
            assertThat(stored.getDeadlineAdjustment()).isEqualTo(done.getDeadlineAdjustment());
            assertThat(stored.getVersion()).isEqualTo(doneVersion);
        });
        assertThat(em.find(Task.class, reviewed.getId())).satisfies(stored -> {
            assertThat(stored.getStatus()).isEqualTo("REVIEWED");
            assertThat(stored.getDeadlineAdjustment()).isEqualTo(reviewed.getDeadlineAdjustment());
            assertThat(stored.getVersion()).isEqualTo(reviewedVersion);
        });
        assertThat(em.find(Task.class, archivedTodo.getId())).satisfies(stored -> {
            assertThat(stored.getStatus()).isEqualTo("TODO");
            assertThat(stored.getDueDate()).isEqualTo(RAW_DATE);
            assertThat(stored.getVersion()).isEqualTo(archivedVersion);
        });
    }
}
