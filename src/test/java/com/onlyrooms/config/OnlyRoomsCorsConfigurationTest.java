package com.onlyrooms.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.http.HttpMethod;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OnlyRoomsCorsConfigurationTest {

    @Test
    void defaultConfigurationHasNoAllowedCrossOriginDomains() {

        var source = new SecurityConfig()
                .onlyRoomsCorsConfigurationSource("");

        MockHttpServletRequest request =
                new MockHttpServletRequest(
                        "GET",
                        "/api/properties/nearby"
                );

        CorsConfiguration configuration =
                source.getCorsConfiguration(request);

        assertNotNull(configuration);

        assertNull(
                configuration.checkOrigin(
                        "https://untrusted.example"
                )
        );

        assertEquals(
                Boolean.FALSE,
                configuration.getAllowCredentials()
        );
    }

    @Test
    void unsafeOriginConfigurationsAreRejected() {

        String[] invalid = {
                "*",
                "https://*.example.com",
                "null",
                "file://localhost",
                "https://example.com/path",
                "https://user@example.com",
                "https://example.com?query=value"
        };

        SecurityConfig security = new SecurityConfig();

        for (String origin : invalid) {

            assertThrows(
                    IllegalArgumentException.class,
                    () -> security.onlyRoomsCorsConfigurationSource(
                            origin
                    )
            );
        }
    }

    @Test
    void configuredLandlordOriginsAreExplicitDeduplicatedAndBearerOnly() {
        var source = new SecurityConfig().onlyRoomsCorsConfigurationSource(
                " http://localhost:8081,https://host.example.test,http://localhost:8081 ");
        var request = new MockHttpServletRequest("PATCH", "/api/landlord/requests/request-1");
        var configuration = source.getCorsConfiguration(request);

        assertNotNull(configuration);
        assertEquals(List.of("http://localhost:8081", "https://host.example.test"),
                configuration.getAllowedOrigins());
        assertEquals("http://localhost:8081", configuration.checkOrigin("http://localhost:8081"));
        assertNull(configuration.checkOrigin("http://localhost:8081.untrusted.example"));
        assertNull(configuration.checkOrigin("http://localhost:8082"));
        assertNull(configuration.checkOrigin("null"));
        assertNotNull(configuration.checkHttpMethod(HttpMethod.PATCH));
        assertNotNull(configuration.checkHeaders(List.of("Authorization", "Content-Type", "Accept")));
        assertNull(configuration.checkHeaders(List.of("X-Forwarded-User")));
        assertEquals(Boolean.FALSE, configuration.getAllowCredentials());
        assertEquals(600L, configuration.getMaxAge());
    }
}
