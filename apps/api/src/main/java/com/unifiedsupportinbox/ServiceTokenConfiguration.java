package com.unifiedsupportinbox;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * DEC-PLATFORM-001: endpoints for the server agent need its bearer token, checked before the request body is read.
 * Without a configured token they answer as if nobody were signed in.
 */
@Configuration(proxyBeanMethods = false)
class ServiceTokenConfiguration implements WebMvcConfigurer {
    private static final int MINIMUM_LENGTH = 32;
    private final String provisioningToken;
    private final String agentToken;

    ServiceTokenConfiguration(@Value("${usi.provisioning.token:}") String provisioningToken,
            @Value("${usi.platform.enabled:false}") boolean platform,
            @Value("${usi.platform.agent-token:}") String agentToken) {
        this.provisioningToken = provisioningToken.strip();
        this.agentToken = platform ? agentToken : "";
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new BearerToken(provisioningToken)).addPathPatterns("/api/v1/provisioning/**");
        registry.addInterceptor(new BearerToken(agentToken)).addPathPatterns("/api/v1/platform-agent/**");
    }

    private record BearerToken(String configured) implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            String token = configured.strip();
            String supplied = request.getHeader("Authorization");
            if (token.length() < MINIMUM_LENGTH || supplied == null || !MessageDigest.isEqual(
                    ("Bearer " + token).getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
                throw ApiProblemException.authenticationRequired();
            }
            return true;
        }
    }
}
