package com.onlyrooms.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

import com.onlyrooms.property.service.PropertyDiscoveryStreamService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

class PropertyDiscoveryRefreshConfigurationTest {

    @Test
    @SuppressWarnings("unchecked")
    void mvcSliceWithoutStreamDoesNotRegisterAnInterceptor() {
        ObjectProvider<PropertyDiscoveryStreamService> provider =
                mock(ObjectProvider.class);
        InterceptorRegistry registry = mock(InterceptorRegistry.class);
        when(provider.getIfAvailable()).thenReturn(null);

        new PropertyDiscoveryRefreshConfiguration(provider)
                .addInterceptors(registry);

        verifyNoInteractions(registry);
    }

    @Test
    @SuppressWarnings("unchecked")
    void applicationWithStreamRegistersPropertyAndHostReviewRoutes() {
        ObjectProvider<PropertyDiscoveryStreamService> provider =
                mock(ObjectProvider.class);
        PropertyDiscoveryStreamService stream = mock(
                PropertyDiscoveryStreamService.class);
        InterceptorRegistry registry = mock(InterceptorRegistry.class);
        InterceptorRegistration registration = mock(InterceptorRegistration.class);
        when(provider.getIfAvailable()).thenReturn(stream);
        when(registry.addInterceptor(any(HandlerInterceptor.class)))
                .thenReturn(registration);

        new PropertyDiscoveryRefreshConfiguration(provider)
                .addInterceptors(registry);

        verify(registry).addInterceptor(any(HandlerInterceptor.class));
        verify(registration).addPathPatterns(
                "/api/properties/**", "/api/admin/properties/**",
                "/api/landlord/profile", "/api/landlord/profile/**",
                "/api/landlord/host-application", "/api/admin/host-applications/**");
        verifyNoMoreInteractions(registry, registration);
    }

    @Test
    void signalsSuccessfulMutationResponses() {
        for (String method : new String[]{"PATCH", "POST", "PUT", "DELETE"}) {
            PropertyDiscoveryStreamService discovery = mock(
                    PropertyDiscoveryStreamService.class);
            var interceptor = new PropertyDiscoveryRefreshConfiguration
                    .PropertyMutationRefreshInterceptor(discovery);
            MockHttpServletRequest request = new MockHttpServletRequest(method,
                    "/api/properties/p/live-session");
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setStatus(200);

            interceptor.afterCompletion(request, response, new Object(), null);
            verify(discovery).refreshNow();
        }
    }

    @Test
    void doesNotSignalReadsPreflightsOrFailedMutations() {
        PropertyDiscoveryStreamService discovery = mock(
                PropertyDiscoveryStreamService.class);
        var interceptor = new PropertyDiscoveryRefreshConfiguration
                .PropertyMutationRefreshInterceptor(discovery);
        for (String method : new String[]{"GET", "HEAD", "OPTIONS"}) {
            interceptor.afterCompletion(
                    new MockHttpServletRequest(method, "/api/properties/p"),
                    new MockHttpServletResponse(), new Object(), null);
        }
        for (int status : new int[]{400, 401, 403, 404, 409, 500, 503}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setStatus(status);
            interceptor.afterCompletion(
                    new MockHttpServletRequest("PATCH", "/api/properties/p"),
                    response, new Object(), null);
        }
        interceptor.afterCompletion(
                new MockHttpServletRequest("PATCH", "/api/properties/p"),
                new MockHttpServletResponse(), new Object(),
                new IllegalStateException("Failed controller"));
        verifyNoInteractions(discovery);
    }

    @Test
    void notificationFailureCannotChangeSuccessfulMutationOutcome() {
        PropertyDiscoveryStreamService discovery = mock(
                PropertyDiscoveryStreamService.class);
        doThrow(new IllegalStateException("Shutting down"))
                .when(discovery).refreshNow();
        var interceptor = new PropertyDiscoveryRefreshConfiguration
                .PropertyMutationRefreshInterceptor(discovery);
        assertDoesNotThrow(() -> interceptor.afterCompletion(
                new MockHttpServletRequest("PATCH", "/api/properties/p"),
                new MockHttpServletResponse(), new Object(), null));
    }
}
