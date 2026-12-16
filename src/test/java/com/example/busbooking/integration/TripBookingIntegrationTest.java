package com.example.busbooking.integration;

import com.example.busbooking.api.dto.booking.BookingResponse;
import com.example.busbooking.api.dto.payment.PaymentResponse;
import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.data.adapter.JdbcBookingConfirmationOutbox;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.notification.BookingConfirmationDispatcher;
import com.example.busbooking.notification.BookingConfirmationEmailListener;
import com.example.busbooking.security.JwtService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TripBookingIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired BookingService bookingService;
    @Autowired JdbcBookingConfirmationOutbox outbox;
    @Autowired TransactionTemplate transactions;
    @Autowired ObjectMapper json;

    private final String fixture = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private Long userId;
    private Long otherUserId;
    private Long adminId;
    private Long originId;
    private Long destinationId;
    private Long routeId;
    private Long vehicleId;
    private Long tripId;
    private LocalDate departureDate;

    @BeforeEach
    void seed() {
        String suffix = fixture + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        Long userRole = roleId("USER");
        Long adminRole = roleId("ADMIN");
        userId = insertUser("user_" + suffix + "@example.com", userRole);
        otherUserId = insertUser("other_" + suffix + "@example.com", userRole);
        adminId = insertUser("admin_" + suffix + "@example.com", adminRole);
        originId = insertLocation("Origin " + suffix);
        destinationId = insertLocation("Destination " + suffix);
        routeId = jdbc.queryForObject("""
                INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status)
                VALUES (?, ?, 120, 'ACTIVE') RETURNING id
                """, Long.class, originId, destinationId);
        Long operatorId = jdbc.queryForObject("""
                INSERT INTO bus_operators (name, address, phone, email, status)
                VALUES (?, 'Test address', '0900000000', ?, 'ACTIVE') RETURNING id
                """, Long.class, "Operator " + suffix, "operator_" + suffix + "@example.com");
        vehicleId = jdbc.queryForObject("""
                INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status)
                VALUES (?, ?, 'SLEEPER', 10, 'ACTIVE') RETURNING id
                """, Long.class, operatorId, ("T-" + suffix.substring(0, Math.min(17, suffix.length()))).toUpperCase());
        departureDate = LocalDate.now().plusDays(30);
        tripId = insertTrip(departureDate.atTime(8, 0), 4, "SCHEDULED");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM bookings WHERE user_id IN (?, ?, ?)", userId, otherUserId, adminId);
        jdbc.update("DELETE FROM trips WHERE route_id = ?", routeId);
        jdbc.update("DELETE FROM vehicles WHERE id = ?", vehicleId);
        jdbc.update("DELETE FROM bus_operators WHERE email LIKE ?", "operator_" + fixture + "%");
        jdbc.update("DELETE FROM routes WHERE id = ?", routeId);
        jdbc.update("DELETE FROM locations WHERE id IN (?, ?)", originId, destinationId);
        jdbc.update("DELETE FROM users WHERE id IN (?, ?, ?)", userId, otherUserId, adminId);
    }

    @Test
    @Order(1)
    void tripSearchSupportsFiltersWholeDateAndDetailedResponse() throws Exception {
        insertTrip(departureDate.atTime(23, 59), 3, "SCHEDULED");
        insertTrip(departureDate.plusDays(1).atStartOfDay(), 2, "SCHEDULED");

        MvcResult result = mvc.perform(get("/api/trips")
                        .param("originId", originId.toString())
                        .param("destinationId", destinationId.toString())
                        .param("departureDate", departureDate.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].departureTime").value(departureDate.atTime(8, 0)
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))))
                .andExpect(jsonPath("$[1].departureTime").value(departureDate.atTime(23, 59)
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))))
                .andExpect(jsonPath("$[0].route.origin").value(org.hamcrest.Matchers.startsWith("Origin " + fixture)))
                .andExpect(jsonPath("$[0].route.destination").value(org.hamcrest.Matchers.startsWith("Destination " + fixture)))
                .andExpect(jsonPath("$[0].vehicle.vehicleType").value("SLEEPER"))
                .andExpect(jsonPath("$[0].vehicle.operatorName").value(org.hamcrest.Matchers.startsWith("Operator " + fixture)))
                .andReturn();

        TripResponse[] trips = json.readValue(result.getResponse().getContentAsString(), TripResponse[].class);
        assertThat(trips[0].routeId()).isEqualTo(routeId);
        assertThat(trips[0].vehicleId()).isEqualTo(vehicleId);
    }

    @Test
    @Order(2)
    void tripSearchAndGetHandleEmptyInvalidAndMissingRequests() throws Exception {
        mvc.perform(get("/api/trips").param("originId", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
        mvc.perform(get("/api/trips").param("departureDate", "2026-02-30"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/trips").param("originId", "999999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/trips/" + (tripId + 999999)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    @Order(3)
    void bookingLifecyclePersistsValuesProtectsOwnershipAndRestoresSeats() throws Exception {
        String token = jwt.issue(userId).value();
        String body = """
                {"tripId":%d,"passengerName":"Nguyen Van A","passengerPhone":"0901234567","quantity":2}
                """.formatted(tripId);

        MvcResult created = mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tripId").value(tripId))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.unitPrice").value(150000.00))
                .andExpect(jsonPath("$.totalAmount").value(300000.00))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.bookingCode").value(org.hamcrest.Matchers.hasLength(23)))
                .andReturn();
        BookingResponse booking = json.readValue(created.getResponse().getContentAsString(), BookingResponse.class);
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(2);
        mvc.perform(get("/api/trips/{id}", tripId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableSeats").value(2))
                .andExpect(jsonPath("$.vehicle.seatCapacity").value(10));

        mvc.perform(get("/api/bookings/" + booking.id()).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(booking.id()));
        mvc.perform(get("/api/bookings/" + booking.id()).header("Authorization", "Bearer " + jwt.issue(otherUserId).value()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/bookings/" + booking.id()).header("Authorization", "Bearer " + jwt.issue(adminId).value()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/users/me/bookings").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(booking.id()));
        mvc.perform(delete("/api/bookings/" + booking.id()).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(4);
        mvc.perform(get("/api/trips/{id}", tripId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableSeats").value(4));
        mvc.perform(delete("/api/bookings/" + booking.id()).header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("BUSINESS_ERROR"));
    }

    @Test
    @Order(11)
    void concurrentReservationsBothSucceedWhenThereAreTwoSeats() throws Exception {
        jdbc.update("UPDATE trips SET available_seats = 2 WHERE id = ?", tripId);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Long> create = () -> {
            start.await(10, TimeUnit.SECONDS);
            return bookingService.create(userId, tripId, "Passenger", "0901234567", 1).getId();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Long> first = pool.submit(create);
            Future<Long> second = pool.submit(create);
            assertThat(first.get(20, TimeUnit.SECONDS)).isNotEqualTo(second.get(20, TimeUnit.SECONDS));
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isZero();
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM bookings WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId))
                    .isEqualTo(2L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(12)
    void concurrentRequestsForSameSeatAllowExactlyOneReservation() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Boolean> reserveSeatOne = () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                bookingService.create(userId, tripId, "Passenger", "0901234567", 1, List.of(1), null);
                return true;
            } catch (com.example.busbooking.domain.exception.InsufficientSeatsException conflict) {
                return false;
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(reserveSeatOne);
            Future<Boolean> second = pool.submit(reserveSeatOne);

            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM trip_seats WHERE trip_id = ? AND seat_no = 1", Long.class, tripId))
                    .isEqualTo(1L);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM bookings WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId))
                    .isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(13)
    void simulatedPaymentSuccessCallbackIsIdempotentAndConfirmsBookingOnce() throws Exception {
        long bookingId = bookingService.create(userId, tripId, "Paid passenger", "0901234567", 1).getId();
        String authorization = "Bearer " + jwt.issue(userId).value();
        mvc.perform(post("/api/bookings/{bookingId}/confirm", bookingId).header("Authorization", authorization))
                .andExpect(status().isForbidden());
        MvcResult started = mvc.perform(post("/api/bookings/{bookingId}/payments", bookingId)
                        .header("Authorization", authorization).header("Idempotency-Key", "payment-start-1"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.provider").value("SIMULATED"))
                .andExpect(jsonPath("$.status").value("PENDING")).andReturn();
        PaymentResponse payment = json.readValue(started.getResponse().getContentAsString(), PaymentResponse.class);
        MvcResult retried = mvc.perform(post("/api/bookings/{bookingId}/payments", bookingId)
                        .header("Authorization", authorization).header("Idempotency-Key", "payment-start-1"))
                .andExpect(status().isCreated()).andReturn();
        assertThat(json.readValue(retried.getResponse().getContentAsString(), PaymentResponse.class).id())
                .isEqualTo(payment.id());
        mvc.perform(post("/api/bookings/{bookingId}/payments", bookingId)
                        .header("Authorization", authorization).header("Idempotency-Key", "another-active-payment"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("PAYMENT_CONFLICT"));
        mvc.perform(get("/api/payments/{paymentId}", payment.id())
                        .header("Authorization", "Bearer " + jwt.issue(otherUserId).value()))
                .andExpect(status().isForbidden());

        CyclicBarrier callbackStart = new CyclicBarrier(2);
        Callable<Integer> successCallback = () -> {
            callbackStart.await(10, TimeUnit.SECONDS);
            return mvc.perform(post("/api/payments/{paymentId}/simulate-callback", payment.id())
                            .header("Authorization", authorization).contentType(APPLICATION_JSON)
                            .content("{\"outcome\":\"SUCCESS\"}"))
                    .andReturn().getResponse().getStatus();
        };
        ExecutorService callbackPool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> firstCallback = callbackPool.submit(successCallback);
            Future<Integer> secondCallback = callbackPool.submit(successCallback);
            assertThat(List.of(firstCallback.get(20, TimeUnit.SECONDS), secondCallback.get(20, TimeUnit.SECONDS)))
                    .containsOnly(200);
        } finally {
            callbackPool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class, bookingId))
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_confirmation_outbox WHERE booking_id = ?",
                Long.class, bookingId)).isEqualTo(1L);

        mvc.perform(delete("/api/bookings/{bookingId}", bookingId).header("Authorization", authorization))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, payment.id()))
                .isEqualTo("REFUNDED");
    }

    @Test
    @Order(14)
    void failedPaymentCallbackIsIdempotentAndDoesNotConfirmBooking() throws Exception {
        long bookingId = bookingService.create(userId, tripId, "Unpaid passenger", "0901234567", 1).getId();
        String authorization = "Bearer " + jwt.issue(userId).value();
        MvcResult started = mvc.perform(post("/api/bookings/{bookingId}/payments", bookingId)
                        .header("Authorization", authorization).header("Idempotency-Key", "payment-start-fail"))
                .andExpect(status().isCreated()).andReturn();
        PaymentResponse payment = json.readValue(started.getResponse().getContentAsString(), PaymentResponse.class);
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/payments/{paymentId}/simulate-callback", payment.id())
                            .header("Authorization", authorization).contentType(APPLICATION_JSON)
                            .content("{\"outcome\":\"FAILURE\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        }
        assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class, bookingId))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(3);
        mvc.perform(post("/api/payments/{paymentId}/simulate-callback", payment.id())
                        .header("Authorization", authorization).contentType(APPLICATION_JSON)
                        .content("{\"outcome\":\"SUCCESS\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("PAYMENT_CONFLICT"));
    }

    @Test
    @Order(4)
    void bookingRejectsMissingInvalidAuthValidationAndInsufficientSeats() throws Exception {
        String body = """
                {"tripId":%d,"passengerName":"A","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);
        mvc.perform(post("/api/bookings").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bookings").header("Authorization", "Bearer invalid")
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + jwt.issue(userId).value())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(APPLICATION_JSON).content(body.replace("\"quantity\":1", "\"quantity\":0")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        String tooMany = body.replace("\"quantity\":1", "\"quantity\":5");
        mvc.perform(post("/api/bookings").header("Authorization", "Bearer " + jwt.issue(userId).value())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(APPLICATION_JSON).content(tooMany))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("INSUFFICIENT_SEATS"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE trip_id = ?", Long.class, tripId)).isZero();
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(4);
    }

    @Test
    @Order(5)
    void concurrentRequestsCannotOversellSeats() throws Exception {
        jdbc.update("UPDATE trips SET available_seats = 1 WHERE id = ?", tripId);
        String body = """
                {"tripId":%d,"passengerName":"Concurrent","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> request = () -> mvc.perform(post("/api/bookings")
                            .header("Authorization", "Bearer " + jwt.issue(userId).value())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(APPLICATION_JSON).content(body))
                    .andReturn().getResponse().getStatus();
            Future<Integer> first = pool.submit(request);
            Future<Integer> second = pool.submit(request);
            int firstStatus = first.get(20, TimeUnit.SECONDS);
            int secondStatus = second.get(20, TimeUnit.SECONDS);
            assertNotEquals(firstStatus, secondStatus);
            assertThat(java.util.List.of(firstStatus, secondStatus))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE trip_id = ?", Long.class, tripId)).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(9)
    void concurrentCancellationRetriesAndBookingPreserveSeatBalance() throws Exception {
        long bookingId = bookingService.create(userId, tripId, "Original", "0901234567", 1).getId();
        String authorization = "Bearer " + jwt.issue(userId).value();
        String body = """
                {"tripId":%d,"passengerName":"New","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);
        CyclicBarrier start = new CyclicBarrier(3);
        Callable<Integer> cancel = () -> {
            start.await(10, TimeUnit.SECONDS);
            return mvc.perform(delete("/api/bookings/{id}", bookingId).header("Authorization", authorization))
                    .andReturn().getResponse().getStatus();
        };
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<Integer> first = pool.submit(cancel);
            Future<Integer> retry = pool.submit(cancel);
            Future<Integer> create = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return mvc.perform(post("/api/bookings").header("Authorization", authorization)
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(APPLICATION_JSON).content(body))
                        .andReturn().getResponse().getStatus();
            });
            assertThat(java.util.List.of(first.get(20, TimeUnit.SECONDS), retry.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 400);
            assertThat(create.get(20, TimeUnit.SECONDS)).isEqualTo(201);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isEqualTo(3);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM bookings WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId))
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(10)
    void concurrentBookingRetriesReuseBookingAndRejectChangedPayload() throws Exception {
        String authorization = "Bearer " + jwt.issue(userId).value();
        String body = """
                {"tripId":%d,"passengerName":"Retry","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<String> request = () -> {
            start.await(10, TimeUnit.SECONDS);
            return mvc.perform(post("/api/bookings").header("Authorization", authorization)
                            .header("Idempotency-Key", "booking-retry").contentType(APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = pool.submit(request);
            Future<String> retry = pool.submit(request);
            assertThat(retry.get(20, TimeUnit.SECONDS)).isEqualTo(first.get(20, TimeUnit.SECONDS));
            mvc.perform(post("/api/bookings").header("Authorization", authorization)
                            .header("Idempotency-Key", "booking-retry").contentType(APPLICATION_JSON)
                            .content(body.replace("Retry", "Different passenger")))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_CONFLICT"));
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE trip_id = ?", Long.class, tripId))
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(15)
    void sameIdempotencyKeyIsIndependentForEachUser() throws Exception {
        String key = "shared-key";
        BookingResponse first = bookWithKey(userId, key);
        BookingResponse second = bookWithKey(otherUserId, key);

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(bookWithKey(userId, key)).isEqualTo(first);
        assertThat(bookWithKey(otherUserId, key)).isEqualTo(second);

        assertSingleBookingForUser(userId, key, first.id());
        assertSingleBookingForUser(otherUserId, key, second.id());
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(2);
    }

    @Test
    @Order(16)
    void retryAfterCancellationReturnsCancelledBookingWithoutReservingSeatsAgain() throws Exception {
        String key = "retry-after-cancel";
        BookingResponse original = bookWithKey(userId, key);
        mvc.perform(delete("/api/bookings/{id}", original.id())
                        .header("Authorization", "Bearer " + jwt.issue(userId).value()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        BookingResponse retry = bookWithKey(userId, key);
        assertThat(retry.id()).isEqualTo(original.id());
        assertThat(retry.bookingCode()).isEqualTo(original.bookingCode());
        assertThat(retry.status()).isEqualTo(BookingStatus.CANCELLED);
        assertSingleBookingForUser(userId, key, original.id());
        assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class, original.id()))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(4);
    }

    @Test
    @Order(6)
    void bookingSaveFailureRollsBackSeatReservation() {
        assertThatThrownBy(() -> bookingService.create(
                userId, tripId, " ", "0901234567", 1))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE trip_id = ?", Long.class, tripId))
                .isZero();
    }

    @Test
    @Order(7)
    void rollingBackBookingAlsoRollsBackConfirmationEvent() {
        String key = "rollback-retry";
        long bookingId = transactions.execute(status -> {
            long id = bookingService.create(userId, tripId, "Passenger", "0901234567", 1, null, key).getId();
            bookingService.confirm(userId, false, id);
            assertThat(pendingConfirmation(id)).isEqualTo(1);
            assertThat(bookingIdsForKey(userId, key)).containsExactly(id);
            status.setRollbackOnly();
            return id;
        });

        assertThat(pendingConfirmation(bookingId)).isZero();
        assertThat(bookingIdsForKey(userId, key)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE id = ?", Long.class, bookingId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(4);

        var retry = bookingService.create(userId, tripId, "Passenger", "0901234567", 1, null, key);
        bookingService.confirm(userId, false, retry.getId());
        assertSingleBookingForUser(userId, key, retry.getId());
        assertThat(pendingConfirmation(retry.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                .isEqualTo(3);
    }

    @Test
    @Order(8)
    void sendsCommittedConfirmationOutsideTransactionAndRetriesMailFailure() {
        var booking = bookingService.create(userId, tripId, "Passenger", "0901234567", 1);
        bookingService.confirm(userId, false, booking.getId());
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
        JavaMailSender sender = mock(JavaMailSender.class);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            SimpleMailMessage message = call.getArgument(0);
            assertThat(message.getTo()).containsExactly(email);
            assertThat(message.getText()).contains(booking.getBookingCode());
            throw new MailSendException("temporary SMTP failure");
        }).doNothing().when(sender).send(any(SimpleMailMessage.class));
        var dispatcher = new BookingConfirmationDispatcher(outbox,
                new BookingConfirmationEmailListener(sender, "noreply@example.com"));

        dispatcher.dispatch();
        dispatcher.dispatch();
        verify(sender).send(any(SimpleMailMessage.class));
        assertThat(pendingConfirmation(booking.getId())).isEqualTo(1);

        jdbc.update("UPDATE booking_confirmation_outbox SET available_at = now() WHERE booking_id = ?", booking.getId());
        dispatcher.dispatch();
        dispatcher.dispatch();
        verify(sender, times(2)).send(any(SimpleMailMessage.class));
        assertThat(pendingConfirmation(booking.getId())).isZero();
    }

    private BookingResponse bookWithKey(Long ownerId, String key) throws Exception {
        String body = """
                {"tripId":%d,"passengerName":"Passenger","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);
        MvcResult result = mvc.perform(post("/api/bookings")
                        .header("Authorization", "Bearer " + jwt.issue(ownerId).value())
                        .header("Idempotency-Key", key)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readValue(result.getResponse().getContentAsString(), BookingResponse.class);
    }

    private void assertSingleBookingForUser(Long ownerId, String key, long bookingId) {
        assertThat(jdbc.queryForList("SELECT id FROM bookings WHERE trip_id = ? AND user_id = ?",
                Long.class, tripId, ownerId)).containsExactly(bookingId);
        assertThat(bookingIdsForKey(ownerId, key)).containsExactly(bookingId);
    }

    private List<Long> bookingIdsForKey(Long ownerId, String key) {
        return jdbc.queryForList("SELECT id FROM bookings WHERE user_id = ? AND idempotency_key = ?",
                Long.class, ownerId, key);
    }

    private long pendingConfirmation(long bookingId) {
        return jdbc.queryForObject("SELECT count(*) FROM booking_confirmation_outbox WHERE booking_id = ?",
                Long.class, bookingId);
    }

    private Long roleId(String name) {
        return jdbc.queryForObject("SELECT id FROM roles WHERE name = ?", Long.class, name);
    }

    private Long insertUser(String email, Long roleId) {
        return jdbc.queryForObject("""
                INSERT INTO users (full_name, email, password, phone, role_id, status, email_verified)
                VALUES (?, ?, 'test-hash', '0900000000', ?, 'ACTIVE', TRUE) RETURNING id
                """, Long.class, email, email, roleId);
    }

    private Long insertLocation(String name) {
        return jdbc.queryForObject("""
                INSERT INTO locations (name, province, address)
                VALUES (?, 'Test Province', ?) RETURNING id
                """, Long.class, name, name + " address");
    }

    private Long insertTrip(LocalDateTime departure, int seats, String status) {
        return jdbc.queryForObject("""
                INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, routeId, vehicleId, departure, departure.plusHours(2),
                new BigDecimal("150000.00"), seats, status);
    }
}
