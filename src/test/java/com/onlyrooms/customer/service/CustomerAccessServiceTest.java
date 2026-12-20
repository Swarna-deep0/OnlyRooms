package com.onlyrooms.customer.service;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerAccessServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final CustomerAccessService access = new CustomerAccessService(users);

    @Test
    void deletedAccountCannotUseAnOtherwiseValidToken() {
        when(users.findById("tenant-1")).thenReturn(Optional.empty());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> access.require("tenant-1", UserRole.TENANT, true)).getStatusCode().value());
    }

    @Test
    void databaseRoleIsAuthoritative() {
        User user = new User();
        user.setRole(UserRole.LANDLORD);
        when(users.findById("tenant-1")).thenReturn(Optional.of(user));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> access.require("tenant-1", UserRole.TENANT, false)).getStatusCode().value());
    }

    @Test
    void creationRequiresBothExistingVerificationFlags() {
        User user = new User();
        user.setRole(UserRole.TENANT);
        user.setEmailVerified(true);
        when(users.findById("tenant-1")).thenReturn(Optional.of(user));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> access.require("tenant-1", UserRole.TENANT, true)).getStatusCode().value());
        user.setPhoneVerified(true);
        assertSame(user, access.require("tenant-1", UserRole.TENANT, true));
    }

    @Test
    void missingPrincipalIsUnauthorizedBeforeDatabaseRead() {
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> access.require(null, UserRole.TENANT, false)).getStatusCode().value());
        verifyNoInteractions(users);
    }
}
