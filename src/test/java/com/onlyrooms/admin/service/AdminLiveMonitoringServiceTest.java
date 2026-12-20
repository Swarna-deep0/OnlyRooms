package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.AdminLiveOwnerPage;
import com.onlyrooms.admin.dto.AdminOwnerPropertiesResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminLiveMonitoringServiceTest {
    @Mock MongoTemplate mongo;
    @Mock UserRepository users;
    AdminLiveMonitoringService service;

    @BeforeEach
    void setUp() {
        service = new AdminLiveMonitoringService(mongo, users);
    }

    @Test
    void groupsOwnerRowsAndLooksUpOnlyTheNamesForThisPage() {
        authorizeAdmin();
        User first = user("owner-a", UserRole.LANDLORD, "  Owner A  ");
        when(users.findAllById(List.of("owner-a", "deleted-owner"))).thenReturn(List.of(first));
        Document row = new Document("items", List.of(
                new Document("_id", "owner-a").append("livePropertyCount", 25),
                new Document("_id", "deleted-owner").append("livePropertyCount", 1L)))
                .append("totals", List.of(new Document("value", 11)));
        when(mongo.aggregate(any(Aggregation.class), eq(Property.class), eq(Document.class)))
                .thenReturn(new AggregationResults<>(List.of(row), new Document()));

        AdminLiveOwnerPage result = service.getOwners("admin", 1, 2);

        assertEquals(2, result.items().size());
        assertEquals("Owner A", result.items().get(0).ownerName());
        assertEquals(25L, result.items().get(0).livePropertyCount());
        assertEquals("deleted-owner", result.items().get(1).ownerId());
        assertEquals("Owner account unavailable", result.items().get(1).ownerName());
        assertEquals(11L, result.totalItems());
        assertEquals(6L, result.totalPages());
        verify(users, times(1)).findAllById(List.of("owner-a", "deleted-owner"));
        verify(users, never()).findById("owner-a");
    }

    @Test
    void emptyResultDoesNotQueryUserDirectory() {
        authorizeAdmin();
        when(mongo.aggregate(any(Aggregation.class), eq(Property.class), eq(Document.class)))
                .thenReturn(new AggregationResults<>(List.of(), new Document()));
        AdminLiveOwnerPage result = service.getOwners("admin", 0, 20);
        assertTrue(result.items().isEmpty());
        assertEquals(0, result.totalPages());
        verify(users, never()).findAllById(any());
    }

    @Test
    void nonAdminOrDeletedAccountNeverReadsProperties() {
        when(users.findById("landlord"))
                .thenReturn(Optional.of(user("landlord", UserRole.LANDLORD, "Owner")));
        when(users.findById("deleted")).thenReturn(Optional.empty());

        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.getOwners("landlord", 0, 20)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> service.getOwnerProperties("deleted", "owner-a", "all", 0, 20)).getStatusCode());
        verifyNoInteractions(mongo);
    }

    @Test
    void rejectsInvalidPaginationAndScopeBeforeQueryingMongo() {
        authorizeAdmin();
        for (int[] value : new int[][] {{-1, 20}, {0, 0}, {0, 101}, {100001, 1}}) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                    () -> service.getOwners("admin", value[0], value[1])).getStatusCode());
        }
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.getOwnerProperties("admin", "owner", "invalid", 0, 20)).getStatusCode());
        verifyNoInteractions(mongo);
    }

    @Test
    void allScopeIsExplicitAndStillRestrictedToTheSelectedOwner() {
        authorizeAdmin();
        when(mongo.count(any(Query.class), eq(Property.class))).thenReturn(0L);
        when(mongo.find(any(Query.class), eq(Property.class))).thenReturn(List.of());
        when(users.findById("owner-a"))
                .thenReturn(Optional.of(user("owner-a", UserRole.LANDLORD, "Owner A")));

        AdminOwnerPropertiesResponse response =
                service.getOwnerProperties("admin", "owner-a", "all", 2, 10);

        assertEquals("all", response.scope());
        assertEquals("owner-a", response.ownerId());
        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(captor.capture(), eq(Property.class));
        assertEquals(new Document("landlordId", "owner-a"), captor.getValue().getQueryObject());
        assertEquals(20L, captor.getValue().getSkip());
        assertEquals(10, captor.getValue().getLimit());
    }

    private void authorizeAdmin() {
        when(users.findById("admin"))
                .thenReturn(Optional.of(user("admin", UserRole.ADMIN, "Administrator")));
    }

    static User user(String id, UserRole role, String name) {
        User value = new User();
        value.setId(id);
        value.setRole(role);
        value.setFullName(name);
        value.setEmail("private@example.invalid");
        value.setPassword("must-never-be-serialized");
        return value;
    }
}
