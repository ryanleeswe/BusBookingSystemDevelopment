package com.example.busbooking.api.service;

import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.api.mapper.TripDtoMapper;
import com.example.busbooking.business.command.SaveLocationCommand;
import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.business.service.LocationService;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.config.CacheNames;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.Trip;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(ReadCacheTest.CacheTestConfig.class)
class ReadCacheTest {
    private static final LocalDate DATE = LocalDate.of(2027, 1, 15);

    @jakarta.annotation.Resource
    private LocationService locationService;

    @jakarta.annotation.Resource
    private TripSearchReadCache tripSearchReadCache;

    @jakarta.annotation.Resource
    private LocationRepository locationRepository;

    @jakarta.annotation.Resource
    private TripService tripService;

    @jakarta.annotation.Resource
    private TripDtoMapper tripDtoMapper;

    @jakarta.annotation.Resource
    private CacheManager cacheManager;

    @BeforeEach
    void clearCaches() {
        cacheManager.getCache(CacheNames.LOCATION_SEARCH).clear();
        cacheManager.getCache(CacheNames.TRIP_SEARCH).clear();
        reset(locationRepository, tripService, tripDtoMapper);
    }

    @Test
    void locationSearchUsesCacheAndCreateEvictsLocationAndTripSearches() {
        Location location = new Location(1L, "Hanoi", "Hanoi", "Center");
        when(locationRepository.search("Han")).thenReturn(List.of(location));
        when(locationRepository.existsByIdentity("Danang", "Danang", "Center", null)).thenReturn(false);
        when(locationRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        assertEquals(List.of(location), locationService.search("Han"));
        assertEquals(List.of(location), locationService.search("Han"));
        verify(locationRepository, times(1)).search("Han");

        Trip trip = scheduledTrip(4);
        TripResponse response = tripResponse(4);
        when(tripService.searchTrips(1L, 2L, DATE)).thenReturn(List.of(trip));
        when(tripDtoMapper.toResponse(trip)).thenReturn(response);
        tripSearchReadCache.search(1L, 2L, DATE);
        tripSearchReadCache.search(1L, 2L, DATE);
        verify(tripService, times(1)).searchTrips(1L, 2L, DATE);

        locationService.create(new SaveLocationCommand("Danang", "Danang", "Center"));

        assertEquals(List.of(location), locationService.search("Han"));
        tripSearchReadCache.search(1L, 2L, DATE);
        verify(locationRepository, times(2)).search("Han");
        verify(tripService, times(2)).searchTrips(1L, 2L, DATE);
    }

    @Test
    void tripSearchCacheSeparatesSearchCriteria() {
        Trip firstTrip = scheduledTrip(4);
        Trip secondTrip = scheduledTrip(3);
        when(tripService.searchTrips(1L, 2L, DATE)).thenReturn(List.of(firstTrip));
        when(tripService.searchTrips(1L, 3L, DATE)).thenReturn(List.of(secondTrip));
        when(tripDtoMapper.toResponse(firstTrip)).thenReturn(tripResponse(4));
        when(tripDtoMapper.toResponse(secondTrip)).thenReturn(tripResponse(3));

        tripSearchReadCache.search(1L, 2L, DATE);
        tripSearchReadCache.search(1L, 2L, DATE);
        tripSearchReadCache.search(1L, 3L, DATE);

        verify(tripService, times(1)).searchTrips(1L, 2L, DATE);
        verify(tripService, times(1)).searchTrips(1L, 3L, DATE);
    }

    private Trip scheduledTrip(int availableSeats) {
        LocalDateTime departure = DATE.atStartOfDay().plusHours(8);
        return new Trip(1L, 1L, 1L, departure, departure.plusHours(4),
                new BigDecimal("100000"), availableSeats, TripStatus.SCHEDULED);
    }

    private TripResponse tripResponse(int availableSeats) {
        return new TripResponse(1L, 1L, 1L, null, null, null, null, null, null,
                DATE.atStartOfDay().plusHours(8), DATE.atStartOfDay().plusHours(12),
                new BigDecimal("100000"), availableSeats, TripStatus.SCHEDULED);
    }

    @Configuration
    @EnableCaching
    static class CacheTestConfig {
        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager(CacheNames.LOCATION_SEARCH, CacheNames.TRIP_SEARCH);
        }

        @Bean
        LocationRepository locationRepository() {
            return mock(LocationRepository.class);
        }

        @Bean
        TripService tripService() {
            return mock(TripService.class);
        }

        @Bean
        TripDtoMapper tripDtoMapper() {
            return mock(TripDtoMapper.class);
        }

        @Bean
        LocationService locationService(LocationRepository repository) {
            return new LocationService(repository);
        }

        @Bean
        TripSearchReadCache tripSearchReadCache(TripService service, TripDtoMapper mapper) {
            return new TripSearchReadCache(service, mapper);
        }
    }
}
