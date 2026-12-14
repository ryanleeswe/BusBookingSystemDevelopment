-- PostgreSQL pagination measurements on 100,000 synthetic trips showed that
-- route-filtered page and count queries otherwise scan the full trips table.
-- Keep the narrow index: a wider departure-time index did not show a clear
-- enough benefit to justify its additional storage and write cost.
CREATE INDEX idx_trips_route_id ON trips (route_id);
