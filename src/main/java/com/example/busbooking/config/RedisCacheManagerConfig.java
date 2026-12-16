package com.example.busbooking.config;

import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.business.result.PageResult;
import com.example.busbooking.domain.model.Location;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JavaType;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Configuration
@ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis", matchIfMissing = true)
public class RedisCacheManagerConfig {
    @Bean
    RedisCacheManager redisCacheManager(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        JavaType locationsType = objectMapper.getTypeFactory()
                .constructCollectionType(List.class, Location.class);
        JavaType pagedTripsType = objectMapper.getTypeFactory()
                .constructParametricType(PageResult.class, TripResponse.class);

        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .disableCachingNullValues()
                .computePrefixWith(cacheName -> "busbooking:v1:" + cacheName + "::")
                .serializeKeysWith(SerializationPair.fromSerializer(new StringRedisSerializer()));

        RedisCacheConfiguration locations = defaults
                .entryTtl(Duration.ofMinutes(10))
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new JacksonJsonRedisSerializer<>(objectMapper, locationsType)));
        RedisCacheConfiguration trips = defaults
                .entryTtl(Duration.ofSeconds(15))
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new JacksonJsonRedisSerializer<>(objectMapper, pagedTripsType)));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(Map.of(
                        CacheNames.LOCATION_SEARCH, locations,
                        CacheNames.TRIP_SEARCH, trips))
                .transactionAware()
                .build();
    }
}
