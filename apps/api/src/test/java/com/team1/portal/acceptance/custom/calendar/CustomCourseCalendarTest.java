package com.team1.portal.acceptance.custom.calendar;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.ShiftReason;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomCourseCalendarTest extends TaskContractPersistenceSupport {

    // T005: 같은 저장값은 JVM 기본 UTC/KST에서 날짜가 같고 처리 시각도 같은 Instant로 응답
    // 모든 날짜·시각을 KST로 처리 (서버가 UTC여도 마감일이 하루 밀리지 않음) - 마감일이 기준일 + 오프셋과 일치
    @Test
    @ResourceLock("java.util.TimeZone.default")
    void T005_httpDatesAndStoredInstantAreStableAcrossServerTimeZones() throws Exception {
        var instant = Instant.parse("2027-04-01T15:30:00Z");
        when(clock.instant()).thenReturn(instant);
        postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        var originalZone = TimeZone.getDefault();
        try {
            for (String zone : List.of("UTC", "Asia/Seoul")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                var result = mvc.perform(get("/api/tasks/" + id()).session(session(first)))
                        .andExpect(status().isOk()).andReturn();
                var response = mapper.readTree(result.getResponse().getContentAsString()).get("task");
                assertEquals("2026-12-24", response.get("dueDate").asString());
                assertEquals(instant, Instant.parse(response.get("completedAt").asString()));
                assertEquals(LocalDate.of(2027, 4, 2), Instant.parse(response.get("completedAt").asString())
                        .atZone(ZoneId.of("Asia/Seoul")).toLocalDate());
            }
        } finally {
            TimeZone.setDefault(originalZone);
        }
        entityManager.clear();
        assertEquals(instant, logs().getFirst().getCreatedAt());
    }

    // T040: 실제 과정 등록 HTTP 요청이 마지막 월 업무와 4/7 마감을 DB에 저장
    // 2027-01-31 ~ 2027-03-31 과정, "월 주기 종료일 + 7일" 템플릿 - 마지막 주기 할 일 생성, 마감 2027-04-07
    @Test
    void T040_courseApiPersistsLastMonthlyTaskAfterCourseEnd() throws Exception {
        assertMonthlyCourseCreated(7, LocalDate.of(2027, 4, 7), Set.of());
    }

    // T041: 실제 과정 등록 HTTP 요청이 종료일 뒤 토요일 마감을 4/2로 보정해 저장
    // 마지막 주기 마감이 종료일 뒤 주말에 걸림 - 생성하고 전 영업일로 당김
    @Test
    void T041_courseApiPersistsShiftedLastMonthlyDeadline() throws Exception {
        assertMonthlyCourseCreated(3, LocalDate.of(2027, 4, 2), Set.of(ShiftReason.WEEKEND));
    }

    // 전용 사업에 월·시작일·종료일 템플릿을 함께 등록해 실제 생성과 저장을 대조
    private void assertMonthlyCourseCreated(
            int offset, // 월 주기 종료일에 더할 달력일
            LocalDate dueDate, // 공통 세트에 따른 기대 최종 마감
            Set<ShiftReason> reasons // DB에 보존돼야 하는 보정 사유
    ) throws Exception {
        var business = persist(new Business("월 등록 " + UUID.randomUUID(), 0, true));
        var template = persist(new TaskTemplate(business, entityManager.find(Area.class, ownArea.getId()),
                new CreateTemplateRequest(business.getId().toString(), ownArea.getId().toString(),
                        UUID.randomUUID().toString(), "월 업무", null, ReferenceType.MONTH_END,
                        offset, null, null, null, null, null, true, 0, List.of(), List.of())));
        for (var type : List.of(ReferenceType.COURSE_START, ReferenceType.COURSE_END)) {
            persist(new TaskTemplate(business, entityManager.find(Area.class, ownArea.getId()),
                    new CreateTemplateRequest(business.getId().toString(), ownArea.getId().toString(),
                            UUID.randomUUID().toString(), "단일 업무", null, type,
                            0, null, null, null, null, null, false, 0, List.of(), List.of())));
        }
        entityManager.flush();
        var request = new CreateCourseRequest(business.getId().toString(), UUID.randomUUID().toString(),
                ownOrg.getId().toString(), "월 등록", LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), null, List.of());
        var result = mvc.perform(post("/api/admin/courses").session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isCreated()).andReturn();
        var response = mapper.readTree(result.getResponse().getContentAsString());
        assertEquals(4, response.get("generatedTaskCount").intValue());
        Long courseId = Long.valueOf(response.get("course").get("id").asString());
        entityManager.clear();
        var allTasks = entityManager.createQuery(
                        "select t from Task t where t.course.id = :courseId order by t.periodStart", Task.class)
                .setParameter("courseId", courseId).getResultList();
        assertEquals(4, allTasks.size());
        var stored = allTasks.stream().filter(value -> value.getTemplate().getId().equals(template.getId())).toList();
        assertEquals(2, stored.size());
        assertEquals(LocalDate.of(2027, 1, 31), stored.getFirst().getPeriodStart());
        assertEquals(LocalDate.of(2027, 2, 28), stored.getFirst().getPeriodEnd());
        assertEquals(1, stored.getFirst().getOccurrenceNo());
        assertEquals(LocalDate.of(2027, 3, 1), stored.getLast().getPeriodStart());
        assertEquals(2, stored.getLast().getOccurrenceNo());
        for (var generated : allTasks) {
            assertEquals("TODO", generated.getStatus());
            assertEquals(1, generated.getTemplateRevision());
            assertEquals(0L, generated.getTemplateVersion());
            if (generated.getReferenceTypeSnapshot() != ReferenceType.MONTH_END) {
                assertEquals(0, generated.getOccurrenceNo());
                assertNull(generated.getPeriodStart());
                assertNull(generated.getPeriodEnd());
            }
        }
        assertEquals(LocalDate.of(2027, 3, 31), stored.getLast().getPeriodEnd());
        assertEquals(LocalDate.of(2027, 3, 31).plusDays(offset), stored.getLast().getRawDueDate());
        assertEquals(dueDate, stored.getLast().getDueDate());
        assertEquals(reasons, stored.getLast().getDeadlineAdjustment().shiftReasons());
    }
}
