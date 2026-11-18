package com.team1.portal.domain.organization;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.dto.BusinessResponse;
import com.team1.portal.domain.organization.dto.OrgUnitResponse;
import com.team1.portal.domain.organization.dto.AreaResponse;
import com.team1.portal.domain.document.dto.DocumentTypeResponse;
import com.team1.portal.domain.document.dto.DocumentResponse;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ListManagementOpenApiSchemaTest {
    // 관리용 조직 정보·인증용 조직 정보·사업/조직 삭제 응답을 함께 등록해도 필드가 덮어써지지 않는다.
    @Test
    void keepsManagementSchemasSeparateFromAuthenticationAndEachOther() {
        var converter = ModelConverters.getInstance();
        var schemas = new HashMap<>(converter.readAll(OrgUnitResponse.class));
        schemas.putAll(converter.readAll(AreaResponse.class));
        schemas.putAll(converter.readAll(AuthResponse.class));
        schemas.putAll(converter.readAll(DocumentTypeResponse.class));
        schemas.putAll(converter.readAll(DocumentTypeResponse.Deleted.class));
        assertEquals(Set.of("documentTypeId"), schemas.get("DocumentTypeDeletionResponse").getProperties().keySet());
        schemas.putAll(converter.readAll(DocumentResponse.Types.class));
        assertTrue(schemas.get("ManagedDocumentTypeInfo").getProperties().containsKey("version"));
        assertEquals(Set.of("id", "name"), schemas.get("Type").getProperties().keySet());
        schemas.putAll(converter.readAll(BusinessResponse.Deleted.class));
        schemas.putAll(converter.readAll(OrgUnitResponse.Deleted.class));
        schemas.putAll(converter.readAll(AreaResponse.Deleted.class));
        assertEquals(Set.of("id", "name"), schemas.get("OrgUnitInfo").getProperties().keySet());
        assertEquals(Set.of("id", "name", "allowCrossAreaView"), schemas.get("AreaInfo").getProperties().keySet());
        assertTrue(schemas.get("ManagedAreaInfo").getProperties().containsKey("code"));
        assertTrue(schemas.get("ManagedAreaInfo").getProperties().containsKey("version"));
        var managed = schemas.get("ManagedOrgUnitInfo");
        assertTrue(managed.getProperties().containsKey("isClosed"));
        assertTrue(managed.getProperties().containsKey("userCount"));
        assertTrue(managed.getProperties().containsKey("version"));
        var orgProperty = (Schema<?>) schemas.get("OrgUnitResponse").getProperties().get("orgUnit");
        assertTrue(orgProperty.get$ref().endsWith("/ManagedOrgUnitInfo"));
        assertEquals(Set.of("businessId"), schemas.get("BusinessDeletionResponse").getProperties().keySet());
        assertEquals(Set.of("areaId"), schemas.get("AreaDeletionResponse").getProperties().keySet());
        assertEquals(Set.of("orgUnitId"), schemas.get("OrgUnitDeletionResponse").getProperties().keySet());
    }
}
