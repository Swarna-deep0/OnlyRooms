package com.onlyrooms.config;

import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;
import java.util.ArrayList;
import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public UrlBasedCorsConfigurationSource
            onlyRoomsCorsConfigurationSource(
                @Value("${onlyrooms.cors.allowed-origins:${ONLYROOMS_CORS_ALLOWED_ORIGINS:}}")
                String configuredOrigins) {

        List<String> origins = new ArrayList<>();

        for (String entry : configuredOrigins.split(",")) {

            String origin = entry.trim();

            if (origin.isEmpty()) {
                continue;
            }

            URI uri = URI.create(origin);

            boolean valid =
                    ("https".equalsIgnoreCase(uri.getScheme())
                        || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getQuery() == null
                    && uri.getFragment() == null
                    && (uri.getRawPath() == null
                        || uri.getRawPath().isEmpty())
                    && uri.getPort() >= -1
                    && uri.getPort() != 0
                    && uri.getPort() <= 65535
                    && !origin.contains("*");

            if (!valid) {

                throw new IllegalArgumentException(
                        "CORS origins must be explicit HTTP or HTTPS origins"
                );
            }

            if (!origins.contains(origin)) {
                origins.add(origin);
            }
        }

        CorsConfiguration configuration =
                new CorsConfiguration();

        configuration.setAllowedOrigins(origins);

        configuration.setAllowedMethods(
                List.of(
                        "GET",
                        "HEAD",
                        "POST",
                        "PUT",
                        "PATCH",
                        "DELETE"
                )
        );

        configuration.setAllowedHeaders(
                List.of(
                        "Authorization",
                        "Content-Type",
                        "Accept"
                )
        );

        configuration.setExposedHeaders(
                List.of("Content-Disposition")
        );

        configuration.setAllowCredentials(false);
        configuration.setMaxAge(600L);

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        // Customer authentication uses JSON POST only. Keep the original
        // explicit origin, header and bearer-token policy for every other API.
        CorsConfiguration customerAuth = new CorsConfiguration(configuration);
        customerAuth.setAllowedMethods(List.of("POST"));
        customerAuth.setAllowedHeaders(List.of("Content-Type", "Accept"));
        source.registerCorsConfiguration("/api/auth/customer/**", customerAuth);

        source.registerCorsConfiguration(
                "/api/**",
                configuration
        );

        return source;
    }


    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {

        JwtGrantedAuthoritiesConverter authoritiesConverter =
                new JwtGrantedAuthoritiesConverter();

        authoritiesConverter.setAuthoritiesClaimName("role");
        authoritiesConverter.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter authenticationConverter =
                new JwtAuthenticationConverter();

        authenticationConverter.setJwtGrantedAuthoritiesConverter(
                authoritiesConverter);

        return authenticationConverter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationConverter jwtAuthenticationConverter,
            UrlBasedCorsConfigurationSource onlyRoomsCorsConfigurationSource)
            throws Exception {

        http
                .cors(cors -> cors.configurationSource(
                        onlyRoomsCorsConfigurationSource))

                .csrf(csrf -> csrf.disable())

                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(auth -> auth

                        // Public endpoints
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/users/register",
                                "/api/auth/request-otp",
                                "/api/auth/verify-otp",
                                "/api/auth/login",
                                "/api/auth/customer/login",
                                "/api/auth/customer/phone/request",
                                "/api/auth/customer/phone/verify",
                                "/api/auth/customer/register",
                                "/api/auth/customer/request-otp",
                                "/api/auth/customer/verify-otp",
                                "/api/auth/customer/forgot-password/request-otp",
                                "/api/auth/customer/forgot-password/reset",
                                "/api/auth/forgot-password/request-otp",
                                "/api/auth/forgot-password/reset",
                                "/api/auth/host/email/login",
                                "/api/auth/host/phone/request",
                                "/api/auth/host/phone/verify",
                                "/api/auth/host/google/challenge",
                                "/api/auth/host/google/verify"
                        ).permitAll()

                        .requestMatchers("/api/auth/customer/**").denyAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/host/capabilities").permitAll()
                        .requestMatchers("/api/auth/host/**").denyAll()

                        // Public landlord shell; protected data is loaded through
                        // the existing bearer-authenticated landlord APIs.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/dashboard",
                                "/dashboard/",
                                "/dashboard/summary",
                                "/dashboard/terms",
                                "/dashboard/sign-in",
                                "/dashboard/register",
                                "/dashboard/profile",
                                "/dashboard/properties",
                                "/dashboard/properties/new"
                        ).permitAll()
                        .requestMatchers(
                                HttpMethod.HEAD,
                                "/dashboard",
                                "/dashboard/",
                                "/dashboard/summary",
                                "/dashboard/terms",
                                "/dashboard/sign-in",
                                "/dashboard/register",
                                "/dashboard/profile",
                                "/dashboard/properties",
                                "/dashboard/properties/new"
                        ).permitAll()

                        // Public frontend resources
                        .requestMatchers(
                                "/",
                                "/index.html",
                                "/hotel.html",
                                "/admin.html",
                                "/landlord.html",
                                "/forgot-password.html",
                                "/css/**",
                                "/js/**",
                                "/favicon.ico"
                        ).permitAll()

                        // Add your actual password-reset endpoints here
                        // after confirming their mappings.

                        // Public nearby property discovery for the rental map
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/properties/nearby",
                                "/api/properties/public/**"
                        ).permitAll()

                        // Public location search uses the same bounded provider as the host picker.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/public/locations/search"
                        ).permitAll()
                        .requestMatchers("/api/public/locations/search").denyAll()

                        // Public read-only discovery notification stream
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/public/discovery-events"
                        ).permitAll()

                        // No mutation or other direct access to this endpoint
                        .requestMatchers(
                                "/api/public/discovery-events"
                        ).denyAll()

                        // Restrict all other property endpoints to landlords
                        .requestMatchers("/api/properties/**").hasRole("LANDLORD")

                        // Role-based authorization
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/landlord/**").hasRole("LANDLORD")
                        .requestMatchers("/api/tenant/**").hasRole("TENANT")

                        // Everything else requires authentication
                        .anyRequest().authenticated()
                )

                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .jwtAuthenticationConverter(jwtAuthenticationConverter)
                        )
                );

        return http.build();
    }
}
