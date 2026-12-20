package com.onlyrooms.landlord.service;

import com.mongodb.client.result.UpdateResult;
import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import java.time.LocalDateTime;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HostApplicationAuditExporterTest {
    @Mock MongoTemplate mongo;
    @Mock HostApplicationFeature feature;
    HostApplicationAuditExporter exporter;
    LandlordProfile profile;

    @BeforeEach
    void setup() {
        exporter = new HostApplicationAuditExporter(mongo, feature);
        profile = new LandlordProfile("owner", "HOTEL_OWNER");
        profile.setId("profile");
        profile.setHostApplication(new HostApplication("app", 1, HostApplicationStatus.APPROVED,
                "Host Name", "HOTEL_OWNER", "Address", "City", "State", "700001",
                LocalDateTime.of(2026, 1, 1, 10, 0), LocalDateTime.of(2026, 1, 1, 11, 0),
                "admin", null, true));
    }

    @Test
    void failedAuditWriteKeepsDurableIntentWithoutThrowingAfterDecision() {
        when(mongo.upsert(any(Query.class), any(Update.class), eq(AdminAuditLog.class)))
                .thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertFalse(exporter.tryExport(profile));
        assertTrue(profile.getHostApplication().auditPending());
        verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(LandlordProfile.class));
    }

    @Test
    void successfulExportUsesStableAuditIdentityAndOriginalDecisionTimestamp() {
        when(mongo.upsert(any(Query.class), any(Update.class), eq(AdminAuditLog.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(LandlordProfile.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        assertTrue(exporter.tryExport(profile));
        assertFalse(profile.getHostApplication().auditPending());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).upsert(query.capture(), update.capture(), eq(AdminAuditLog.class));
        assertEquals("host-review-app", query.getValue().getQueryObject().get("_id"));
        Document inserted = update.getValue().getUpdateObject().get("$setOnInsert", Document.class);
        assertEquals("owner", inserted.get("landlordId"));
        assertEquals("admin", inserted.get("adminId"));
        assertEquals("COMPLETED", inserted.get("outcome"));
        assertEquals(profile.getHostApplication().reviewedAt(), inserted.get("occurredAt"));
        assertTrue(inserted.getString("details").contains("not identity verification"));
        assertTrue(exporter.tryExport(profile));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(LandlordProfile.class));
        verifyNoMoreInteractions(mongo);
    }

    @Test
    void failureAfterAuditInsertCanRetryTheSameEventWithoutLosingIntent() {
        when(mongo.upsert(any(Query.class), any(Update.class), eq(AdminAuditLog.class)))
                .thenReturn(UpdateResult.acknowledged(1, 0L, null));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(LandlordProfile.class)))
                .thenThrow(new DataAccessResourceFailureException("marker update failed"))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        assertFalse(exporter.tryExport(profile));
        assertTrue(profile.getHostApplication().auditPending());
        assertTrue(exporter.tryExport(profile));
        assertFalse(profile.getHostApplication().auditPending());
        ArgumentCaptor<Query> identity = ArgumentCaptor.forClass(Query.class);
        verify(mongo, times(2)).upsert(identity.capture(), any(Update.class), eq(AdminAuditLog.class));
        assertEquals(identity.getAllValues().get(0).getQueryObject(),
                identity.getAllValues().get(1).getQueryObject());
    }

    @Test
    void recoveryIsBoundedAndContinuesAfterIndividualFailures() {
        when(feature.enabled()).thenReturn(true);
        when(mongo.find(any(Query.class), eq(LandlordProfile.class))).thenReturn(List.of(profile));
        when(mongo.upsert(any(Query.class), any(Update.class), eq(AdminAuditLog.class)))
                .thenThrow(new DataAccessResourceFailureException("retry later"));
        assertDoesNotThrow(exporter::recoverPending);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(LandlordProfile.class));
        assertEquals(50, query.getValue().getLimit());
        assertEquals(true, query.getValue().getQueryObject().get("hostApplication.auditPending"));
    }

    @Test
    void disabledDemoDoesNotPollMongo() {
        assertDoesNotThrow(exporter::recoverPending);
        verifyNoInteractions(mongo);
    }
}
