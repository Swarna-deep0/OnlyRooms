package com.onlyrooms.customer.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.landlord.service.LandlordGeocodingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(PublicLocationSearchController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "onlyrooms.cors.allowed-origins=http://localhost:5173")
class PublicLocationSearchControllerSecurityTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private LandlordGeocodingService geocoding;
    @MockitoBean private JwtDecoder jwtDecoder;

    @Test
    void anonymousSearchUsesTheSharedProviderService() throws Exception {
        when(geocoding.search("Kolkata")).thenReturn("{\"type\":\"FeatureCollection\",\"features\":[]}");
        mvc.perform(get("/api/public/locations/search").param("q", "Kolkata"))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.type").value("FeatureCollection"));
        verify(geocoding).search("Kolkata");
    }

    @Test
    void invalidQueryKeepsProviderValidationStatus() throws Exception {
        when(geocoding.search("x")).thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Enter a search between 3 and 160 characters"));
        mvc.perform(get("/api/public/locations/search").param("q", "x"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void missingSearchParameterDoesNotInvokeProvider() throws Exception {
        mvc.perform(get("/api/public/locations/search")).andExpect(status().isBadRequest());
        verifyNoInteractions(geocoding);
    }

    @Test
    void authenticatedPostIsDenied() throws Exception {
        mvc.perform(post("/api/public/locations/search").with(jwt())
                        .contentType(APPLICATION_JSON).content("{\"q\":\"Kolkata\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(geocoding);
    }

    @Test
    void trustedPreflightSucceedsAndUntrustedOriginIsRejected() throws Exception {
        mvc.perform(options("/api/public/locations/search")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(get("/api/public/locations/search").param("q", "Kolkata")
                        .header("Origin", "https://untrusted.example"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(geocoding);
    }
}
