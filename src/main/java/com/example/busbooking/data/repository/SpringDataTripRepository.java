
package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.TripEntity;
import com.example.busbooking.domain.model.Trip;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface SpringDataTripRepository
        extends JpaRepository<TripEntity, Long> {

    String TRIP_DETAILS = """
        SELECT new com.example.busbooking.domain.model.Trip(
            t.id, t.routeId, t.vehicleId, t.departureTime, t.arrivalTime, t.price, t.availableSeats, t.status,
            new com.example.busbooking.domain.model.RouteSummary(
                origin.name, destination.name, r.estimatedDurationMinutes),
            new com.example.busbooking.domain.model.VehicleSummary(
                v.vehicleType, v.seatCapacity, op.name))
        FROM TripEntity t
        JOIN t.route r
        JOIN r.origin origin
        JOIN r.destination destination
        JOIN t.vehicle v
        JOIN v.operator op
        """;

    @Query("""
        SELECT t FROM TripEntity t
        JOIN FETCH t.route r
        JOIN FETCH r.origin
        JOIN FETCH r.destination
        JOIN FETCH t.vehicle v
        JOIN FETCH v.operator
        WHERE (:skipRoute = true OR t.routeId = :routeId)
          AND (:skipStatus = true OR t.status = :status)
          AND (:skipDate = true OR (t.departureTime >= :start AND t.departureTime < :end))
        ORDER BY t.departureTime ASC, t.id ASC
        """)
    List<TripEntity> findForAdmin(Long routeId, com.example.busbooking.domain.enums.TripStatus status,
                                  LocalDateTime start, LocalDateTime end,
                                  boolean skipRoute, boolean skipStatus, boolean skipDate);

    @Query(value = """
        SELECT t FROM TripEntity t
        JOIN FETCH t.route r
        JOIN FETCH r.origin
        JOIN FETCH r.destination
        JOIN FETCH t.vehicle v
        JOIN FETCH v.operator
        WHERE (:skipRoute = true OR t.routeId = :routeId)
          AND (:skipStatus = true OR t.status = :status)
          AND (:skipDate = true OR (t.departureTime >= :start AND t.departureTime < :end))
        ORDER BY t.departureTime ASC, t.id ASC
        """,
        countQuery = """
        SELECT COUNT(t) FROM TripEntity t
        WHERE (:skipRoute = true OR t.routeId = :routeId)
          AND (:skipStatus = true OR t.status = :status)
          AND (:skipDate = true OR (t.departureTime >= :start AND t.departureTime < :end))
        """)
    Page<TripEntity> findForAdminPage(
            @Param("routeId") Long routeId,
            @Param("status") com.example.busbooking.domain.enums.TripStatus status,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("skipRoute") boolean skipRoute,
            @Param("skipStatus") boolean skipStatus,
            @Param("skipDate") boolean skipDate,
            Pageable pageable);

    default List<Trip> search(
            Long originId,
            Long destinationId,
            LocalDateTime departureDate,
            LocalDateTime departureDateEnd
    ) {
        if ((departureDate == null) != (departureDateEnd == null)) {
            throw new IllegalArgumentException(
                    "Departure date range must have both bounds"
            );
        }

        return searchFiltered(
                originId,
                destinationId,
                departureDate,
                departureDateEnd,
                originId == null,
                destinationId == null,
                departureDate == null
        );
    }

    @Query(TRIP_DETAILS + """
        WHERE (:skipOrigin = true OR r.origin.id = :originId)
          AND (:skipDestination = true OR r.destination.id = :destinationId)
          AND (
              :skipDate = true
              OR (
                  t.departureTime >= :departureDate
                  AND t.departureTime < :departureDateEnd
              )
          )
        ORDER BY t.departureTime ASC
        """)
    List<Trip> searchFiltered(
            @Param("originId") Long originId,
            @Param("destinationId") Long destinationId,
            @Param("departureDate") LocalDateTime departureDate,
            @Param("departureDateEnd") LocalDateTime departureDateEnd,
            @Param("skipOrigin") boolean skipOrigin,
            @Param("skipDestination") boolean skipDestination,
            @Param("skipDate") boolean skipDate
    );

    @Query(value = """
        SELECT t
        FROM TripEntity t
        JOIN FETCH t.route r
        JOIN FETCH r.origin
        JOIN FETCH r.destination
        JOIN FETCH t.vehicle v
        JOIN FETCH v.operator
        WHERE (:skipOrigin = true OR r.origin.id = :originId)
          AND (:skipDestination = true OR r.destination.id = :destinationId)
          AND (:skipDate = true OR (t.departureTime >= :departureDate AND t.departureTime < :departureDateEnd))
        ORDER BY t.departureTime ASC, t.id ASC
        """,
        countQuery = """
        SELECT COUNT(t)
        FROM TripEntity t
        JOIN t.route r
        WHERE (:skipOrigin = true OR r.origin.id = :originId)
          AND (:skipDestination = true OR r.destination.id = :destinationId)
          AND (:skipDate = true OR (t.departureTime >= :departureDate AND t.departureTime < :departureDateEnd))
        """)
    Page<TripEntity> searchPage(
            @Param("originId") Long originId,
            @Param("destinationId") Long destinationId,
            @Param("departureDate") LocalDateTime departureDate,
            @Param("departureDateEnd") LocalDateTime departureDateEnd,
            @Param("skipOrigin") boolean skipOrigin,
            @Param("skipDestination") boolean skipDestination,
            @Param("skipDate") boolean skipDate,
            Pageable pageable
    );

    @Query(TRIP_DETAILS + """
        WHERE t.id = :tripId
        """)
    Optional<Trip> findDetailedById(
            @Param("tripId") Long tripId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    // Lock the root row before loading associations. A joined locking query can lose the row
    // during PostgreSQL's recheck if a concurrent update changes its vehicle foreign key.
    @Query("""
        SELECT t
        FROM TripEntity t
        WHERE t.id = :tripId
        """)
    Optional<TripEntity> findByIdForUpdate(
            @Param("tripId") Long tripId
    );

    @Modifying
    @Query("""
        UPDATE TripEntity t
        SET t.availableSeats = t.availableSeats + :seatDelta
        WHERE t.id = :tripId
          AND t.availableSeats + :seatDelta >= 0
        """)
    int updateAvailableSeats(
            @Param("tripId") Long tripId,
            @Param("seatDelta") int seatDelta
    );
}
