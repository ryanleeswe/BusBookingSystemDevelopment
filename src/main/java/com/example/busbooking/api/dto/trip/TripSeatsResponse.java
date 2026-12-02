package com.example.busbooking.api.dto.trip;

import java.util.List;

public record TripSeatsResponse(Long tripId, int capacity, List<Integer> availableSeatNumbers) {
    public TripSeatsResponse {
        availableSeatNumbers = List.copyOf(availableSeatNumbers);
    }
}
