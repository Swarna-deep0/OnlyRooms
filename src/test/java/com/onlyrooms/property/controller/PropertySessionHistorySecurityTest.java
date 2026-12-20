package com.onlyrooms.property.controller;

import com.onlyrooms.admin.controller.AdminPropertySessionController;
import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.property.dto.PropertyMonitoringPage;
import com.onlyrooms.property.service.PropertySessionHistoryService;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = {
                PropertySessionHistoryController.class,
                AdminPropertySessionController.class
        },
        properties = "onlyrooms.session.api-enabled=true"
)
@Import(SecurityConfig.class)
class PropertySessionHistorySecurityTest {

    private static final String OWNER_HISTORY =
            "/api/properties/property-1/session-history";

    private static final String ADMIN_HISTORY =
            "/api/admin/properties/property-1/session-history";

    private static final String ADMIN_ALL =
            "/api/admin/properties/all";

    private static final String ADMIN_ACTIVITY =
            "/api/admin/properties/session-activity";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private PropertySessionHistoryService history;

    private <T> PropertyMonitoringPage<T> emptyPage() {

        return new PropertyMonitoringPage<>(
                List.of(), 0, 20, 0L, 0L
        );
    }

    @Test
    void allMonitoringEndpointsRequireAuthentication()
            throws Exception {

        for (String url : List.of(
                OWNER_HISTORY,
                ADMIN_HISTORY,
                ADMIN_ALL,
                ADMIN_ACTIVITY)) {

            mvc.perform(get(url))
                    .andExpect(status().isUnauthorized());
        }

        verifyNoInteractions(history);
    }

    @Test
    void onlyLandlordCanAccessOwnerHistory()
            throws Exception {

        when(history.getOwnerHistory(
                "landlord-1", "property-1", 0, 20
        )).thenReturn(emptyPage());

        mvc.perform(get(OWNER_HISTORY)
                        .with(jwt()
                                .jwt(token ->
                                        token.subject("landlord-1"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "ROLE_LANDLORD"
                                        )
                                )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(header().string(
                        "Cache-Control",
                        containsString("no-store")
                ));

        verify(history).getOwnerHistory(
                "landlord-1", "property-1", 0, 20
        );
    }

    @Test
    void adminCanAccessAllThreeMonitoringEndpoints()
            throws Exception {

        when(history.getAdminProperties(
                "admin-1", 0, 20
        )).thenReturn(emptyPage());

        when(history.getAdminActivity(
                "admin-1", 0, 20
        )).thenReturn(emptyPage());

        when(history.getAdminPropertyHistory(
                "admin-1", "property-1", 0, 20
        )).thenReturn(emptyPage());

        for (String url : List.of(
                ADMIN_ALL,
                ADMIN_ACTIVITY,
                ADMIN_HISTORY)) {

            mvc.perform(get(url)
                            .with(jwt()
                                    .jwt(token ->
                                            token.subject("admin-1"))
                                    .authorities(
                                            new SimpleGrantedAuthority(
                                                    "ROLE_ADMIN"
                                            )
                                    )))
                    .andExpect(status().isOk())
                    .andExpect(header().string(
                            "Cache-Control",
                            containsString("no-store")
                    ));
        }

        verify(history).getAdminProperties(
                "admin-1", 0, 20
        );

        verify(history).getAdminActivity(
                "admin-1", 0, 20
        );

        verify(history).getAdminPropertyHistory(
                "admin-1", "property-1", 0, 20
        );
    }

    @Test
    void landlordsAndTenantsCannotReadAdminMonitoring()
            throws Exception {

        for (String role : List.of("LANDLORD", "TENANT")) {

            for (String url : List.of(
                    ADMIN_ALL,
                    ADMIN_ACTIVITY,
                    ADMIN_HISTORY)) {

                mvc.perform(get(url)
                                .with(jwt().authorities(
                                        new SimpleGrantedAuthority(
                                                "ROLE_" + role
                                        )
                                )))
                        .andExpect(status().isForbidden());
            }
        }

        verifyNoInteractions(history);
    }

    @Test
    void adminsAndTenantsCannotUseOwnerHistoryRoute()
            throws Exception {

        for (String role : List.of("ADMIN", "TENANT")) {

            mvc.perform(get(OWNER_HISTORY)
                            .with(jwt().authorities(
                                    new SimpleGrantedAuthority(
                                            "ROLE_" + role
                                    )
                            )))
                    .andExpect(status().isForbidden());
        }

        verifyNoInteractions(history);
    }

    @Test
    void malformedPaginationCannotReachHistoryService()
            throws Exception {

        mvc.perform(get(ADMIN_ALL)
                        .param("page", "invalid")
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_ADMIN"
                                )
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(history);
    }
}
