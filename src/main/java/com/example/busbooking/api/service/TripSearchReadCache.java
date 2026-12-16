package com.example.busbooking.api.service;

import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.api.mapper.TripDtoMapper;
import com.example.busbooking.business.command.PageQuery;
import com.example.busbooking.business.result.PageResult;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.config.CacheNames;
import com.example.busbooking.domain.model.Trip;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
@Service
public class TripSearchReadCache {
    private final TripService tripService;
    private final TripDtoMapper mapper;

    public TripSearchReadCache(TripService tripService, TripDtoMapper mapper) {
        this.tripService = tripService;
        this.mapper = mapper;
    }

    @Cacheable(cacheNames = CacheNames.TRIP_SEARCH,
            key = "T(java.util.Objects).toString(#p0, '_') + ':'"
                    + " + T(java.util.Objects).toString(#p1, '_') + ':'"
                    + " + T(java.util.Objects).toString(#p2, '_') + ':'"
                    + " + #p3.page() + ':' + #p3.size()")
    public PageResult<TripResponse> search(
            Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery) {
        PageResult<Trip> result = tripService.searchTrips(originId, destinationId, departureDate, pageQuery);
        List<TripResponse> content = result.content().stream()
                .map(mapper::toResponse)
                .toList();
        return new PageResult<>(content, result.page(), result.size(), result.totalElements());
    }
}
