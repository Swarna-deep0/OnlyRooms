package com.onlyrooms.user.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.user.dto.UserResponse;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = UserController.class,
        properties = "onlyrooms.cors.allowed-origins=http://localhost:3000")
@Import(SecurityConfig.class)
class HostRegistrationSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean UserService service;

    private static final String URL = "/api/users/register";
    private static final String BODY = """
            {"fullName":"Demo Host","email":"host@example.test",
             "phone":"9876543210","password":"Password123","role":"LANDLORD"}
            """;

    @Test void registrationReturnsPendingContactStateWithoutSecretsOrToken() throws Exception {
        when(service.registerUser(any())).thenReturn(new UserResponse(
                "host-id", "Demo Host", "host@example.test", "9876543210",
                UserRole.LANDLORD, false, false, LocalDateTime.now()));
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("LANDLORD"))
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andExpect(jsonPath("$.phoneVerified").value(false))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.otp").doesNotExist())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verify(service).registerUser(argThat(request -> request.getRole() == UserRole.LANDLORD));
    }

    @Test void malformedRegistrationCannotReachUserService() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void approvedOriginCanPreflightButReceivesNoCredentialPermission() throws Exception {
        mvc.perform(options(URL).header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Content-Type,Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        verifyNoInteractions(service);
    }

    @Test void unapprovedOriginCannotSubmitRegistration() throws Exception {
        mvc.perform(post(URL).header("Origin", "https://untrusted.example")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verifyNoInteractions(service);
    }

    @Test void unapprovedHeaderCannotPassPreflight() throws Exception {
        mvc.perform(options(URL).header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "X-Untrusted-Header"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test void profileCannotBeReadWithoutAuthentication() throws Exception {
        mvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
