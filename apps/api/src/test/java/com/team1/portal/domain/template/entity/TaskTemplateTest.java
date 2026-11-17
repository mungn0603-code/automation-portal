package com.team1.portal.domain.template.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.global.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class TaskTemplateTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Business business = new Business("사업", 0, true);
    private final Area area = new Area("AREA", "영역", 0, true, false);

    // 실제 설정이 같으면 개정·버전을 올리지 않고 여러 필드 변경도 개정은 한 번만 증가
    @Test
    void incrementsRevisionOnlyForActualChanges() {
        var template = template();
        var same = mapper.readValue("""
                {"version":0,"title":"  업무  ","defaultOffsetDays":0,"isActive":true}
                """, UpdateTemplateRequest.class);
        assertFalse(template.changeSettings(area, same.merge(template), same.activeOrCurrent(template)));
        assertEquals(1, template.getRevision());

        var changed = mapper.readValue("""
                {
                  "version":0,"title":"변경 업무","phase":null,"defaultOffsetDays":7,
                  "longOffsetDays":14,"shortOffsetDays":3,"performer":"운영자",
                  "systemName":"시스템","displayText":"안내","requiresReview":false,
                  "sortOrder":5,"isActive":false,"documentIds":["3","2"]
                }
                """, UpdateTemplateRequest.class);
        var finalSettings = changed.merge(template);
        assertTrue(template.changeSettings(area, finalSettings, changed.activeOrCurrent(template)));
        assertEquals(2, template.getRevision());
        assertEquals("변경 업무", template.getTitle());
        assertNull(template.getPhase());
        assertEquals(7, template.getDefaultOffsetDays());
        assertEquals(14, template.getLongOffsetDays());
        assertEquals(3, template.getShortOffsetDays());
        assertEquals("운영자", template.getPerformer());
        assertEquals("시스템", template.getSystemName());
        assertEquals("안내", template.getDisplayText());
        assertFalse(template.isRequiresReview());
        assertEquals(5, template.getSortOrder());
        assertFalse(template.isActive());
        assertEquals(java.util.Set.of(2L, 3L), template.getDocumentIds());
        assertFalse(template.changeSettings(area, finalSettings, false));
        assertEquals(2, template.getRevision());
        assertEquals(0, template.getVersion());
        assertSame(business, template.getBusiness());
        assertEquals("T1", template.getTemplateKey());
    }

    // 영역만 바꾸는 경우도 새 영역과 개정을 반영
    @Test
    void changesAreaWithoutChangingBusinessOrKey() {
        var template = template();
        var nextArea = new Area("NEXT", "새 영역", 0, true, false);
        ReflectionTestUtils.setField(nextArea, "id", 2L);
        var patch = mapper.readValue("{\"version\":0,\"areaId\":\"2\"}", UpdateTemplateRequest.class);
        assertTrue(template.changeSettings(nextArea, patch.merge(template), true));
        assertSame(nextArea, template.getArea());
        assertSame(business, template.getBusiness());
        assertEquals("T1", template.getTemplateKey());
        assertEquals(2, template.getRevision());
    }

    // 잘못된 오프셋 조합은 필드를 바꾸기 전에 거부해 원형과 개정을 유지
    @Test
    void rejectsInvalidCombinationBeforeMutation() {
        var template = template();
        var patch = mapper.readValue("""
                {"version":0,"title":"적용되면 안 됨","defaultOffsetDays":null}
                """, UpdateTemplateRequest.class);
        assertThrows(BusinessException.class, () -> template.changeSettings(area, patch.merge(template), true));
        assertEquals("업무", template.getTitle());
        assertEquals(0, template.getDefaultOffsetDays());
        assertEquals(1, template.getRevision());
    }

    // DTO에서 선택한 영역과 실제 반영 영역이 다르면 변경을 거부
    @Test
    void rejectsMismatchedAreaReference() {
        var template = template();
        var otherArea = new Area("OTHER", "다른 영역", 0, true, false);
        ReflectionTestUtils.setField(otherArea, "id", 2L);
        var patch = mapper.readValue("{\"version\":0,\"title\":\"변경\"}", UpdateTemplateRequest.class);
        assertThrows(IllegalArgumentException.class,
                () -> template.changeSettings(otherArea, patch.merge(template), true));
        assertSame(area, template.getArea());
        assertEquals(1, template.getRevision());
    }

    // 현재 값과 수정값 비교에 사용할 템플릿 준비
    private TaskTemplate template() {
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 1L);
        return new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "T1", "업무", "진행", ReferenceType.COURSE_END,
                0, null, null, null, null, null, true, 0, null, null
        ));
    }
}
