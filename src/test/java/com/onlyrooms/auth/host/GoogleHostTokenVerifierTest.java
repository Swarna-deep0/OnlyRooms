package com.onlyrooms.auth.host;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class GoogleHostTokenVerifierTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String CLIENT = "onlyrooms-client.apps.googleusercontent.com";
    private static final String NONCE = "demo-nonce";
    private Jwt claims(Map<String,Object> overrides) {
        var builder = Jwt.withTokenValue("test-token").header("alg", "RS256")
                .claim("iss", "https://accounts.google.com").claim("sub", "google-user-1")
                .claim("aud", List.of(CLIENT)).claim("nonce", NONCE)
                .claim("email", "host@gmail.com").claim("email_verified", true)
                .issuedAt(NOW.minusSeconds(5)).expiresAt(NOW.plusSeconds(60));
        builder.claims(values -> values.putAll(overrides));
        return builder.build();
    }
    @Test void validIdentityUsesStableSubject() {
        var identity = GoogleHostTokenVerifier.claims(claims(Map.of()), CLIENT, NONCE, NOW);
        assertEquals("google-user-1", identity.subject()); assertEquals("host@gmail.com", identity.email());
    }
    @Test void wrongAudienceIssuerOrNonceAreRejected() {
        for (Map<String,Object> overrides : List.<Map<String,Object>>of(Map.of("aud", List.of("other")),
                Map.of("iss", "https://untrusted.example"), Map.of("nonce", "other"),
                Map.of("azp", "other"), Map.of("email_verified", false))) {
            assertEquals(401, assertThrows(ResponseStatusException.class,
                    () -> GoogleHostTokenVerifier.claims(claims(overrides), CLIENT, NONCE, NOW)).getStatusCode().value());
        }
    }
    @Test void nonAuthoritativeEmailIsNotAcceptedForAutomaticAccountCreation() {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> GoogleHostTokenVerifier.claims(claims(Map.of("email", "host@thirdparty.example")), CLIENT, NONCE, NOW)).getStatusCode().value());
        assertEquals("host@workspace.example", GoogleHostTokenVerifier.claims(claims(Map.of("email", "host@workspace.example", "hd", "workspace.example")), CLIENT, NONCE, NOW).email());
    }
    @Test void oldAndExpiredIdentityTokensAreRejected() {
        assertThrows(ResponseStatusException.class, () -> GoogleHostTokenVerifier.claims(claims(Map.of()), CLIENT, NONCE, NOW.plusSeconds(61)));
        assertThrows(ResponseStatusException.class, () -> GoogleHostTokenVerifier.claims(claims(Map.of("iat", NOW.minusSeconds(601))), CLIENT, NONCE, NOW));
    }
}
