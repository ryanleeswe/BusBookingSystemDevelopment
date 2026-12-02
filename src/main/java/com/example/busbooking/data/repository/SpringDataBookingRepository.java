package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.BookingEntity;
import com.example.busbooking.domain.enums.BookingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

public interface SpringDataBookingRepository extends JpaRepository<BookingEntity, Long> {
    @Query("SELECT COALESCE(SUM(b.quantity), 0) FROM BookingEntity b WHERE b.tripId = :tripId " +
            "AND (b.status = :confirmedStatus OR b.status = :pendingStatus)")
    long countSeats(@Param("tripId") Long tripId, @Param("confirmedStatus") BookingStatus confirmedStatus,
                    @Param("pendingStatus") BookingStatus pendingStatus);

    @Query("""
        SELECT b FROM BookingEntity b
        WHERE (:skipUser = true OR b.userId = :userId)
          AND (:skipTrip = true OR b.tripId = :tripId)
          AND (:skipStatus = true OR b.status = :status)
        ORDER BY b.bookedAt DESC, b.id DESC
        """)
    List<BookingEntity> findForAdmin(Long userId, Long tripId, BookingStatus status,
                                     boolean skipUser, boolean skipTrip, boolean skipStatus);
    Optional<BookingEntity> findByIdAndUserId(Long id, Long userId);
    Optional<BookingEntity> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);
    List<BookingEntity> findAllByUserIdOrderByBookedAtDesc(Long userId);

    @Query("SELECT b.id FROM BookingEntity b WHERE b.status = com.example.busbooking.domain.enums.BookingStatus.PENDING " +
            "AND b.expiresAt <= :now ORDER BY b.expiresAt, b.id")
    List<Long> findExpiredPendingIds(@Param("now") LocalDateTime now, org.springframework.data.domain.Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM BookingEntity b WHERE b.id = :id")
    Optional<BookingEntity> findByIdForUpdate(@Param("id") Long id);

}
