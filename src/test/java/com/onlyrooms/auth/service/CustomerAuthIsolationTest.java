package com.onlyrooms.auth.service;

import com.onlyrooms.auth.dto.LoginRequest;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerAuthIsolationTest {
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JwtService jwt = mock(JwtService.class);
    private final AuthService auth = new AuthService(users, encoder, jwt);
    private static final String EMAIL = "demo@example.test";

    private LoginRequest credentials(String password) {
        LoginRequest request = new LoginRequest();
        request.setEmail("DEMO@example.test");
        request.setPassword(password);
        return request;
    }

    @Test void missPerformsDummyMatchButCannotAuthenticateEvenIfDummyMatches() {
        when(users.findByEmailAndRole(EMAIL, UserRole.TENANT)).thenReturn(Optional.empty());
        when(encoder.matches(any(), anyString())).thenReturn(true);
        var error = assertThrows(ResponseStatusException.class, () -> auth.loginCustomer(credentials("Password123")));
        assertEquals(401, error.getStatusCode().value());
        assertEquals(AuthService.CUSTOMER_LOGIN_ERROR, error.getReason());
        verify(users).findByEmailAndRole(EMAIL, UserRole.TENANT);
        verify(users, never()).findByEmail(anyString());
        verify(encoder).matches(eq("Password123"), argThat(hash -> hash.matches("\\$2[aby]\\$10\\$[./A-Za-z0-9]{53}")));
        verifyNoInteractions(jwt);
    }

    @Test void defensiveRoleCheckRejectsUnexpectedRepositoryResultWithoutToken() {
        User host = new User("Host", EMAIL, "9876543210", "not-used", UserRole.LANDLORD);
        when(users.findByEmailAndRole(EMAIL, UserRole.TENANT)).thenReturn(Optional.of(host));
        when(encoder.matches(any(), anyString())).thenReturn(true);
        var error = assertThrows(ResponseStatusException.class, () -> auth.loginCustomer(credentials("Password123")));
        assertEquals(401, error.getStatusCode().value());
        assertEquals(AuthService.CUSTOMER_LOGIN_ERROR, error.getReason());
        verifyNoInteractions(jwt);
    }

    @Test void oversizedUtf8PasswordFailsBeforeQueryOrHashing() {
        var error = assertThrows(ResponseStatusException.class,
                () -> auth.loginCustomer(credentials("\u00e9".repeat(37))));
        assertEquals(401, error.getStatusCode().value());
        assertEquals(AuthService.CUSTOMER_LOGIN_ERROR, error.getReason());
        verifyNoInteractions(users, encoder, jwt);
    }
}
