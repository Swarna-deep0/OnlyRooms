package com.onlyrooms.property.controller;

import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.property.service.PropertyDiscoveryStreamService;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;

import org.springframework.http.MediaType;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = PropertyDiscoveryStreamController.class,
        properties = {
                "onlyrooms.session.api-enabled=true",
                "onlyrooms.cors.allowed-origins="
        }
)
@Import(SecurityConfig.class)
class PropertyDiscoveryStreamSecurityTest {

    private static final String URL =
            "/api/public/discovery-events";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private PropertyDiscoveryStreamService streams;

    @Test
    void anonymousCustomerCanReceiveGenericRefreshEvent()
            throws Exception {

        SseEmitter emitter = new SseEmitter(60000L);

        emitter.send(
                SseEmitter.event()
                        .name("refresh")
                        .data("refresh")
                        .reconnectTime(5000L)
        );

        emitter.complete();

        when(streams.subscribe())
                .thenReturn(Optional.of(emitter));

        MvcResult result = mvc.perform(
                        get(URL)
                                .accept(MediaType.TEXT_EVENT_STREAM)
                )
                .andExpect(request().asyncStarted())
                .andReturn();

        mvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.TEXT_EVENT_STREAM
                ))
                .andExpect(header().string(
                        "Cache-Control",
                        containsString("no-store")
                ))
                .andExpect(header().string(
                        "X-Accel-Buffering",
                        "no"
                ))
                .andExpect(content().string(
                        containsString("event:refresh")
                ))
                .andExpect(content().string(
                        containsString("data:refresh")
                ))
                .andExpect(content().string(
                        not(containsString("landlordId"))
                ))
                .andExpect(content().string(
                        not(containsString("adminId"))
                ))
                .andExpect(content().string(
                        not(containsString("propertyId"))
                ));

        verify(streams).subscribe();
    }

    @Test
    void overloadedStreamReturnsServiceUnavailable()
            throws Exception {

        when(streams.subscribe())
                .thenReturn(Optional.empty());

        mvc.perform(get(URL)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(
                        "Retry-After", "5"
                ))
                .andExpect(header().string(
                        "Cache-Control",
                        containsString("no-store")
                ));
    }

    @Test
    void authenticatedUserCannotMutateStreamEndpoint()
            throws Exception {

        mvc.perform(post(URL)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_LANDLORD"
                                )
                        )))
                .andExpect(status().isForbidden());

        mvc.perform(patch(URL)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority(
                                        "ROLE_ADMIN"
                                )
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(streams);
    }

    @Test
    void untrustedCrossOriginSubscriptionIsRejected()
            throws Exception {

        mvc.perform(get(URL)
                        .header(
                                "Origin",
                                "https://untrusted.example"
                        )
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(
                        "Access-Control-Allow-Origin"
                ));

        verifyNoInteractions(streams);
    }
}
