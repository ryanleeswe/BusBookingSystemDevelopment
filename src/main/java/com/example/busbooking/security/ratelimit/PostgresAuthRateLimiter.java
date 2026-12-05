package com.example.busbooking.security.ratelimit;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Objects;

public final class PostgresAuthRateLimiter implements AuthRateLimiter {
    private final AuthRateLimitProperties properties;
    private final JdbcTemplate jdbc;

    public PostgresAuthRateLimiter(AuthRateLimitProperties properties, JdbcTemplate jdbc) {
        properties.validate();
        this.properties = properties;
        this.jdbc = jdbc;
    }

    @Override
    public Decision consume(String remoteAddress, String path) {
        int quota = properties.quota(path);
        if (quota == 0) {
            return new Decision(true, 0);
        }
        long retryAfter = jdbc.queryForObject("SELECT consume_auth_rate_limit(?, ?, ?, ?, ?)", Long.class,
                Objects.requireNonNullElse(remoteAddress, "unknown"), path, quota,
                Math.toIntExact(properties.getWindowSeconds()), properties.getMaxKeys());
        return new Decision(retryAfter == 0, retryAfter);
    }
}
