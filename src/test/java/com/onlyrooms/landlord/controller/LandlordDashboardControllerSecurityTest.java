package com.onlyrooms.landlord.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingHistoryEntry;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.StayType;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.OwnedProperty;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.RequestPage;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.Summary;
import com.onlyrooms.landlord.service.LandlordDashboardService;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(LandlordDashboardController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "onlyrooms.cors.allowed-origins=http://localhost:8081")
class LandlordDashboardControllerSecurityTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private LandlordDashboardService dashboard;
    @MockitoBean private JwtDecoder jwtDecoder;

    @Test
    void anonymousReadsAndWritesRequireAuthentication() throws Exception {
        for (String path : List.of("/requests", "/requests/booking-1", "/properties?status=VERIFIED",
                "/dashboard/summary")) {
            mvc.perform(get("/api/landlord" + path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(patch("/api/landlord/requests/booking-1")
                        .contentType(APPLICATION_JSON).content(cancelBody()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(dashboard);
    }

    @Test
    void customerAndAdminClaimsCannotUseLandlordRequestEndpoints() throws Exception {
        for (String role : List.of("TENANT", "ADMIN")) {
            for (String path : List.of("/requests", "/requests/booking-1", "/properties",
                    "/dashboard/summary")) {
                mvc.perform(get("/api/landlord" + path).with(role(role)))
                        .andExpect(status().isForbidden());
            }
            mvc.perform(patch("/api/landlord/requests/booking-1").with(role(role))
                            .contentType(APPLICATION_JSON).content(cancelBody()))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(dashboard);
    }

    @Test
    void listPassesJwtSubjectAndReturnsIncomingCountIndependentOfPageLength() throws Exception {
        when(dashboard.requests("owner-1", 1, 10))
                .thenReturn(RequestPage.of(List.of(booking()), 1, 10, 12, 9));
        mvc.perform(get("/api/landlord/requests?page=1&size=10&landlordId=another-owner")
                        .with(role("LANDLORD")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.verifiedRequestCount").value(9))
                .andExpect(jsonPath("$.totalElements").value(12))
                .andExpect(jsonPath("$.totalPages").value(2));
        verify(dashboard).requests("owner-1", 1, 10);
    }

    @Test
    void detailKeepsExistingSafeResponseShape() throws Exception {
        when(dashboard.request("owner-1", "booking-1")).thenReturn(booking());
        mvc.perform(get("/api/landlord/requests/booking-1").with(role("LANDLORD")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("booking-1"))
                .andExpect(jsonPath("$.propertyName").value("Test Hotel"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.history[0].actorId").doesNotExist());
    }

    @Test
    void patchPassesOnlyTheRequestedStatusRevisionAndAuthenticatedIdentity() throws Exception {
        when(dashboard.updateRequest(eq("owner-1"), eq("booking-1"), any())).thenReturn(booking());
        mvc.perform(patch("/api/landlord/requests/booking-1").with(role("LANDLORD"))
                        .contentType(APPLICATION_JSON).content(cancelBody()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(dashboard).updateRequest(eq("owner-1"), eq("booking-1"), argThat(request ->
                request.status() == BookingStatus.CANCELLED && request.expectedRevision() == 0));
    }

    @Test
    void malformedInputIsBadRequestBeforeServiceRuns() throws Exception {
        for (String body : List.of("{}", "{\"status\":\"CANCELLED\"}",
                "{\"status\":\"CANCELLED\",\"expectedRevision\":-1}",
                "{\"status\":\"ACCEPTED\",\"expectedRevision\":0}", "not-json")) {
            mvc.perform(patch("/api/landlord/requests/booking-1").with(role("LANDLORD"))
                            .contentType(APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/landlord/requests?page=invalid").with(role("LANDLORD")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(dashboard);
    }

    @Test
    void propertyListAddsSessionAliasWithoutLosingExistingFields() throws Exception {
        Property property = new Property("owner-1", "Test Hotel", PropertyType.HOTEL);
        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setLiveSession(false);
        when(dashboard.properties("owner-1", "VERIFIED"))
                .thenReturn(List.of(new OwnedProperty(property)));
        mvc.perform(get("/api/landlord/properties?status=VERIFIED").with(role("LANDLORD")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].id").value("property-1"))
                .andExpect(jsonPath("$[0].verificationStatus").value("VERIFIED"))
                .andExpect(jsonPath("$[0].liveSession").value(false))
                .andExpect(jsonPath("$[0].sessionActive").value(false));
    }

    @Test
    void summaryReturnsOnlyAuthenticatedLandlordsCounters() throws Exception {
        when(dashboard.summary("owner-1")).thenReturn(new Summary(3, 4, 0, 1, 7));
        mvc.perform(get("/api/landlord/dashboard/summary").with(role("LANDLORD")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.verifiedProperties").value(3))
                .andExpect(jsonPath("$.totalProperties").value(4))
                .andExpect(jsonPath("$.pendingReview").value(0))
                .andExpect(jsonPath("$.archivedProperties").value(1))
                .andExpect(jsonPath("$.incomingVerifiedRequests").value(7));
    }

    @Test
    void serviceNotFoundAndRevisionConflictPreserveTheirStatusCodes() throws Exception {
        when(dashboard.request("owner-1", "another-booking"))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking request not found."));
        when(dashboard.updateRequest(eq("owner-1"), eq("booking-1"), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "This request changed."));
        mvc.perform(get("/api/landlord/requests/another-booking").with(role("LANDLORD")))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/landlord/requests/booking-1").with(role("LANDLORD"))
                        .contentType(APPLICATION_JSON).content(cancelBody()))
                .andExpect(status().isConflict());
    }

    @Test
    void onlyConfiguredOriginCanPreflightBearerPatchWithoutCookies() throws Exception {
        mvc.perform(options("/api/landlord/requests/booking-1")
                        .header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options("/api/landlord/requests/booking-1")
                        .header("Origin", "https://untrusted.example")
                        .header("Access-Control-Request-Method", "PATCH"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verifyNoInteractions(dashboard);
    }

    private RequestPostProcessor role(String role) {
        return jwt().jwt(token -> token.subject("owner-1"))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private String cancelBody() { return "{\"status\":\"CANCELLED\",\"expectedRevision\":0}"; }

    private BookingResponse booking() {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        return new BookingResponse("booking-1", "property-1", "Test Hotel", "tenant-1", "Customer",
                StayType.DAILY, now.plusSeconds(172800), now.plusSeconds(259200), 2, "Quiet room",
                BookingStatus.REQUESTED, new BigDecimal("1800.00"), "INR", now, now, 0,
                List.of(new BookingHistoryEntry(BookingStatus.REQUESTED, now)));
    }
}
