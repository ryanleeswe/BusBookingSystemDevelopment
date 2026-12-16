package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.PaymentRepository;
import com.example.busbooking.domain.enums.PaymentStatus;
import com.example.busbooking.domain.model.Payment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class JdbcPaymentRepositoryAdapter implements PaymentRepository {
    private final JdbcTemplate jdbc;

    public JdbcPaymentRepositoryAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public Payment save(Payment payment) {
        return jdbc.queryForObject("""
                INSERT INTO payments (booking_id, provider, provider_reference, idempotency_key, amount,
                                      refunded_amount, status)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING *
                """, (rs, row) -> map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at")),
                payment.bookingId(), payment.provider(), payment.providerReference(), payment.idempotencyKey(),
                payment.amount(), payment.refundedAmount(), payment.status().name());
    }

    @Override
    public Payment update(Payment payment) {
        return jdbc.queryForObject("""
                UPDATE payments SET refunded_amount = ?, status = ? WHERE id = ? RETURNING *
                """, (rs, row) -> map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at")),
                payment.refundedAmount(), payment.status().name(), payment.id());
    }

    @Override public Optional<Payment> findById(Long id) { return findOne("SELECT * FROM payments WHERE id = ?", id); }

    @Override
    public Optional<Payment> findByBookingIdAndIdempotencyKey(Long bookingId, String key) {
        return jdbc.query("SELECT * FROM payments WHERE booking_id = ? AND idempotency_key = ?",
                (rs, row) -> map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                        rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                        rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at")),
                bookingId, key).stream().findFirst();
    }

    @Override
    public Optional<Payment> findActiveByBookingId(Long bookingId) {
        return jdbc.query("""
                SELECT * FROM payments WHERE booking_id = ?
                  AND status IN ('PENDING', 'SUCCEEDED', 'PARTIALLY_REFUNDED')
                ORDER BY id DESC LIMIT 1
                """, (rs, row) -> map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at")),
                bookingId).stream().findFirst();
    }

    @Override
    public void refundForBooking(Long bookingId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return;
        jdbc.query("SELECT * FROM payments WHERE booking_id = ? AND status IN ('SUCCEEDED', 'PARTIALLY_REFUNDED') FOR UPDATE",
                (rs) -> {
                    if (rs.next()) {
                        Payment payment = map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                                rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                                rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at"));
                        update(payment.refund(amount));
                    }
                    return null;
                }, bookingId);
    }

    private Optional<Payment> findOne(String sql, Object value) {
        return jdbc.query(sql, (rs, row) -> map(rs.getLong("id"), rs.getLong("booking_id"), rs.getString("provider"),
                rs.getString("provider_reference"), rs.getString("idempotency_key"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("refunded_amount"), rs.getString("status"), rs.getTimestamp("created_at")), value)
                .stream().findFirst();
    }

    private Payment map(long id, long bookingId, String provider, String reference, String key,
                        BigDecimal amount, BigDecimal refunded, String status, Timestamp createdAt) {
        LocalDateTime created = createdAt == null ? null : createdAt.toLocalDateTime();
        return new Payment(id, bookingId, provider, reference, key, amount, refunded,
                PaymentStatus.valueOf(status), created);
    }
}
