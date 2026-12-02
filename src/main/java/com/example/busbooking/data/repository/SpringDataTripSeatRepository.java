package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.TripSeatEntity;
import com.example.busbooking.data.entity.TripSeatId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface SpringDataTripSeatRepository extends JpaRepository<TripSeatEntity, TripSeatId> {
    @Query("SELECT s.id.seatNo FROM TripSeatEntity s WHERE s.id.tripId = :tripId ORDER BY s.id.seatNo")
    List<Integer> findSeatNumbersByTripId(@Param("tripId") Long tripId);

    @Query("SELECT COALESCE(MAX(s.id.seatNo), 0) FROM TripSeatEntity s WHERE s.id.tripId = :tripId")
    int findMaxSeatNumberByTripId(@Param("tripId") Long tripId);

    @Query("SELECT s.id.seatNo FROM TripSeatEntity s WHERE s.bookingId = :bookingId ORDER BY s.id.seatNo")
    List<Integer> findSeatNumbersByBookingId(@Param("bookingId") Long bookingId);

    void deleteAllByBookingId(Long bookingId);
}
