CREATE TABLE auth_rate_limit_windows (
    client_address VARCHAR(64) NOT NULL,
    endpoint VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    request_count INTEGER NOT NULL,
    PRIMARY KEY (client_address, endpoint)
);

CREATE INDEX ix_auth_rate_limit_expiry ON auth_rate_limit_windows (expires_at);

CREATE FUNCTION consume_auth_rate_limit(
    address_key TEXT, endpoint_key TEXT, quota INTEGER, window_seconds INTEGER, max_keys INTEGER
) RETURNS BIGINT
LANGUAGE plpgsql
SET lock_timeout = '2s'
AS $$
DECLARE
    checked_at TIMESTAMPTZ;
    current_window auth_rate_limit_windows%ROWTYPE;
BEGIN
    -- Serialize quota checks and admission of new keys across backend instances.
    PERFORM pg_advisory_xact_lock(46017, 1);
    checked_at := clock_timestamp();
    SELECT * INTO current_window FROM auth_rate_limit_windows
    WHERE client_address = address_key AND endpoint = endpoint_key AND expires_at > checked_at;

    IF FOUND THEN
        IF current_window.request_count >= quota THEN
            RETURN GREATEST(1, CEIL(EXTRACT(EPOCH FROM current_window.expires_at - checked_at)))::BIGINT;
        END IF;
        UPDATE auth_rate_limit_windows SET request_count = request_count + 1
        WHERE client_address = address_key AND endpoint = endpoint_key;
        RETURN 0;
    END IF;

    DELETE FROM auth_rate_limit_windows WHERE expires_at <= checked_at;
    IF (SELECT COUNT(*) FROM auth_rate_limit_windows) >= max_keys THEN
        RETURN (SELECT GREATEST(1, CEIL(EXTRACT(EPOCH FROM MIN(expires_at) - checked_at)))::BIGINT
                FROM auth_rate_limit_windows);
    END IF;

    INSERT INTO auth_rate_limit_windows (client_address, endpoint, expires_at, request_count)
    VALUES (address_key, endpoint_key, checked_at + make_interval(secs => window_seconds), 1);
    RETURN 0;
END;
$$;
