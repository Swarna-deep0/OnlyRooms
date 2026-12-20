package com.onlyrooms.auth.host;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
public class GoogleHostTokenVerifier {
    private final HostAuthFeature feature;
    private final NimbusJwtDecoder decoder;
    public GoogleHostTokenVerifier(HostAuthFeature feature) {
        this.feature = feature;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        decoder = NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
                .jwsAlgorithm(SignatureAlgorithm.RS256).restOperations(new RestTemplate(factory)).build();
    }
    public record Identity(String subject, String email, String nonce) {}
    public Identity verify(String token, String nonce) {
        feature.requireGoogle();
        Jwt jwt;
        try { jwt = decoder.decode(token); }
        catch (JwtException ex) { throw invalid(); }
        try { return claims(jwt, feature.clientId(), nonce, Instant.now()); }
        catch (ResponseStatusException ex) { throw ex; }
        catch (RuntimeException malformedClaims) { throw invalid(); }
    }
    static Identity claims(Jwt jwt, String clientId, String nonce, Instant now) {
        String issuer = jwt.getClaimAsString("iss");
        List<String> audience = jwt.getAudience();
        String authorizedParty = jwt.getClaimAsString("azp");
        String subject = jwt.getSubject();
        String email = jwt.getClaimAsString("email");
        String actualNonce = jwt.getClaimAsString("nonce");
        if (!("accounts.google.com".equals(issuer) || "https://accounts.google.com".equals(issuer))
                || audience == null || !audience.contains(clientId)
                || (audience.size() > 1 && !clientId.equals(authorizedParty))
                || (authorizedParty != null && !clientId.equals(authorizedParty))
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(now.plusSeconds(60))
                || jwt.getIssuedAt().isBefore(now.minusSeconds(600))
                || subject == null || subject.isBlank() || subject.length() > 255
                || nonce == null || !nonce.equals(actualNonce)
                || email == null || email.length() > 254 || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            throw invalid();
        }
        email = email.trim().toLowerCase(Locale.ROOT);
        String hostedDomain = jwt.getClaimAsString("hd");
        if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") ||
                (!email.endsWith("@gmail.com") && (hostedDomain == null || hostedDomain.isBlank()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Use a Gmail or Google Workspace account, or continue with mobile OTP.");
        }
        return new Identity(subject, email, actualNonce);
    }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google sign-in could not be verified. Try again.");
    }
}
