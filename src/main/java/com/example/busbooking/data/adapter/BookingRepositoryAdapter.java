package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.config.LockWaitMetrics;
import com.example.busbooking.data.entity.BookingEntity;
import com.example.busbooking.data.mapper.BookingPersistenceMapper;
import com.example.busbooking.data.repository.SpringDataBookingRepository;
import com.example.busbooking.data.repository.SpringDataTripSeatRepository;
import com.example.busbooking.data.entity.TripSeatEntity;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.model.Booking;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

@Component
public class BookingRepositoryAdapter implements BookingRepository {
    private final SpringDataBookingRepository repository;
    private final BookingPersistenceMapper mapper;
    private final LockWaitMetrics lockWaitMetrics;
    private final SpringDataTripSeatRepository seats;
    private final JdbcTemplate jdbcTemplate;
    private final long lockTimeoutMs;

    public BookingRepositoryAdapter(SpringDataBookingRepository repository, BookingPersistenceMapper mapper,
                                    LockWaitMetrics lockWaitMetrics, SpringDataTripSeatRepository seats,
                                    JdbcTemplate jdbcTemplate,
                                    @Value("${booking.lock.timeout-ms:5000}") long lockTimeoutMs) {
        if (lockTimeoutMs <= 0) {
            throw new IllegalArgumentException("booking.lock.timeout-ms must be positive");
        }
        this.repository = repository;
        this.mapper = mapper;
        this.lockWaitMetrics = lockWaitMetrics;
        this.seats = seats;
        this.jdbcTemplate = jdbcTemplate;
        this.lockTimeoutMs = lockTimeoutMs;
    }

    public Booking save(Booking booking) {
        Booking saved = mapper.toDomain(repository.save(mapper.toEntity(booking)));
        if (booking.getId() == null && !booking.getSeatNumbers().isEmpty()) {
            seats.saveAll(booking.getSeatNumbers().stream()
                    .map(number -> new TripSeatEntity(saved.getTripId(), number, saved.getId())).toList());
        }
        return saved.withSeatNumbers(booking.getSeatNumbers());
    }

    public long countConfirmedSeats(Long tripId) {
        return repository.countSeats(tripId, BookingStatus.CONFIRMED, BookingStatus.PENDING);
    }
    public List<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status) {
        return repository.findForAdmin(userId, tripId, status, userId == null, tripId == null, status == null)
                .stream().map(mapper::toDomain).map(this::includeSeats).toList();
    }
    public Optional<Booking> findById(Long id) {
        return repository.findById(id).map(mapper::toDomain).map(this::includeSeats);
    }
    public Optional<Booking> findByIdForUpdate(Long id) {
        return lockWaitMetrics.record("booking", () -> repository.findByIdForUpdate(id))
                .map(mapper::toDomain)
                .map(this::includeSeats);
    }
    public Optional<Booking> findByUserIdAndIdempotencyKey(Long userId, String key) {
        return repository.findByUserIdAndIdempotencyKey(userId, key).map(mapper::toDomain).map(this::includeSeats);
    }
    public void lockIdempotencyKey(Long userId, String key) {
        lockWaitMetrics.record("idempotency", () -> jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            try (var timeout = connection.prepareStatement("SELECT set_config('lock_timeout', ?, true)")) {
                timeout.setString(1, lockTimeoutMs + "ms");
                timeout.execute();
            }
            try (var statement = connection.prepareStatement(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                statement.setString(1, userId + ":" + key);
                statement.execute();
            }
            return null;
        }));
    }
    public List<Long> findExpiredPendingIds(LocalDateTime now, int limit) {
        return repository.findExpiredPendingIds(now, org.springframework.data.domain.PageRequest.of(0, limit));
    }
    public List<Integer> findSeatNumbersForTrip(Long tripId) { return seats.findSeatNumbersByTripId(tripId); }
    public int maxSeatNumberForTrip(Long tripId) { return seats.findMaxSeatNumberByTripId(tripId); }
    public void releaseSeats(Long bookingId) { seats.deleteAllByBookingId(bookingId); }
    public List<Booking> findByUserId(Long userId) {
        return repository.findAllByUserIdOrderByBookedAtDesc(userId).stream().map(mapper::toDomain).map(this::includeSeats).toList();
    }
    private Booking includeSeats(Booking booking) {
        return booking.withSeatNumbers(seats.findSeatNumbersByBookingId(booking.getId()));
    }
}
