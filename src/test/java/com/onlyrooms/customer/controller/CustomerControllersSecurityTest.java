package com.onlyrooms.customer.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.customer.dto.CustomerRequestDtos.*;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.customer.service.CustomerBookingService;
import com.onlyrooms.customer.service.CustomerSupportService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({TenantCustomerController.class, LandlordCustomerRequestController.class,
        AdminCustomerRequestController.class})
@Import(SecurityConfig.class)
@TestPropertySource(properties = "onlyrooms.cors.allowed-origins=http://localhost:5173")
class CustomerControllersSecurityTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private CustomerAccessService access;
    @MockitoBean private CustomerBookingService bookings;
    @MockitoBean private CustomerSupportService support;
    @MockitoBean private JwtDecoder jwtDecoder;

    @Test
    void anonymousCustomerHistoryRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/tenant/customer/booking-requests"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(bookings);
    }

    @Test
    void landlordCannotUseTenantBookingEndpoint() throws Exception {
        mvc.perform(post("/api/tenant/customer/booking-requests").with(role("LANDLORD", "owner-1"))
                        .contentType(APPLICATION_JSON).content(validBooking()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(bookings);
    }

    @Test
    void customerCannotReadAnotherRolesManagementView() throws Exception {
        mvc.perform(get("/api/landlord/customer-requests/booking-requests")
                        .with(role("TENANT", "tenant-1"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/customer-requests/booking-requests")
                        .with(role("TENANT", "tenant-1"))).andExpect(status().isForbidden());
        verifyNoInteractions(bookings);
    }

    @Test
    void validBookingUsesJwtSubjectAndReturnsConfirmedPersistedRequest() throws Exception {
        when(bookings.create(eq("tenant-1"), any())).thenReturn(booking());
        mvc.perform(post("/api/tenant/customer/booking-requests").with(role("TENANT", "tenant-1"))
                        .contentType(APPLICATION_JSON).content(validBooking()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("booking-1"))
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.revision").value(0));
        verify(bookings).create(eq("tenant-1"), argThat(request ->
                request.propertyId().equals("property-1") && request.guests() == 2));
    }

    @Test
    void invalidBookingInputNeverReachesPersistenceService() throws Exception {
        mvc.perform(post("/api/tenant/customer/booking-requests").with(role("TENANT", "tenant-1"))
                        .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }

    @Test
    void nonNumericPaginationIsBadRequestAndDoesNotRunHistoryQuery() throws Exception {
        mvc.perform(get("/api/tenant/customer/booking-requests?page=invalid&size=20")
                        .with(role("TENANT", "tenant-1")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }

    @Test
    void cancellationRequiresAnExplicitRevision() throws Exception {
        mvc.perform(patch("/api/tenant/customer/booking-requests/booking-1/cancel")
                        .with(role("TENANT", "tenant-1")).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }

    @Test
    void accountPayloadDoesNotExposePasswordHash() throws Exception {
        User user = new User("Customer", "customer@example.test", "9000000000", "secret-hash", UserRole.TENANT);
        user.setId("tenant-1");
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        when(access.require("tenant-1", UserRole.TENANT, false)).thenReturn(user);
        mvc.perform(get("/api/tenant/customer/account").with(role("TENANT", "tenant-1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("Customer"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void tenantCannotReplyAsCustomerSupport() throws Exception {
        mvc.perform(patch("/api/admin/customer-requests/support-requests/support-1")
                        .with(role("TENANT", "tenant-1")).contentType(APPLICATION_JSON).content("""
                                {"expectedRevision":0,"status":"RESOLVED","reply":"Reviewed."}
                                """))
                .andExpect(status().isForbidden());
        verifyNoInteractions(support);
    }

    @Test
    void adminReceivesPaginatedSupportQueue() throws Exception {
        when(support.forAdmin("admin-1", 0, 20)).thenReturn(Page.of(List.of(), 0, 20, 0));
        mvc.perform(get("/api/admin/customer-requests/support-requests").with(role("ADMIN", "admin-1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void bearerPreflightWorksOnlyForConfiguredOrigin() throws Exception {
        mvc.perform(options("/api/tenant/customer/booking-requests")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(options("/api/tenant/customer/booking-requests")
                        .header("Origin", "https://untrusted.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(bookings);
    }

    private RequestPostProcessor role(String role, String subject) {
        return jwt().jwt(token -> token.subject(subject))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private String validBooking() {
        return """
                {"requestId":"30f26cd6-a1d0-4d24-a671-e8ca754ddfcf","propertyId":"property-1",
                 "stayType":"DAILY","startsAt":"2030-01-03T10:00:00Z",
                 "endsAt":"2030-01-04T10:00:00Z","guests":2,"note":"Quiet room"}
                """;
    }

    private BookingResponse booking() {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        return new BookingResponse("booking-1", "property-1", "Test Hotel", "tenant-1", "Customer",
                StayType.DAILY, now.plusSeconds(172800), now.plusSeconds(259200), 2, "Quiet room",
                BookingStatus.REQUESTED, new BigDecimal("1800.00"), "INR", now, now, 0,
                List.of(new BookingHistoryEntry(BookingStatus.REQUESTED, now)));
    }
}
