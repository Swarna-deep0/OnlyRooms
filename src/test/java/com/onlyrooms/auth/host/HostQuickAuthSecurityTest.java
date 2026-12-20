package com.onlyrooms.auth.host;

import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(HostQuickAuthController.class)
@Import(SecurityConfig.class)
class HostQuickAuthSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean HostQuickAuthService service;
    @Test void publicCapabilitiesExposeConfigurationButNoCredentials() throws Exception {
        when(service.capabilities()).thenReturn(new HostQuickAuthService.Capabilities(true, false, ""));
        mvc.perform(get("/api/auth/host/capabilities")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enabled").value(true));
    }
    @Test void invalidMobileCannotReachAuthenticationService() throws Exception {
        mvc.perform(post("/api/auth/host/phone/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"123\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void onlyLandlordMaySetOwnName() throws Exception {
        String url = "/api/landlord/account/name", payload = "{\"fullName\":\"Demo Landlord\"}";
        mvc.perform(patch(url).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isUnauthorized());
        mvc.perform(patch(url).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_TENANT")))
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isForbidden());
        mvc.perform(patch(url).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isForbidden());
        when(service.completeName("host-id", "Demo Landlord")).thenReturn(Map.of("fullName", "Demo Landlord"));
        mvc.perform(patch(url).with(jwt().jwt(builder -> builder.subject("host-id")).authorities(new SimpleGrantedAuthority("ROLE_LANDLORD")))
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk());
        verify(service).completeName("host-id", "Demo Landlord");
    }
    @Test void unknownHostAuthRoutesAreDeniedEvenToLandlords() throws Exception {
        mvc.perform(post("/api/auth/host/admin").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LANDLORD"))))
                .andExpect(status().isForbidden());
    }
}
