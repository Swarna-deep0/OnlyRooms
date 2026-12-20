package com.onlyrooms.auth.service;

import com.onlyrooms.auth.dto.LoginRequest;
import com.onlyrooms.auth.host.HostAuthMode;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HostEmailLoginServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final JwtService jwt = mock(JwtService.class);
    private final AuthService auth = new AuthService(users, passwords, jwt);
    private User host;
    private LoginRequest request;

    @BeforeEach void setup() {
        host = new User("Demo host", "host@example.test", "9876543210", "hashed", UserRole.LANDLORD);
        host.setId("host-id");
        request = new LoginRequest();
        request.setEmail("host@example.test");
        request.setPassword("Password123");
        when(users.findByEmail(host.getEmail())).thenReturn(Optional.of(host));
        when(passwords.matches("Password123", "hashed")).thenReturn(true);
    }

    @Test void pendingHostReturnsOnlyContactStepAndNoToken() {
        host.setEmailVerified(true);
        var result = auth.loginHost(request);
        assertNull(result.login());
        assertEquals(host.getPhone(), result.verification().phone());
        assertTrue(result.verification().emailVerified());
        assertFalse(result.verification().phoneVerified());
        verifyNoInteractions(jwt);
    }

    @Test void fullyVerifiedHostReceivesExistingLoginResponse() {
        host.setEmailVerified(true);
        host.setPhoneVerified(true);
        when(jwt.generateToken(host)).thenReturn("test-bearer-token");
        when(jwt.getExpirationSeconds()).thenReturn(3600L);
        var result = auth.loginHost(request);
        assertNull(result.verification());
        assertEquals("test-bearer-token", result.login().getAccessToken());
        assertEquals(UserRole.LANDLORD, result.login().getRole());
    }

    @Test void invalidPasswordCannotRevealContactOrIssueToken() {
        request.setPassword("incorrect");
        var error = assertThrows(ResponseStatusException.class, () -> auth.loginHost(request));
        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatusCode());
        verifyNoInteractions(jwt);
    }

    @Test void customerAndAdminCannotUseLandlordEmailFlow() {
        for (UserRole role : new UserRole[]{UserRole.TENANT, UserRole.ADMIN}) {
            host.setRole(role);
            var error = assertThrows(ResponseStatusException.class, () -> auth.loginHost(request));
            assertEquals(HttpStatus.UNAUTHORIZED, error.getStatusCode());
        }
        verifyNoInteractions(jwt);
    }

    @Test void passwordlessIdentityCannotUseLegacyEmailFlow() {
        host.setHostAuthMode(HostAuthMode.GOOGLE);
        assertThrows(ResponseStatusException.class, () -> auth.loginHost(request));
        verifyNoInteractions(passwords, jwt);
    }

    @Test void originalLoginStillRejectsUnverifiedAccounts() {
        var error = assertThrows(ResponseStatusException.class, () -> auth.login(request));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verifyNoInteractions(jwt);
    }
}
