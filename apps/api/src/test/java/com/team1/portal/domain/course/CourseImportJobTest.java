package com.team1.portal.domain.course;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CourseImportJobTest {

    private static final Instant CREATED_AT = Instant.parse("2026-11-09T01:00:00Z");
    private static final Instant APPLIED_AT = CREATED_AT.plusSeconds(30);
    private final User creator = new User("creator@example.com", "업로드 관리자", UserStatus.ACTIVE, null);
    private final User operator = new User("operator@example.com", "적용 관리자", UserStatus.ACTIVE, null);

    // 경고의 누락·추가·중복을 거부하고 순서가 다른 전체 확인만 허용
    @Test
    void applicationRequiresExactlyThePreviewWarnings() {
        var job = preview(List.of("warning-1", "warning-2"));
        for (var warnings : List.of(List.<String>of(), List.of("warning-1"),
                List.of("warning-1", "unknown"), List.of("warning-1", "warning-1"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> job.apply(0, warnings, operator, APPLIED_AT, "{}"));
            assertEquals(CourseImportJob.Status.PREVIEW, job.getStatus());
            assertNull(job.getAppliedBy());
            assertNull(job.getResult());
        }

        job.apply(0, List.of("warning-2", "warning-1"), operator, APPLIED_AT, "{\"addedCount\":1}");

        assertTrue(job.matchesApplication(0, List.of("warning-2", "warning-1")));
        assertFalse(job.matchesApplication(1, List.of("warning-1", "warning-2")));
        assertFalse(job.matchesApplication(0, List.of("warning-1", "warning-1")));
        assertEquals(operator, job.getAppliedBy());
        assertEquals(APPLIED_AT, job.getAppliedAt());
        assertEquals(creator, job.getCreatedBy());
        assertEquals(CREATED_AT, job.getCreatedAt());
    }

    // 적용 결과가 확정되면 재적용·취소로 원래 결과나 처리자를 바꾸지 못함
    @Test
    void appliedPreviewKeepsOriginalResultAndCannotBeCancelled() {
        var job = preview(List.of());
        job.apply(0, List.of(), operator, APPLIED_AT, "{\"addedCount\":1}");

        assertThrows(IllegalStateException.class,
                () -> job.apply(0, List.of(), creator, APPLIED_AT.plusSeconds(1), "{}"));
        assertThrows(IllegalStateException.class,
                () -> job.cancel(0, creator, APPLIED_AT.plusSeconds(1)));
        assertEquals(CourseImportJob.Status.APPLIED, job.getStatus());
        assertEquals("{\"addedCount\":1}", job.getResult());
        assertEquals(operator, job.getAppliedBy());
        assertNull(job.getCancelledAt());
    }

    // 취소한 작업은 적용·재취소를 거부하고 취소자와 시각만 보존
    @Test
    void cancelledPreviewCannotBeApplied() {
        var job = preview(List.of());
        job.cancel(0, operator, APPLIED_AT);

        assertThrows(IllegalStateException.class,
                () -> job.apply(0, List.of(), creator, APPLIED_AT, "{}"));
        assertThrows(IllegalStateException.class,
                () -> job.cancel(0, creator, APPLIED_AT));
        assertFalse(job.matchesApplication(0, List.of()));
        assertEquals(CourseImportJob.Status.CANCELLED, job.getStatus());
        assertEquals(operator, job.getCancelledBy());
        assertEquals(APPLIED_AT, job.getCancelledAt());
        assertNull(job.getResult());
        assertNull(job.getAppliedBy());
    }

    // 오래된 작업 version이나 잘못된 처리 정보로는 상태를 일부만 갱신하지 않음
    @Test
    void invalidTransitionLeavesPreviewIntact() {
        var job = preview(List.of());
        assertThrows(IllegalStateException.class, () -> job.cancel(1, operator, APPLIED_AT));
        assertThrows(IllegalStateException.class,
                () -> job.apply(1, List.of(), operator, APPLIED_AT, "{}"));
        assertThrows(NullPointerException.class,
                () -> job.apply(0, List.of(), null, APPLIED_AT, "{}"));
        assertThrows(NullPointerException.class, () -> job.cancel(0, operator, null));
        assertEquals(CourseImportJob.Status.PREVIEW, job.getStatus());
        assertNull(job.getAppliedAt());
        assertNull(job.getCancelledBy());
    }

    // 호출자가 원본·반환 경고 목록을 바꿔 미리보기와 재전송 기준을 훼손하지 못함
    @Test
    void warningSnapshotsAreImmutable() {
        var warnings = new ArrayList<>(List.of("warning-1"));
        var job = preview(warnings);
        warnings.clear();

        assertThrows(UnsupportedOperationException.class, () -> job.getRequiredWarningKeys().clear());
        job.apply(0, List.of("warning-1"), operator, APPLIED_AT, "{}");
        assertThrows(UnsupportedOperationException.class, () -> job.getConfirmedWarningKeys().clear());
        assertTrue(job.matchesApplication(0, List.of("warning-1")));
    }

    // 운영체제별 업로드 경로를 보관하지 않고 빈 파일명·중복 경고도 거부
    @Test
    void previewStoresOnlyDisplayFileName() {
        assertEquals("courses.csv", preview("C:\\fakepath\\courses.csv", List.of()).getFileName());
        assertEquals("courses.csv", preview("../../courses.csv", List.of()).getFileName());
        for (String name : List.of("", "   ", "/tmp/", "..", "a".repeat(256), "bad\0.csv")) {
            assertThrows(IllegalArgumentException.class, () -> preview(name, List.of()));
        }
        assertThrows(IllegalArgumentException.class, () -> preview(List.of("same", "same")));
    }

    // 상태 전이 시험용 미리보기를 경고 목록과 함께 준비
    private CourseImportJob preview(List<String> warnings) {
        return preview("courses.csv", warnings);
    }

    // 파일명 정규화와 변경 불가 JSON 스냅샷을 갖는 전용 작업 생성
    private CourseImportJob preview(String fileName, List<String> warnings) {
        return new CourseImportJob(
                new Business("가져오기 시험", 0, true), creator, fileName,
                "{\"totalRowCount\":1}", "{\"courseVersions\":{}}", "[]", warnings, CREATED_AT
        );
    }
}
