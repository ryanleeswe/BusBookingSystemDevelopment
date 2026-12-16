package com.example.busbooking.api.controller;

import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.api.dto.trip.TripSeatsResponse;
import com.example.busbooking.api.headers.PaginationHeaders;
import com.example.busbooking.api.mapper.TripDtoMapper;
import com.example.busbooking.api.service.TripSearchReadCache;
import com.example.busbooking.business.command.PageQuery;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.domain.model.Trip;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/trips")
public class TripController {

    private final TripService tripService;
    private final TripDtoMapper tripDtoMapper;
    private final TripSearchReadCache tripSearchReadCache;

    public TripController(
            TripService tripService,
            TripDtoMapper tripDtoMapper,
            TripSearchReadCache tripSearchReadCache) {
        this.tripService = tripService;
        this.tripDtoMapper = tripDtoMapper;
        this.tripSearchReadCache = tripSearchReadCache;
    }

    @GetMapping
    @Operation(summary = "Search trips with database pagination")
    @ApiResponse(responseCode = "200", description = "Trip list with pagination metadata in response headers",
            headers = {
                    @Header(name = "X-Page-Number", description = "Zero-based page index", schema = @Schema(type = "integer")),
                    @Header(name = "X-Page-Size", description = "Requested page size", schema = @Schema(type = "integer")),
                    @Header(name = "X-Total-Elements", description = "Total matching trips", schema = @Schema(type = "integer", format = "int64")),
                    @Header(name = "X-Total-Pages", description = "Total pages; zero when there are no matches", schema = @Schema(type = "integer", format = "int64")),
                    @Header(name = "X-First-Page", description = "Whether this is the first page", schema = @Schema(type = "boolean")),
                    @Header(name = "X-Last-Page", description = "Whether this is the last page", schema = @Schema(type = "boolean"))
            })
    public ResponseEntity<List<TripResponse>> searchTrips(
            @RequestParam(required = false) Long originId,
            @RequestParam(required = false) Long destinationId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate departureDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        var result = tripSearchReadCache.search(
                originId, destinationId, departureDate, new PageQuery(page, size));
        List<TripResponse> responses = result.content();

        HttpHeaders headers = PaginationHeaders.from(result);
        return new ResponseEntity<>(responses, headers, HttpStatus.OK);
    }

    @GetMapping("/{tripId}")
    public ResponseEntity<TripResponse> getTripById(
            @PathVariable Long tripId) {

        Trip trip = tripService.getTripById(tripId);

        return ResponseEntity.ok(
                tripDtoMapper.toResponse(trip)
        );
    }

    @GetMapping("/{tripId}/seats")
    public ResponseEntity<TripSeatsResponse> getAvailableSeats(@PathVariable Long tripId) {
        Trip trip = tripService.getTripById(tripId);
        int capacity = trip.getVehicle() == null ? 0 : trip.getVehicle().seatCapacity();
        return ResponseEntity.ok(new TripSeatsResponse(tripId, capacity,
                tripService.availableSeatNumbers(trip)));
    }
}
