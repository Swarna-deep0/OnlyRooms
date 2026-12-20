package com.onlyrooms.property.controller;

import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = PropertySessionCapabilitiesController.class,
        properties = "onlyrooms.session.api-enabled=false"
)
@Import(SecurityConfig.class)
class PropertySessionCapabilitiesSecurityTest {

    private static final String URL =
            "/api/properties/session-capabilities";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void landlordCanReadDisabledFeatureState()
            throws Exception {

        mvc.perform(get(URL)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_LANDLORD"
                                )
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$.liveSessionEnabled"
                ).value(false))
                .andExpect(header().string(
                        "Cache-Control", "no-store"
                ));
    }

    @Test
    void unauthenticatedRequestIsRejected()
            throws Exception {

        mvc.perform(get(URL))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonLandlordAccountsAreRejected()
            throws Exception {

        for (String role : new String[]{"ADMIN", "TENANT"}) {

            mvc.perform(get(URL)
                            .with(jwt().authorities(
                                    new SimpleGrantedAuthority(
                                            "ROLE_" + role
                                    )
                            )))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void enabledFeatureIsReportedCorrectly() {

        var controller =
                new PropertySessionCapabilitiesController(true, false);

        assertEquals(
                Boolean.TRUE,
                controller.getCapabilities()
                        .getBody()
                        .get("liveSessionEnabled")
        );
    }

    @Test
    void maintenanceModeRetainsEnforcement() {

        var controller =
                new PropertySessionCapabilitiesController(
                        false, true
                );

        var result = controller.getCapabilities().getBody();

        assertEquals(Boolean.FALSE,
                result.get("liveSessionEnabled"));

        assertEquals(Boolean.TRUE,
                result.get("enforcementEnabled"));
    }
}
