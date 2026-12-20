
package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.AdminAuditHistoryResponse;
import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.admin.repository.AdminAuditLogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminAuditHistoryServiceTest {

    @Mock
    private AdminAuditLogRepository repository;

    @InjectMocks
    private AdminAuditHistoryService service;

    @Test
    void shouldReturnNewestFirstHistoryWithPaginationMetadata() {
        AdminAuditLog first = new AdminAuditLog(
                "operation-1", "property-1", "Hotel One",
                "landlord-1", null, "PROPERTY_SUSPENSION",
                "COMPLETED", "admin-1", "Policy violation", null
        );

        AdminAuditLog second = new AdminAuditLog(
                "operation-2", "property-2", "Hotel Two",
                "landlord-2", null, "PROPERTY_RESTORATION",
                "COMPLETED", "admin-1", null, null
        );

        when(repository.findAllByOrderByOccurredAtDesc(any(Pageable.class)))
                .thenReturn(List.of(first, second));
        when(repository.count()).thenReturn(25L);

        AdminAuditHistoryResponse response =
                service.getHistory(1, 10, null);

        ArgumentCaptor<Pageable> pageableCaptor =
                ArgumentCaptor.forClass(Pageable.class);

        verify(repository).findAllByOrderByOccurredAtDesc(
                pageableCaptor.capture()
        );

        assertEquals(1, pageableCaptor.getValue().getPageNumber());
        assertEquals(10, pageableCaptor.getValue().getPageSize());

        var secondarySort =
                pageableCaptor.getValue()
                        .getSort()
                        .getOrderFor("id");

        assertNotNull(secondarySort);
        assertTrue(secondarySort.isDescending());

        assertEquals(2, response.getItems().size());
        assertEquals(1, response.getPage());
        assertEquals(10, response.getSize());
        assertEquals(25L, response.getTotalItems());
        assertEquals(3, response.getTotalPages());

        assertEquals("property-1", response.getItems().get(0).getPropertyId());
        assertEquals("PROPERTY_SUSPENSION", response.getItems().get(0).getAction());
        assertEquals("COMPLETED", response.getItems().get(0).getOutcome());

        verify(repository, never())
                .findByPropertyIdOrderByOccurredAtDesc(
                        anyString(), any(Pageable.class)
                );
    }

    @Test
    void shouldFilterHistoryByPropertyId() {
        AdminAuditLog log = new AdminAuditLog(
                "operation-1", "property-7", "Test Hotel",
                "landlord-7", null, "PROPERTY_SUSPENSION",
                "COMPLETED", "admin-1", "Repeated complaints", null
        );

        when(repository.findByPropertyIdOrderByOccurredAtDesc(
                eq("property-7"), any(Pageable.class)
        )).thenReturn(List.of(log));

        when(repository.countByPropertyId("property-7")).thenReturn(1L);

        AdminAuditHistoryResponse response =
                service.getHistory(0, 20, " property-7 ");

        assertEquals(1, response.getItems().size());
        assertEquals("property-7", response.getItems().get(0).getPropertyId());
        assertEquals(1L, response.getTotalItems());
        assertEquals(1, response.getTotalPages());

        verify(repository).findByPropertyIdOrderByOccurredAtDesc(
                eq("property-7"), any(Pageable.class)
        );
        verify(repository).countByPropertyId("property-7");
        verify(repository, never()).findAllByOrderByOccurredAtDesc(
                any(Pageable.class)
        );
    }

    @Test
    void shouldReturnEmptyHistoryWhenNoRecordsExist() {
        when(repository.findAllByOrderByOccurredAtDesc(any(Pageable.class)))
                .thenReturn(List.of());
        when(repository.count()).thenReturn(0L);

        AdminAuditHistoryResponse response =
                service.getHistory(0, 20, null);

        assertTrue(response.getItems().isEmpty());
        assertEquals(0L, response.getTotalItems());
        assertEquals(0, response.getTotalPages());
    }

    @Test
    void shouldRejectNegativePage() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.getHistory(-1, 20, null)
        );

        verifyNoInteractions(repository);
    }

    @Test
    void shouldRejectInvalidPageSize() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.getHistory(0, 0, null)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service.getHistory(0, 101, null)
        );

        verifyNoInteractions(repository);
    }
}
