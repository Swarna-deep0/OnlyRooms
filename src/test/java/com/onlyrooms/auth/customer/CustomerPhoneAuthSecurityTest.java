package com.onlyrooms.auth.customer;

import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {CustomerPhoneAuthController.class, CustomerProfileController.class}, properties = "onlyrooms.cors.allowed-origins=http://localhost:8081")
@Import(SecurityConfig.class)
class CustomerPhoneAuthSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean CustomerPhoneAuthService service;
    @MockitoBean CustomerPhoneDemo demo;
    @MockitoBean com.onlyrooms.customer.service.CustomerAccessService access;
    @MockitoBean org.springframework.data.mongodb.core.MongoTemplate mongo;
    private static final String BASE = "/api/auth/customer/phone";
    @Test void publicRequestDoesNotReturnOtpOrAccountData() throws Exception {
        when(service.request(eq("9876543210"), anyString())).thenReturn(new CustomerPhoneAuthService.Challenge("fixture", 300, 60, "CONSOLE"));
        mvc.perform(post(BASE + "/request").contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"9876543210\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.delivery").value("CONSOLE"))
                .andExpect(jsonPath("$.otp").doesNotExist()).andExpect(jsonPath("$.role").doesNotExist()).andExpect(jsonPath("$.accessToken").doesNotExist());
    }
    @Test void verificationFailureDoesNotReturnIdentityOrToken() throws Exception {
        when(service.verify(anyString(), anyString(), anyString(), anyBoolean(), anyString())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired code. Request a new code if needed."));
        // Mirror the browser's complete verification request, including explicit consent=false.
        String challengeId = "00000000-0000-4000-8000-000000000001";
        mvc.perform(post(BASE + "/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9876543210\",\"challengeId\":\"" + challengeId + "\",\"otp\":\"0123\",\"whatsappOptIn\":false}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid or expired code. Request a new code if needed."))
                .andExpect(jsonPath("$.accessToken").doesNotExist()).andExpect(jsonPath("$.role").doesNotExist())
                .andExpect(jsonPath("$.userId").doesNotExist()).andExpect(jsonPath("$.fullName").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist()).andExpect(jsonPath("$.phone").doesNotExist());
        verify(service).verify(eq("9876543210"), eq(challengeId), eq("0123"), eq(false), anyString());
    }
    @Test void corsAndMethodsRemainScoped() throws Exception {
        for (String route : new String[]{"/request", "/verify"}) {
            mvc.perform(options(BASE + route).header("Origin", "http://localhost:8081").header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "Content-Type"))
                    .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                    .andExpect(header().string("Access-Control-Allow-Headers", "Content-Type")).andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
            mvc.perform(options(BASE + route).header("Origin", "https://untrusted.example").header("Access-Control-Request-Method", "POST"))
                    .andExpect(status().isForbidden());
            mvc.perform(options(BASE + route).header("Origin", "http://localhost:8081").header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "Authorization"))
                    .andExpect(status().isForbidden());
            mvc.perform(get(BASE + route).with(jwt())).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }
    @Test void profileAndLogoutRejectAnonymousAndOtherRoles() throws Exception {
        mvc.perform(get("/api/tenant/customer/profile")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/tenant/customer/logout")).andExpect(status().isUnauthorized());
        for (String role : new String[]{"LANDLORD", "ADMIN"}) {
            var identity = jwt().jwt(j -> j.claim("role", role)).authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
            mvc.perform(get("/api/tenant/customer/profile").with(identity)).andExpect(status().isForbidden());
            mvc.perform(post("/api/tenant/customer/logout").with(identity)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(access);
    }
}
