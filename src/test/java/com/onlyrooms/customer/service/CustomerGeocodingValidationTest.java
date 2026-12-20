package com.onlyrooms.customer.service;

import com.onlyrooms.landlord.service.LandlordGeocodingService;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class CustomerGeocodingValidationTest {
    private final LandlordGeocodingService service =
            new LandlordGeocodingService("", "OnlyRooms-Test/1.0");

    @Test
    void shortAndOversizedQueriesAreRejectedBeforeProviderAccess() {
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.search("ab"))
                .getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.search("x".repeat(161)))
                .getStatusCode().value());
    }

    @Test
    void missingProviderIsAServiceErrorWithoutAnExternalRequest() {
        assertEquals(503, assertThrows(ResponseStatusException.class, () -> service.search("Kolkata"))
                .getStatusCode().value());
    }
}
