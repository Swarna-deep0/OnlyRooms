package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.HostApplicationDecisionRequest;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HostApplicationServiceTest {
    @Mock LandlordProfileRepository profiles;
    @Mock UserRepository users;
    @Mock MongoTemplate mongo;
    @Mock HostApplicationFeature feature;
    @Mock HostApplicationAuditExporter audit;
    HostApplicationService service;
    User landlord;
    User admin;
    LandlordProfile profile;

    @BeforeEach
    void setup() {
        service = new HostApplicationService(profiles, users, mongo, feature, audit);
        landlord = user("owner", UserRole.LANDLORD);
        admin = user("admin", UserRole.ADMIN);
        profile = new LandlordProfile("owner", "HOTEL_OWNER");
        profile.setId("profile");
        profile.setAddress("12 Test Road");
        profile.setCity("Kolkata");
        profile.setState("West Bengal");
        profile.setPostalCode("700001");
    }

    @Test
    void missingApplicationIs404AndOnlyOwnProfileIsRead() {
        authorizeOwner();
        status(HttpStatus.NOT_FOUND, () -> service.getForLandlord("owner"));
        verify(profiles).findByUserId("owner");
        verifyNoInteractions(mongo, audit);
    }

    @Test
    void tenantCannotSubmitOrReadAnApplication() {
        when(users.findById("tenant")).thenReturn(Optional.of(user("tenant", UserRole.TENANT)));
        status(HttpStatus.FORBIDDEN, () -> service.submit("tenant"));
        status(HttpStatus.FORBIDDEN, () -> service.getForLandlord("tenant"));
        verifyNoInteractions(profiles, mongo, audit);
    }

    @Test
    void bothContactsAreRequiredWithoutGrantingVerificationDuringSubmission() {
        when(users.findById("owner")).thenReturn(Optional.of(landlord));
        landlord.setEmailVerified(false);
        status(HttpStatus.FORBIDDEN, () -> service.submit("owner"));
        landlord.setEmailVerified(true);
        landlord.setPhoneVerified(false);
        status(HttpStatus.FORBIDDEN, () -> service.submit("owner"));
        verifyNoInteractions(profiles, mongo, audit);
    }

    @Test
    void missingProfileDoesNotCreateAnImplicitVerifiedHost() {
        when(users.findById("owner")).thenReturn(Optional.of(landlord));
        when(profiles.findByUserId("owner")).thenReturn(Optional.empty());
        status(HttpStatus.NOT_FOUND, () -> service.submit("owner"));
        verifyNoInteractions(mongo, audit);
    }

    @Test
    void submissionPersistsPendingSnapshotAndOwnerIdentity() {
        authorizeOwner();
        returnPersistedUpdate();
        var response = service.submit("owner");
        assertEquals(HostApplicationStatus.PENDING, response.status());
        assertEquals(0, response.revision());
        assertEquals("owner", response.landlordId());
        assertEquals("Test owner", response.fullName());
        assertEquals("12 Test Road", response.address());
        assertEquals(LandlordVerificationStatus.PENDING, response.profileVerificationStatus());
        assertEquals("DEMO_MANUAL_REVIEW", response.mode());
        assertNull(response.reviewedAt());
        assertFalse(response.auditPending());
        assertNotNull(response.id());
        verifyNoInteractions(audit);
        verify(users, never()).save(any());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(query.capture(), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class));
        assertEquals("owner", query.getValue().getQueryObject().get("userId"));
        assertEquals(profile.getId(), query.getValue().getQueryObject().get("_id"));
    }

    @Test
    void lockedVerifiedAndAlreadyPendingProfilesCannotSubmit() {
        authorizeOwner();
        profile.setProfileLocked(true);
        status(HttpStatus.FORBIDDEN, () -> service.submit("owner"));
        profile.setProfileLocked(false);
        profile.setVerificationStatus(LandlordVerificationStatus.VERIFIED);
        status(HttpStatus.CONFLICT, () -> service.submit("owner"));
        profile.setVerificationStatus(LandlordVerificationStatus.PENDING);
        profile.setHostApplication(application(HostApplicationStatus.PENDING));
        status(HttpStatus.CONFLICT, () -> service.submit("owner"));
        verifyNoInteractions(mongo, audit);
    }

    @Test
    void concurrentSubmissionReturnsConflictInsteadOfReplacingAnotherRequest() {
        authorizeOwner();
        status(HttpStatus.CONFLICT, () -> service.submit("owner"));
        verifyNoInteractions(audit);
    }

    @Test
    void rejectionCanBeResubmittedWithANewApplicationId() {
        authorizeOwner();
        profile.setVerificationStatus(LandlordVerificationStatus.REJECTED);
        profile.setHostApplication(application(HostApplicationStatus.REJECTED).auditRecorded());
        returnPersistedUpdate();
        var response = service.submit("owner");
        assertNotEquals("application", response.id());
        assertEquals(HostApplicationStatus.PENDING, response.status());
        assertEquals(LandlordVerificationStatus.PENDING, response.profileVerificationStatus());
        assertNull(response.rejectionReason());
    }

    @Test
    void anUnexportedReviewCannotBeOverwrittenByResubmission() {
        authorizeOwner();
        profile.setVerificationStatus(LandlordVerificationStatus.REJECTED);
        profile.setHostApplication(application(HostApplicationStatus.REJECTED));
        when(audit.tryExport(profile)).thenReturn(false);
        status(HttpStatus.SERVICE_UNAVAILABLE, () -> service.submit("owner"));
        verifyNoInteractions(mongo);
        assertTrue(profile.getHostApplication().auditPending());
    }

    @Test
    void approvalAtomicallyConfirmsProfileAndRetainsDurableAuditOnExportFailure() {
        prepareReview(true);
        returnPersistedUpdate();
        when(audit.tryExport(profile)).thenReturn(false);
        var response = service.review("admin", "application",
                new HostApplicationDecisionRequest(0L, null), true);
        assertEquals(HostApplicationStatus.APPROVED, response.status());
        assertEquals(LandlordVerificationStatus.VERIFIED, response.profileVerificationStatus());
        assertEquals(1, response.revision());
        assertTrue(response.auditPending());
        assertNotNull(response.reviewedAt());
        assertEquals("admin", profile.getHostApplication().reviewedBy());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(query.capture(), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class));
        assertEquals("application", query.getValue().getQueryObject().get("hostApplication.applicationId"));
        assertEquals(0L, query.getValue().getQueryObject().get("hostApplication.revision"));
        assertEquals(HostApplicationStatus.PENDING,
                query.getValue().getQueryObject().get("hostApplication.status"));
    }

    @Test
    void rejectionRequiresReasonAndKeepsItsSnapshot() {
        prepareReview(false);
        returnPersistedUpdate();
        var response = service.review("admin", "application",
                new HostApplicationDecisionRequest(0L, "  Please correct the address  "), false);
        assertEquals(HostApplicationStatus.REJECTED, response.status());
        assertEquals("Please correct the address", response.rejectionReason());
        assertEquals(LandlordVerificationStatus.REJECTED, response.profileVerificationStatus());
        assertEquals("12 Test Road", response.address());
    }

    @Test
    void invalidRejectionDoesNotReadOrWriteAnApplication() {
        when(users.findById("admin")).thenReturn(Optional.of(admin));
        status(HttpStatus.BAD_REQUEST, () -> service.review("admin", "application",
                new HostApplicationDecisionRequest(0L, "bad"), false));
        verifyNoInteractions(mongo, audit);
    }

    @Test
    void staleReviewCannotOverwriteACompletedDecision() {
        prepareReview(false);
        profile.setHostApplication(application(HostApplicationStatus.APPROVED));
        status(HttpStatus.CONFLICT, () -> service.review("admin", "application",
                new HostApplicationDecisionRequest(0L, null), true));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class));
        verifyNoInteractions(audit);
    }

    @Test
    void competingAdministratorDecisionDoesNotExportALosingAuditEvent() {
        prepareReview(true);
        status(HttpStatus.CONFLICT, () -> service.review("admin", "application",
                new HostApplicationDecisionRequest(0L, null), true));
        verifyNoInteractions(audit);
    }

    @Test
    void landlordCannotApproveHisOwnHostApplication() {
        when(users.findById("owner")).thenReturn(Optional.of(landlord));
        status(HttpStatus.FORBIDDEN, () -> service.review("owner", "application",
                new HostApplicationDecisionRequest(0L, null), true));
        verifyNoInteractions(mongo, profiles, audit);
    }

    @Test
    void queueIsPaginatedAndFiltersOnlyRequestedApplicationStatus() {
        when(users.findById("admin")).thenReturn(Optional.of(admin));
        profile.setHostApplication(application(HostApplicationStatus.PENDING));
        when(mongo.count(any(Query.class), eq(LandlordProfile.class))).thenReturn(21L);
        when(mongo.find(any(Query.class), eq(LandlordProfile.class))).thenReturn(List.of(profile));
        var page = service.listForAdmin("admin", HostApplicationStatus.PENDING, 1, 20);
        assertEquals(2, page.totalPages());
        assertEquals(21, page.totalElements());
        assertEquals(1, page.items().size());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(LandlordProfile.class));
        assertEquals(20, query.getValue().getSkip());
        assertEquals(20, query.getValue().getLimit());
        assertEquals(HostApplicationStatus.PENDING,
                query.getValue().getQueryObject().get("hostApplication.status"));
    }

    @Test
    void invalidPaginationDoesNotReachMongo() {
        when(users.findById("admin")).thenReturn(Optional.of(admin));
        status(HttpStatus.BAD_REQUEST, () -> service.listForAdmin("admin", HostApplicationStatus.PENDING, -1, 20));
        status(HttpStatus.BAD_REQUEST, () -> service.listForAdmin("admin", HostApplicationStatus.PENDING, 0, 101));
        verifyNoInteractions(mongo);
    }

    private void authorizeOwner() {
        when(users.findById("owner")).thenReturn(Optional.of(landlord));
        when(profiles.findByUserId("owner")).thenReturn(Optional.of(profile));
    }

    private void prepareReview(boolean needsOwner) {
        when(users.findById("admin")).thenReturn(Optional.of(admin));
        if (needsOwner) when(users.findById("owner")).thenReturn(Optional.of(landlord));
        profile.setHostApplication(application(HostApplicationStatus.PENDING));
        when(mongo.findOne(any(Query.class), eq(LandlordProfile.class))).thenReturn(profile);
    }

    private void returnPersistedUpdate() {
        when(mongo.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(LandlordProfile.class)))
                .thenAnswer(invocation -> {
                    Update update = invocation.getArgument(1);
                    Document set = update.getUpdateObject().get("$set", Document.class);
                    profile.setHostApplication((HostApplication) set.get("hostApplication"));
                    profile.setVerificationStatus((LandlordVerificationStatus) set.get("verificationStatus"));
                    return profile;
                });
    }

    private HostApplication application(HostApplicationStatus status) {
        boolean pending = status == HostApplicationStatus.PENDING;
        return new HostApplication("application", pending ? 0 : 1, status, "Test owner",
                "HOTEL_OWNER", "12 Test Road", "Kolkata", "West Bengal", "700001",
                LocalDateTime.now().minusDays(1), pending ? null : LocalDateTime.now(),
                pending ? null : "admin", status == HostApplicationStatus.REJECTED ? "Address unclear" : null,
                !pending);
    }

    private User user(String id, UserRole role) {
        User user = new User("Test " + id, id + "@example.com", "9876543210", "hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }

    private void status(HttpStatus expected, Runnable call) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, call::run).getStatusCode());
    }
}
