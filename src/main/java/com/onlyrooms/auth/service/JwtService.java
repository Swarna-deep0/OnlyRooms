package com.onlyrooms.auth.service;

import com.onlyrooms.user.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class JwtService {

    private final JwtEncoder jwtEncoder;

    @Value("${georent.jwt.expiration}")
    private long expirationSeconds;

    public JwtService(JwtEncoder jwtEncoder) {
        this.jwtEncoder = jwtEncoder;
    }

    public String generateToken(User user) {
        return generate(user, null);
    }

    public String generateCustomerDemoToken(User user, String session) {
        if (user.getRole() != com.onlyrooms.user.entity.UserRole.TENANT || session == null)
            throw new IllegalArgumentException("Invalid customer session");
        return generate(user, session);
    }

    private String generate(User user, String session) {
        Instant now = Instant.now();

        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .issuer("georent")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(expirationSeconds))
                .subject(user.getId())
                .claim("role", user.getRole().name());

        if (user.getEmail() != null) claimsBuilder.claim("email", user.getEmail());
        if (user.getHostAuthMode() != null) claimsBuilder.claim("hostAuthMode", user.getHostAuthMode().name());
        if (session != null) claimsBuilder.claim("customerDemoSession", session);
        JwtClaimsSet claims = claimsBuilder.build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();

        return jwtEncoder.encode(
                JwtEncoderParameters.from(header, claims)
        ).getTokenValue();
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }
}