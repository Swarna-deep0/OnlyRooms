package com.onlyrooms.config;

import com.onlyrooms.property.service.PropertyDiscoveryStreamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Covers successful HTTP property mutations, including services that retain
 * an internally constructed PropertyAtomicWriter. Security filters execute
 * before these MVC handlers; no authorization or CORS policy changes here.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "onlyrooms.session", name = "api-enabled",
        havingValue = "true", matchIfMissing = false)
public class PropertyDiscoveryRefreshConfiguration implements WebMvcConfigurer {

    private final ObjectProvider<PropertyDiscoveryStreamService> discovery;

    public PropertyDiscoveryRefreshConfiguration(
            ObjectProvider<PropertyDiscoveryStreamService> discovery) {
        this.discovery = discovery;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // MVC slice tests include WebMvcConfigurer but may exclude @Service
        // beans. The full application provides the stream service normally.
        PropertyDiscoveryStreamService stream = discovery.getIfAvailable();
        if (stream != null) {
            registry.addInterceptor(new PropertyMutationRefreshInterceptor(stream))
                    .addPathPatterns("/api/properties/**", "/api/admin/properties/**",
                            "/api/landlord/profile", "/api/landlord/profile/**",
                            "/api/landlord/host-application", "/api/admin/host-applications/**");
        }
    }

    static final class PropertyMutationRefreshInterceptor
            implements HandlerInterceptor {

        private static final Logger log = LoggerFactory.getLogger(
                PropertyMutationRefreshInterceptor.class);
        private final PropertyDiscoveryStreamService discovery;

        PropertyMutationRefreshInterceptor(
                PropertyDiscoveryStreamService discovery) {
            this.discovery = discovery;
        }

        @Override
        public void afterCompletion(
                HttpServletRequest request,
                HttpServletResponse response,
                Object handler,
                Exception exception) {

            boolean mutation = switch (request.getMethod()) {
                case "POST", "PUT", "PATCH", "DELETE" -> true;
                default -> false;
            };
            if (!mutation || exception != null
                    || response.getStatus() < 200
                    || response.getStatus() >= 300) {
                return;
            }
            try {
                discovery.refreshNow();
            } catch (RuntimeException unavailable) {
                // The mutation already succeeded. Notification failures
                // must not turn its successful response into an error.
                log.debug("Discovery refresh deferred to periodic fallback");
            }
        }
    }
}
