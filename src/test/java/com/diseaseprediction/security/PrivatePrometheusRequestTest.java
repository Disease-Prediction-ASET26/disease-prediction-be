package com.diseaseprediction.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class PrivatePrometheusRequestTest {
    @Test
    void allowsOnlyTheScrapePathOnTheDistinctManagementPort() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.setLocalPort(9091);
        assertTrue(SecurityConfig.isPrivatePrometheusRequest(request, 9091, 8080));
        assertFalse(SecurityConfig.isPrivatePrometheusRequest(request, 9091, 9091));
        assertFalse(SecurityConfig.isPrivatePrometheusRequest(request, -1, 8080));
        request.setLocalPort(8080);
        assertFalse(SecurityConfig.isPrivatePrometheusRequest(request, 9091, 8080));
        request.setLocalPort(9091);
        request.setMethod("POST");
        assertFalse(SecurityConfig.isPrivatePrometheusRequest(request, 9091, 8080));
        request.setMethod("GET");
        request.setRequestURI("/actuator/health");
        assertFalse(SecurityConfig.isPrivatePrometheusRequest(request, 9091, 8080));
    }
}
