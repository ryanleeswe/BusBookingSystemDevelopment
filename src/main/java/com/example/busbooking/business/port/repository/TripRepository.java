package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.business.command.PageQuery;
import com.example.busbooking.business.result.PageResult;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface TripRepository {
    List<Trip> findForAdmin(Long routeId, com.example.busbooking.domain.enums.TripStatus status, LocalDate departureDate);

    PageResult<Trip> findForAdminPage(Long routeId, com.example.busbooking.domain.enums.TripStatus status,
                                      LocalDate departureDate, PageQuery pageQuery);

    Trip save(Trip trip);

    List<Trip> search(
            Long originId,
            Long destinationId,
            LocalDate departureDate
    );

    PageResult<Trip> searchPage(Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery);

    Optional<Trip> findById(Long tripId);

    Optional<Trip> findByIdForUpdate(Long tripId);

    boolean updateAvailableSeats(Long tripId, int seatDelta);
}
