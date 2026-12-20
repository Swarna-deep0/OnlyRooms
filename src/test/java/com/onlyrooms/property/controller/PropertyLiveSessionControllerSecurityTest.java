package com.onlyrooms.property.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.property.dto.PropertyLiveSessionResponse;
import com.onlyrooms.property.service.PropertyLiveSessionService;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.Mockito.*;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = PropertyLiveSessionController.class,
        properties = {
                "onlyrooms.session.api-enabled=true",
                "onlyrooms.cors.allowed-origins=https://frontend.onlyrooms.example"
        }
)
@Import(SecurityConfig.class)
class PropertyLiveSessionControllerSecurityTest {

    private static final String URL =
            "/api/properties/property-1/live-session";

    private static final String ALLOWED_ORIGIN =
            "https://frontend.onlyrooms.example";

    private static final String UNTRUSTED_ORIGIN =
            "https://untrusted.example";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private PropertyLiveSessionService sessionService;

    private PropertyLiveSessionResponse response(boolean live) {

        return new PropertyLiveSessionResponse(
                "property-1",
                live,
                false,
                null,
                null,
                null
        );
    }

    private void stubLandlordToken() {

        Jwt token = Jwt.withTokenValue("landlord-token")
                .header("alg", "HS256")
                .subject("landlord-1")
                .claim("role", "LANDLORD")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();

        when(jwtDecoder.decode("landlord-token"))
                .thenReturn(token);
    }

    @Test
    void allowedOriginCanPreflightAuthorizedPatch()
            throws Exception {

        mvc.perform(options(URL)
                        .header("Origin", ALLOWED_ORIGIN)
                        .header(
                                "Access-Control-Request-Method",
                                "PATCH"
                        )
                        .header(
                                "Access-Control-Request-Headers",
                                "authorization,content-type"
                        ))
                .andExpect(status().isOk())
                .andExpect(header().string(
                        "Access-Control-Allow-Origin",
                        ALLOWED_ORIGIN
                ))
                .andExpect(header().string(
                        "Access-Control-Allow-Methods",
                        containsString("PATCH")
                ))
                .andExpect(header().doesNotExist(
                        "Access-Control-Allow-Credentials"
                ));

        verifyNoInteractions(sessionService, jwtDecoder);
    }

    @Test
    void untrustedOriginCannotPreflightPatch()
            throws Exception {

        mvc.perform(options(URL)
                        .header("Origin", UNTRUSTED_ORIGIN)
                        .header(
                                "Access-Control-Request-Method",
                                "PATCH"
                        ))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(
                        "Access-Control-Allow-Origin"
                ));

        verifyNoInteractions(sessionService);
    }

    @Test
    void unsupportedCorsMethodIsRejected()
            throws Exception {

        mvc.perform(options(URL)
                        .header("Origin", ALLOWED_ORIGIN)
                        .header(
                                "Access-Control-Request-Method",
                                "TRACE"
                        ))
                .andExpect(status().isForbidden());

        verifyNoInteractions(sessionService);
    }

    @Test
    void unsupportedCorsHeaderIsRejected()
            throws Exception {

        mvc.perform(options(URL)
                        .header("Origin", ALLOWED_ORIGIN)
                        .header(
                                "Access-Control-Request-Method",
                                "PATCH"
                        )
                        .header(
                                "Access-Control-Request-Headers",
                                "x-unauthorized-header"
                        ))
                .andExpect(status().isForbidden());

        verifyNoInteractions(sessionService);
    }

    @Test
    void allowedOriginDoesNotBypassAuthentication()
            throws Exception {

        mvc.perform(get(URL)
                        .header("Origin", ALLOWED_ORIGIN))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(
                        "Access-Control-Allow-Origin",
                        ALLOWED_ORIGIN
                ));

        verifyNoInteractions(sessionService);
    }

    @Test
    void tenantAndAdminCannotChangeLandlordSession()
            throws Exception {

        for (String role : new String[]{"TENANT", "ADMIN"}) {

            mvc.perform(patch(URL)
                            .with(jwt().authorities(
                                    new SimpleGrantedAuthority(
                                            "ROLE_" + role
                                    )
                            ))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"live": true}
                                    """))
                    .andExpect(status().isForbidden());
        }

        verifyNoInteractions(sessionService);
    }

    @Test
    void bearerRoleClaimAllowsLandlordSessionRead()
            throws Exception {

        stubLandlordToken();

        when(sessionService.getSession(
                "landlord-1", "property-1"
        )).thenReturn(response(false));

        mvc.perform(get(URL)
                        .header(
                                "Authorization",
                                "Bearer landlord-token"
                        ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.live").value(false))
                .andExpect(header().string(
                        "Cache-Control",
                        containsString("no-store")
                ));

        verify(sessionService).getSession(
                "landlord-1", "property-1"
        );
    }

    @Test
    void authenticatedPatchUsesJwtSubjectAsOwner()
            throws Exception {

        stubLandlordToken();

        when(sessionService.changeSession(
                "landlord-1", "property-1", true
        )).thenReturn(response(true));

        mvc.perform(patch(URL)
                        .header("Origin", ALLOWED_ORIGIN)
                        .header(
                                "Authorization",
                                "Bearer landlord-token"
                        )
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"live": true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.live").value(true))
                .andExpect(header().string(
                        "Access-Control-Allow-Origin",
                        ALLOWED_ORIGIN
                ))
                .andExpect(header().string(
                        "Cache-Control",
                        containsString("no-store")
                ));

        verify(sessionService).changeSession(
                "landlord-1", "property-1", true
        );
    }

    @Test
    void rejectedBearerTokenCannotReachSessionService()
            throws Exception {

        when(jwtDecoder.decode("invalid-token"))
                .thenThrow(
                        new BadJwtException("Invalid token")
                );

        mvc.perform(get(URL)
                        .header(
                                "Authorization",
                                "Bearer invalid-token"
                        ))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(sessionService);
    }

    @Test
    void missingSessionStateIsRejected()
            throws Exception {

        mvc.perform(patch(URL)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_LANDLORD"
                                )
                        ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(sessionService);
    }

    @Test
    void malformedJsonCannotReachSessionService()
            throws Exception {

        mvc.perform(patch(URL)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_LANDLORD"
                                )
                        ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(sessionService);
    }

    @Test
    void unauthorizedPropertyAccessReturnsNotFound()
            throws Exception {

        stubLandlordToken();

        when(sessionService.getSession(
                "landlord-1", "property-1"
        )).thenThrow(
                new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Property not found"
                )
        );

        mvc.perform(get(URL)
                        .header(
                                "Authorization",
                                "Bearer landlord-token"
                        ))
                .andExpect(status().isNotFound());
    }
}
