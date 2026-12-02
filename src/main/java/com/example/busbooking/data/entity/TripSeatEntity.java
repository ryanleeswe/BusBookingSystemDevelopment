package com.example.busbooking.data.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "trip_seats")
public class TripSeatEntity {
    @EmbeddedId
    private TripSeatId id;

    @Column(name = "booking_id", nullable = false)
    private Long bookingId;

    protected TripSeatEntity() {}

    public TripSeatEntity(Long tripId, Integer seatNo, Long bookingId) {
        this.id = new TripSeatId(tripId, seatNo);
        this.bookingId = bookingId;
    }

    public TripSeatId getId() { return id; }
    public Long getBookingId() { return bookingId; }
}
