package com.onlyrooms.admin.service;

import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.admin.repository.AdminAuditLogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminAuditLogServiceTest {

    @Mock
    private AdminAuditLogRepository repository;

    @InjectMocks
    private AdminAuditLogService service;

    @Test
    void shouldRecordRequestedAndCompletedEventsAsSeparateRecords() {
        when(repository.save(any(AdminAuditLog.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        String operationId = service.begin(
                "admin-1",
                "PROPERTY_APPROVAL",
                "property-1",
                "Test Hotel",
                "landlord-1",
                null,
                null,
                "Property submitted for approval"
        );

        service.complete(
                operationId,
                "admin-1",
                "PROPERTY_APPROVAL",
                "property-1",
                "Test Hotel",
                "landlord-1",
                null,
                null,
                "Property verification completed"
        );

        ArgumentCaptor<AdminAuditLog> captor =
                ArgumentCaptor.forClass(AdminAuditLog.class);

        verify(repository, times(2)).save(captor.capture());

        var records = captor.getAllValues();

        assertEquals("REQUESTED", records.get(0).getOutcome());
        assertEquals("COMPLETED", records.get(1).getOutcome());

        assertEquals(operationId, records.get(0).getOperationId());
        assertEquals(operationId, records.get(1).getOperationId());

        assertEquals("admin-1", records.get(0).getAdminId());
        assertEquals("property-1", records.get(1).getPropertyId());

        assertNotNull(records.get(0).getOccurredAt());
        assertNotNull(records.get(1).getOccurredAt());
    }

    @Test
    void shouldRecordFailedOutcomeWithoutReplacingRequestedEvent() {
        when(repository.save(any(AdminAuditLog.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        String operationId = service.begin(
                "admin-1",
                "PROPERTY_SUSPENSION",
                "property-1",
                "Test Hotel",
                "landlord-1",
                null,
                "Policy violation",
                "Suspension requested"
        );

        service.fail(
                operationId,
                "admin-1",
                "PROPERTY_SUSPENSION",
                "property-1",
                "Test Hotel",
                "landlord-1",
                null,
                "Policy violation",
                "Property update failed"
        );

        ArgumentCaptor<AdminAuditLog> captor =
                ArgumentCaptor.forClass(AdminAuditLog.class);

        verify(repository, times(2)).save(captor.capture());

        assertEquals("REQUESTED", captor.getAllValues().get(0).getOutcome());
        assertEquals("FAILED", captor.getAllValues().get(1).getOutcome());
    }

    @Test
    void shouldRejectMissingAdministratorId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.begin(
                        " ",
                        "PROPERTY_APPROVAL",
                        "property-1",
                        "Test Hotel",
                        "landlord-1",
                        null,
                        null,
                        null
                )
        );

        verifyNoInteractions(repository);
    }

    @Test
    void shouldNotRecordOutcomeWithoutOperationId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.complete(
                        null,
                        "admin-1",
                        "PROPERTY_APPROVAL",
                        "property-1",
                        "Test Hotel",
                        "landlord-1",
                        null,
                        null,
                        null
                )
        );

        verifyNoInteractions(repository);
    }
}