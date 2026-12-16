# Bus Booking System - Nền tảng đặt vé xe khách trực tuyến

## 1. Tổng quan đề tài

### 1.1. Bối cảnh

Hiện nay, nhu cầu di chuyển bằng xe khách rất phổ biến. Tuy nhiên, việc quản lý thông tin chuyến xe, lịch trình, số ghế còn trống và đặt vé vẫn có thể gặp nhiều bất tiện nếu được thực hiện thông qua các phương thức thủ công (phương thức truyền thống).

Về phía khách hàng, khó khăn trong việc tìm kiếm chuyến xe phù hợp và kiểm tra tình trạng ghế có thể mất nhiều thời gian, mất thời gian đi lại đến quầy để đặt vé.

Về phía nhà xe, việc quản lý chuyến xe, số lượng vé và thông tin hành khách cần đảm bảo tính chính xác, đặc biệt khi có nhiều yêu cầu đặt vé cùng lúc.

Vì vậy, hệ thống quản lý đặt vé xe khách trực tuyến được xây dựng nhằm cung cấp một nền tảng tập trung để người dùng tìm kiếm chuyến xe và thực hiện đặt vé, đồng thời hỗ trợ quản trị viên quản lý các dữ liệu cơ bản của hệ thống.

### 1.2. Vấn đề

Hệ thống tập trung giải quyết các vấn đề chính sau:

* Người dùng khó tìm kiếm và so sánh các chuyến xe phù hợp với nhu cầu di chuyển.
* Thông tin về tuyến đường, thời gian khởi hành, giá vé và số ghế còn trống cần được quản lý tập trung.
* Việc đặt vé thủ công gây khó khăn trong việc quản lý thông tin hành khách và số lượng vé.
* Số lượng ghế còn trống cần được cập nhật sau khi có booking.
* Người dùng cần có khả năng theo dõi các booking đã thực hiện.
* Quản trị viên cần có khả năng quản lý dữ liệu của hệ thống.

## 2. Chức năng và phạm vi pha 1

| Đối tượng | Chức năng chính |
|---|---|
| **Khách** | Tìm kiếm/xem chuyến xe, xem địa điểm, đăng ký và xác minh email bằng OTP |
| **USER** | Đăng nhập, cập nhật hồ sơ, đặt vé, xem lịch sử và hủy booking của mình |
| **ADMIN** | Quản lý nhà xe, phương tiện, địa điểm, tuyến đường, chuyến xe và tra cứu booking |
| **SUPER_ADMIN** | Có quyền của ADMIN và được nâng/hạ vai trò `USER` ↔ `ADMIN` |


## 3. Kiến trúc, công nghệ và tổ chức mã nguồn

BusBooking là **modular monolith**, kết hợp **Layered Architecture** với **Ports và Adapters**. Controller tiếp nhận HTTP; Business xử lý nghiệp vụ qua các interface (*ports*); adapter hiện thực truy cập dữ liệu, bảo mật và gửi email.

```mermaid
flowchart LR
    Client[Client / Postman] --> Security[Spring Security]
    Security --> API[Controller / DTO]
    API --> Business[Business Services]
    Business --> Domain[Domain]
    Business --> Ports[Outbound Ports]
    Adapter[Infrastructure Adapters] -.->|implements| Ports
    Adapter --> DB[(PostgreSQL)]
    Adapter --> SMTP[SMTP / Mailpit]
```

```text
src/main/java/com/example/busbooking/
├── api/           # Controllers, DTOs, mappers, validation
├── business/      # Services, commands, ports, results
├── domain/        # Models, enums, business exceptions
├── data/          # JPA entities, repositories, adapters, mappers
├── security/      # JWT, BCrypt, HMAC OTP, rate limiting
├── notification/  # SMTP email adapter
├── config/        # Cấu hình ứng dụng
└── exception/     # Chuẩn hóa lỗi HTTP
```

| Thành phần | Công nghệ và cách sử dụng |
|---|---|
| Backend | **Java 21, Spring Boot**, build/chạy bằng Maven Wrapper |
| Cache | **Redis** cache địa điểm và tìm chuyến; TTL có giới hạn, xóa cache sau commit khi dữ liệu liên quan đổi |
| Database | **PostgreSQL + Spring Data JPA**; **Flyway V1–V22** quản lý phiên bản schema |
| Bảo mật | **Spring Security, JWT, BCrypt**, email OTP; phân quyền theo vai trò |
| Tích hợp | **SMTP** gửi OTP; **Mailpit** hỗ trợ kiểm tra email khi phát triển |
| API và kiểm thử | REST/JSON, Springdoc OpenAPI/Swagger, JUnit, Mockito, Locust |
| Môi trường | Có thể dùng Docker cho PostgreSQL/Mailpit; cách chạy container phụ thuộc cấu hình repository |

## 4. Cấu hình và chạy nhanh (có thể xem chi tiết tại [Running Guide](docs/06-running-guide.md))

**Cần có:** JDK 21, PostgreSQL, SMTP (có thể dùng Mailpit) và source code chứa `pom.xml`, `mvnw.cmd`.

1. Chuẩn bị database PostgreSQL và SMTP; xác nhận địa chỉ/cổng đang sử dụng.
2. Cấu hình biến môi trường `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET` và `SMTP_*` theo [Running Guide](docs/06-running-guide.md). Hai secret phải độc lập; **Spring Boot chạy trực tiếp không tự đọc `.env`**.
3. Từ thư mục gốc repository, chạy:

   ```powershell
   $env:SPRING_PROFILES_ACTIVE = "dev"
   .\mvnw.cmd spring-boot:run
   ```

Khi kết nối database thành công, **Flyway kiểm tra/áp dụng các migration** khi ứng dụng khởi động. Với cấu hình local cổng `8085`, mở [Swagger UI](http://localhost:8085/swagger-ui/index.html) để thử API. Repository có `compose.yaml` cho PostgreSQL, backend và Mailpit; backend publish cổng `8086`. Xem cổng, bootstrap và hạn chế SMTP của profile `dev` tại [Running Guide](docs/06-running-guide.md).

## 5. API và kiểm thử

- Tài liệu api đầy đủ: [thiết kế API](docs/04-api-design.md); Swagger cung cấp đặc tả tại `http://localhost:8085/v3/api-docs` khi backend chạy và docs được bật.
- **File api json:** [api json file](docs/openapi.json)

- **Kiểm thử tự động:** JUnit/Mockito và integration test; chạy `.\mvnw.cmd test` sau khi cấu hình **database test riêng** như Running Guide.
- **Load test Pha 1 (Kaggle CPU, Locust):** tại 20 người dùng ảo, snapshot CSV ghi GET **2.834 request / 48,01 RPS**, POST **2.789 / 47,21 RPS**; console cuối lượt ghi tương ứng **2.864 / 48,05 RPS** và **2.816 / 47,16 RPS**. Cả hai nguồn ghi 0 lỗi; nguyên nhân chênh lệch và mốc thống kê chuẩn **chưa xác minh**. Đây là *baseline thử nghiệm*, không phải giới hạn hiệu năng của hệ thống. Xem [kết quả kiểm thử tải](load-tests/README.md).

## 6. Tài liệu chi tiết và bàn giao Pha 2

| Tài liệu | Nội dung |
|---|---|
| [1 Tổng quan và yêu cầu hệ thống](docs/01-overview-and-requirements.md) | Yêu cầu, actors, nghiệp vụ |
| [2 Thiết kế database](docs/02-database-design.md) | ERD, ràng buộc, Flyway migrations |
| [3 Kiến trúc hệ thống (pha 1)](docs/03-system-architecture.md) | Thành phần, kiến trúc và hướng phụ thuộc |
| [4 Thiết kế API](docs/04-api-design.md) | Các API, phân quyền và hợp đồng |
| [5 Tổ chức mã nguồn](docs/05-source-code-design.md) | Tổ chức packages, services, ports và adapters |
| [6 Hướng dẫn chạy](docs/06-running-guide.md) | Cấu hình, khởi chạy, kiểm tra và xử lý lỗi |
| [7 Kết quả kiểm thử tải](load-tests/README.md) | Kết quả baseline Locust, CSV và console |
| [8 Hướng dẫn kiểm thử tải](load-tests/scripts/load_testing.md) | Hướng dẫn chạy Locust, tạo fixture và phân tích kết quả |
| [Thanh toán giả lập](docs/simulated-payment-guide.md) | Vòng đời payment, callback idempotent và cách thử; không tích hợp cổng thanh toán thật |
| [9 Pha 2: Monitoring, logging và nghiệp vụ Booking](docs/07-phase2-monitoring-logging-and-business.md) | Hướng dẫn chạy/đọc monitoring, request logs, cải tiến Booking, vị trí code, cách test và so sánh Pha 1 |
| [10 Mục 4: Semgrep và ZAP passive scan](docs/08-phase4-semgrep-zap.md) | Bốn rule bảo mật riêng, cách chạy, tình trạng workflow/CI và ghi nhận giới hạn ZAP |

> **Lưu ý:** Không commit `.env`, mật khẩu, JWT/OTP secret hay dữ liệu cá nhân thật. Khi thay đổi database, tạo migration Flyway mới thay vì sửa migration đã áp dụng.

## 7. Nghiệp vụ được cải tiến từ Pha 1 sang Pha 2

Pha 1 đã có luồng đặt vé và cập nhật số ghế khả dụng. Pha 2 làm rõ vòng đời của một booking và các quy tắc phát sinh quanh việc giữ ghế, hủy vé và gửi lại request. Mục tiêu là để domain, transaction và database cùng bảo vệ một kết quả nhất quán khi có lỗi hoặc nhiều request đồng thời.

| Nghiệp vụ | Pha 1 | Cải tiến ở Pha 2 | Cách thực hiện trong code |
|---|---|---|---|
| Trạng thái booking | Luồng booking ít trạng thái, service có thể điều khiển trạng thái | Có state machine `PENDING → CONFIRMED → CANCELLED` hoặc `PENDING → EXPIRED`; chuyển sai trạng thái bị từ chối | `Booking.confirm()`, `cancel()`, `expire()` trong domain model; service gọi hành vi domain thay vì tự set status |
| Giữ chỗ có hạn | Ghế được tính qua số chỗ còn trống, không có thời hạn giữ tự giải phóng | Booking mới giữ ghế ở `PENDING` trong 15 phút mặc định; hết hạn trả ghế | `expiresAt` trên Booking; `BookingHoldExpiryScheduler` quét mỗi 30 giây; service đổi trạng thái và hoàn ghế trong transaction. Cấu hình qua `BOOKING_HOLD_DURATION_MINUTES`, `BOOKING_HOLD_EXPIRY_SCAN_MS` |
| Chọn ghế | Dựa chủ yếu vào số lượng ghế khả dụng | Chọn số ghế cụ thể hoặc để hệ thống tự chọn; database ngăn hai booking giữ cùng ghế trên một chuyến | Bảng `trip_seats`, unique/primary key `(trip_id, seat_no)` trong migration V17; Trip row lock, cập nhật số ghế và ghi ghế trong transaction |
| Hủy và hoàn tiền | Chưa có quy tắc hoàn theo thời gian thống nhất | ≥24 giờ hoàn 100%; 6–<24 giờ hoàn 50%; <6 giờ hoàn 0%; đã đến giờ chạy thì không hủy | `BookingCancellationPolicy` tách riêng với service/controller; `refundAmount` được lưu để thể hiện quyết định nghiệp vụ. Chưa chuyển tiền thật vì chưa tích hợp cổng thanh toán |
| Request tạo booking gửi lại | Retry mạng có thể tạo booking/giữ ghế lần nữa | Có `Idempotency-Key`: cùng user, key và payload trả kết quả trước; cùng key nhưng payload khác trả `400`; request đồng thời chỉ giữ ghế một lần | Header tại `BookingController`; fingerprint và advisory transaction lock ở repository PostgreSQL; unique index theo `(user_id, idempotency_key)` trong V17; test retry, cạnh tranh và payload khác |

Những thay đổi này phối hợp với nhau: idempotency ngăn retry tạo booking thứ hai; row lock và unique key bảo vệ ghế khi cạnh tranh; state machine ngăn thao tác không hợp lệ; expiry/cancel giải phóng ghế qua cùng đường xử lý giao dịch. API `GET /api/trips/{tripId}/seats` chỉ là snapshot hiển thị, còn thao tác tạo booking luôn kiểm tra lại ghế bên trong transaction.

Phạm vi và cách kiểm tra từng cải tiến đã giao được mô tả trong [hướng dẫn Phase 2](docs/07-phase2-monitoring-logging-and-business.md). API cụ thể xem [thiết kế API](docs/04-api-design.md); hướng dẫn chạy backend và test xem [hướng dẫn chạy](docs/06-running-guide.md).
Kết quả chạy kiểm tải, kiểm thử phân quyền và quét bảo mật được lưu trong [báo cáo xác minh Pha 2](load-tests/results/phase2-verification/README.md).

- **PostgreSQL và tìm kiếm chuyến xe:** API công khai và quản trị đã phân trang trong PostgreSQL; business dùng `PageQuery`/`PageResult`. Migration V21 bổ sung index `trips(route_id)` dựa trên `EXPLAIN (ANALYZE, BUFFERS)`. Workload, plan, số đo trước/sau và kiểm thử được ghi trong [báo cáo benchmark phân trang PostgreSQL](docs/postgresql-pagination-benchmark-report.md).
- **Booking đồng thời:** Booking giữ chỗ và đặt ghế dùng transaction, khóa bi quan, cập nhật ghế có điều kiện, ràng buộc unique theo chuyến/ghế và `Idempotency-Key`. Metric `busbooking.lock.wait` ghi thời gian gọi lấy khóa cho trip, booking và idempotency; `DB_LOCK_TIMEOUT_MS` và các biến `DB_POOL_*` cấu hình timeout/pool. Khi tải lớn, tiếp tục đo thời gian chờ khóa, timeout và connection pool trước khi tăng pool.
- **Booking (đã bổ sung):** Booking có state machine `PENDING → CONFIRMED → CANCELLED` và `PENDING → EXPIRED`; ghế được giữ 15 phút mặc định, sau đó scheduler hoàn ghế. `POST /api/bookings` yêu cầu `Idempotency-Key`; có thể gửi `seatNumbers` hoặc để hệ thống tự xếp ghế. Chính sách hủy mặc định: hoàn 100% trước giờ chạy từ 24h, 50% từ 6–24h, 0% dưới 6h; không hủy sau giờ khởi hành. Đây là số tiền hoàn nghiệp vụ, chưa tích hợp cổng thanh toán. Chi tiết xem [API design](docs/04-api-design.md).
- **Redis Cache cho API đọc:** `GET /api/locations` có TTL 10 phút; `GET /api/trips` có TTL 15 giây. Cache tìm chuyến bị xóa sau thay đổi booking/chuyến/tuyến/xe/nhà xe/địa điểm. Cache chỉ phục vụ hiển thị; kiểm tra ghế lúc đặt vẫn lấy dữ liệu PostgreSQL trong transaction. Redis chạy cùng Docker Compose; hướng dẫn và lệnh đo xem [Running Guide](docs/06-running-guide.md).
- **Monitoring và logging:** Spring Boot Actuator/Micrometer cung cấp health, HTTP latency/error, cache hit/miss và HikariCP pool metrics; `busbooking.lock.wait` đo thời gian gọi lấy khóa DB (gồm query round-trip và thời gian bị chặn, không phải toàn bộ transaction). Mỗi HTTP request có `X-Request-Id`, được ghi cùng method/path/status/duration; log không ghi query string, body, headers, danh tính hay thông điệp exception. Endpoint monitoring chỉ expose `health` và `metrics`; cần giới hạn truy cập bằng network/reverse proxy khi triển khai.
- **Mở rộng, Docker và CI/CD:** Trên nền Dockerfile/Compose hiện có, chuẩn hóa cấu hình triển khai, bổ sung health check cho backend và pipeline kiểm thử, build image, triển khai. Trước khi chạy nhiều backend instance, cần đưa bộ đếm rate limit đang lưu trong bộ nhớ sang cơ chế dùng chung.
- **Kiểm thử tải và bảo mật:** Mở rộng baseline Locust bằng dữ liệu lớn hơn, nhiều tài khoản, tải hỗn hợp đọc/ghi và tranh chấp trên cùng chuyến, kết hợp kiểm tra tính nhất quán ghế. Bổ sung kiểm thử bảo mật tự động và quét dependency để mở rộng độ bao phủ cho JWT, OTP, phân quyền và rate limit đã có.
