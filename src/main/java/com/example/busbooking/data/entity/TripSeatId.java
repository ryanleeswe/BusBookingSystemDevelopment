package com.example.busbooking.data.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

@Embeddable
public class TripSeatId implements Serializable {
    @Column(name = "trip_id")
    private Long tripId;
    @Column(name = "seat_no")
    private Integer seatNo;

    protected TripSeatId() {}

    public TripSeatId(Long tripId, Integer seatNo) {
        this.tripId = tripId;
        this.seatNo = seatNo;
    }

    public Long getTripId() { return tripId; }
    public Integer getSeatNo() { return seatNo; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TripSeatId that)) return false;
        return Objects.equals(tripId, that.tripId) && Objects.equals(seatNo, that.seatNo);
    }
    @Override public int hashCode() { return Objects.hash(tripId, seatNo); }
}
