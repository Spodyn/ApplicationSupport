package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.ApiProblemFactory;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

class ApiRequestBudgetFilterTests {

    private final AtomicLong clock = new AtomicLong();
    private final ApiRequestBudgetFilter filter =
            new ApiRequestBudgetFilter(60, new ApiProblemFactory(), new ObjectMapper(), clock::get);

    @Test
    void stopsARunawayCallerWithoutAffectingOthersAndRecoversByItself() throws Exception {
        for (int request = 0; request < 60; request++) assertThat(call("192.0.2.1", "/api/v1/cases").getStatus()).isEqualTo(200);

        MockHttpServletResponse refused = call("192.0.2.1", "/api/v1/cases");
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isNotBlank();
        assertThat(refused.getContentAsString()).contains("RATE_LIMITED");
        assertThat(call("192.0.2.2", "/api/v1/cases").getStatus()).isEqualTo(200);
        assertThat(call("192.0.2.1", "/actuator/health").getStatus()).isEqualTo(200);

        clock.addAndGet(1_100_000_000L);
        assertThat(call("192.0.2.1", "/api/v1/cases").getStatus()).isEqualTo(200);
        assertThat(call("192.0.2.1", "/api/v1/cases").getStatus()).isEqualTo(429);
    }

    private MockHttpServletResponse call(String address, String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRemoteAddr(address);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
