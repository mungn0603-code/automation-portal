package com.team1.portal.domain.course;

import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CourseHistoryResponse;
import com.team1.portal.domain.course.dto.CourseScheduleResponse;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.user.dto.AssigneeCandidateResponse;
import io.swagger.v3.core.converter.ModelConverters;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CourseOpenApiSchemaTest {
    // 서로 다른 과정 응답을 함께 등록해도 정보·권한·수정 결과 스키마가 덮어써지지 않음
    @Test
    void keepsCourseResponseSchemasDistinct() {
        var converter = ModelConverters.getInstance();
        var schemas = new java.util.HashMap<>(converter.readAll(CourseResponse.class));
        schemas.putAll(converter.readAll(CourseScheduleResponse.Updated.class));
        schemas.putAll(converter.readAll(CourseAssignmentResponse.Updated.class));
        schemas.putAll(converter.readAll(CourseHistoryResponse.class));

        assertTrue(schemas.get("CourseDetailInfo").getProperties().containsKey("capacity"));
        assertTrue(schemas.get("CourseDetailInfo").getProperties().containsKey("orgUnitName"));
        assertTrue(schemas.get("CourseAssignmentInfo").getProperties().containsKey("orgUnitName"));
        assertTrue(schemas.get("AreaAssignees").getProperties().containsKey("areaName"));
        assertTrue(schemas.get("CourseAssigneeInfo").getProperties().containsKey("email"));
        assertTrue(schemas.get("CourseScheduleCourseInfo").getProperties().containsKey("startDate"));
        assertFalse(schemas.get("CourseAssignmentInfo").getProperties().containsKey("startDate"));
        assertTrue(schemas.get("CourseAssignmentInfo").getProperties().containsKey("assignees"));
        assertTrue(schemas.get("CourseSchedulePermissions").getProperties().containsKey("canEditSchedule"));
        assertTrue(schemas.get("CourseAssignmentPermissions").getProperties().containsKey("canReplaceAssignments"));
        assertTrue(schemas.get("CourseScheduleUpdated").getProperties().containsKey("recalculation"));
        assertTrue(schemas.get("CourseAssignmentUpdated").getProperties().containsKey("assignmentChange"));
        assertTrue(schemas.get("CourseHistoryResponse").getProperties().containsKey("lastModifiedAt"));
        assertTrue(schemas.get("CourseHistoryActor").getProperties().containsKey("role"));
        assertTrue(schemas.get("CourseHistoryChange").getProperties().containsKey("changes"));
    }

    // 사업 선택 목록 예시에 담당자 이메일·조직·영역이 섞이는 오류를 방지
    @Test
    void keepsOptionItemsSeparateFromAssigneeCandidates() {
        var converter = ModelConverters.getInstance();
        var schemas = new java.util.HashMap<>(converter.readAll(OptionResponse.class));
        schemas.putAll(converter.readAll(AssigneeCandidateResponse.class));

        assertEquals(java.util.Set.of("id", "name"), schemas.get("OptionItem").getProperties().keySet());
        assertTrue(schemas.get("AssigneeCandidateItem").getProperties().containsKey("email"));
    }
}
