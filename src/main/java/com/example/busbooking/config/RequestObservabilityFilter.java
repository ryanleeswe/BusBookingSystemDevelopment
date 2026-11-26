package com.example.busbooking.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/** Adds a safe correlation id and one structured access log entry per HTTP request. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestObservabilityFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID_ATTRIBUTE = RequestObservabilityFilter.class.getName() + ".requestId";
    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final Logger log = LoggerFactory.getLogger(RequestObservabilityFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = safeIncomingId(request.getHeader(REQUEST_ID_HEADER));
        if (requestId == null) requestId = UUID.randomUUID().toString();

        request.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        response.setHeader(REQUEST_ID_HEADER, requestId);
        long started = System.nanoTime();
        MDC.put("requestId", requestId);
        boolean failed = false;
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException failure) {
            failed = true;
            log.warn("http_request_failed method={} path={} status={} duration_ms={} exception={}",
                    request.getMethod(), request.getRequestURI(), response.getStatus(), elapsedMillis(started),
                    failure.getClass().getSimpleName());
            throw failure;
        } finally {
            long duration = elapsedMillis(started);
            int status = response.getStatus();
            if (failed || status >= 500) {
                log.warn("http_request method={} path={} status={} duration_ms={}", request.getMethod(),
                        request.getRequestURI(), status, duration);
            } else if (status >= 400) {
                log.info("http_request method={} path={} status={} duration_ms={}", request.getMethod(),
                        request.getRequestURI(), status, duration);
            } else {
                log.info("http_request method={} path={} status={} duration_ms={}", request.getMethod(),
                        request.getRequestURI(), status, duration);
            }
            MDC.remove("requestId");
        }
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static String safeIncomingId(String value) {
        if (value == null || value.length() > 64 || value.isBlank()) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.')) return null;
        }
        return value;
    }
}
