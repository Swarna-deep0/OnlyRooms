package com.onlyrooms.auth.controller;

import com.onlyrooms.auth.dto.HostEmailLoginResponse;
import com.onlyrooms.auth.service.AuthService;
import com.onlyrooms.auth.service.OtpService;
import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class HostEmailLoginSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean AuthService auth;
    @MockitoBean OtpService otp;
    private static final String URL = "/api/auth/host/email/login";

    @Test void verifiedPasswordCanReceiveNextStepWithoutBearerToken() throws Exception {
        when(auth.loginHost(any())).thenReturn(new HostEmailLoginResponse(null,
                new HostEmailLoginResponse.Verification("host@example.test", "9876543210", true, false)));
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"host@example.test\",\"password\":\"Password123\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.login").doesNotExist())
                .andExpect(jsonPath("$.verification.phoneVerified").value(false));
    }

    @Test void invalidBodyCannotReachService() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(auth);
    }
}
