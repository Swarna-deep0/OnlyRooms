package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.LandlordProfileRequest;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LandlordProfileWriterTest {
    @Mock MongoTemplate mongo;
    LandlordProfileWriter writer;
    LandlordProfile profile;

    @BeforeEach
    void setup() {
        writer = new LandlordProfileWriter(mongo);
        profile = new LandlordProfile("owner", "HOTEL_OWNER");
        profile.setId("legacy-profile-id");
        profile.setVerificationStatus(LandlordVerificationStatus.VERIFIED);
    }

    @Test
    void changingDetailsCannotOverwriteVerificationApplicationOrLockState() {
        when(mongo.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class))).thenReturn(profile);
        writer.updateDetails(profile, request());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class));
        assertEquals(new Document("$ne", HostApplicationStatus.PENDING),
                query.getValue().getQueryObject().get("hostApplication.status"));
        Document set = update.getValue().getUpdateObject().get("$set", Document.class);
        assertFalse(set.containsKey("verificationStatus"));
        assertFalse(set.containsKey("hostApplication"));
        assertFalse(set.containsKey("profileLocked"));
        assertEquals("New address", set.get("address"));
    }

    @Test
    void staleProfileEditIsAConflictAndNeverUsesUpsert() {
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> writer.updateDetails(profile, request())).getStatusCode().value());
        ArgumentCaptor<FindAndModifyOptions> options = ArgumentCaptor.forClass(FindAndModifyOptions.class);
        verify(mongo).findAndModify(any(Query.class), any(Update.class),
                options.capture(), eq(LandlordProfile.class));
        assertFalse(options.getValue().isUpsert());
    }

    @Test
    void legacyMissingLockFieldCanStillBeLockedWithoutReplacingProfile() {
        profile.setUpdatedAt(null);
        when(mongo.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class))).thenReturn(profile);
        writer.setLocked(profile, true);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class));
        assertEquals(new Document("$ne", true), query.getValue().getQueryObject().get("profileLocked"));
        Document set = update.getValue().getUpdateObject().get("$set", Document.class);
        assertEquals(2, set.size());
        assertEquals(true, set.get("profileLocked"));
    }

    @Test
    void documentDecisionCannotOverwriteAConcurrentDemoApplication() {
        writer.synchronizeDocumentVerification(profile);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(LandlordProfile.class));
        assertTrue(query.getValue().getQueryObject().containsKey("hostApplication"));
        assertNull(query.getValue().getQueryObject().get("hostApplication"));
        Document set = update.getValue().getUpdateObject().get("$set", Document.class);
        assertEquals(2, set.size());
        assertEquals(LandlordVerificationStatus.VERIFIED, set.get("verificationStatus"));
    }

    private LandlordProfileRequest request() {
        LandlordProfileRequest request = new LandlordProfileRequest();
        request.setLandlordType(" HOTEL_OWNER ");
        request.setAddress(" New address ");
        request.setCity(" Kolkata ");
        request.setState(" West Bengal ");
        request.setPostalCode(" 700001 ");
        return request;
    }
}
