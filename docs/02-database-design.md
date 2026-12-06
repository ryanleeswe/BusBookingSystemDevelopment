# 2. Thiết kế Database

## 2.1. Tổng quan

BusBooking sử dụng **PostgreSQL** để quản lý tài khoản, phân quyền, xác thực email, nhà xe, địa điểm, phương tiện, tuyến đường, chuyến xe và đặt vé. **Flyway** quản lý thay đổi schema thông qua các migration SQL trong source code.

Thiết kế tách các thực thể theo trách nhiệm để hạn chế trùng lặp dữ liệu; sử dụng khóa chính (PK), khóa ngoại (FK), ràng buộc duy nhất (UNIQUE) và các điều kiện kiểm tra (CHECK). Cấu trúc chính có **9 bảng**:

| Bảng | Vai trò |
|---|---|
| `roles` | Các vai trò hệ thống: `USER`, `ADMIN`, `SUPER_ADMIN` |
| `users` | Tài khoản, quyền và trạng thái xác minh email |
| `email_verifications` | Challenge OTP đang có hiệu lực; chỉ lưu mã băm/HMAC, không lưu OTP gốc |
| `bus_operators` | Thông tin nhà xe |
| `locations` | Địa điểm đi/đến |
| `vehicles` | Phương tiện thuộc nhà xe |
| `routes` | Tuyến đường giữa hai địa điểm |
| `trips` | Lịch khởi hành cụ thể của một tuyến |
| `bookings` | Đơn đặt vé của người dùng |

> **Nguồn chính xác của schema:** Các file Flyway migration trong `src/main/resources/db/migration/`, được cấu hình bằng `spring.flyway.locations`. Source hiện có 17 migration liên tục V1–V17; V16 bỏ bốn index tăng tốc của V14/V15 và V17 thêm lại index `trips(route_id)` theo kết quả benchmark. Database test đã xác nhận schema ở V17.

## 2.2. Sơ đồ quan hệ (ERD)

```mermaid
erDiagram
    ROLES ||--o{ USERS : grants
    USERS ||--o| EMAIL_VERIFICATIONS : verifies
    BUS_OPERATORS ||--o{ VEHICLES : owns
    LOCATIONS ||--o{ ROUTES : origin
    LOCATIONS ||--o{ ROUTES : destination
    ROUTES ||--o{ TRIPS : contains
    VEHICLES ||--o{ TRIPS : serves
    USERS ||--o{ BOOKINGS : makes
    TRIPS ||--o{ BOOKINGS : receives

    ROLES {
        bigint id PK
        varchar name UK
    }
    USERS {
        bigint id PK
        varchar full_name
        varchar email UK
        varchar password
        varchar phone
        bigint role_id FK
        varchar status
        boolean email_verified
        timestamptz created_at
        timestamptz updated_at
    }
    EMAIL_VERIFICATIONS {
        bigint user_id PK,FK
        varchar code_hash
        timestamptz expires_at
        timestamptz sent_at
        int failed_attempts
    }
    BUS_OPERATORS {
        bigint id PK
        varchar name
        varchar address
        varchar phone
        varchar email
        varchar status
        timestamp created_at
    }
    LOCATIONS {
        bigint id PK
        varchar name
        varchar province
        varchar address
    }
    VEHICLES {
        bigint id PK
        bigint operator_id FK
        varchar license_plate UK
        varchar vehicle_type
        int seat_capacity
        varchar status
        timestamp created_at
    }
    ROUTES {
        bigint id PK
        bigint origin_id FK
        bigint destination_id FK
        int estimated_duration_minutes
        varchar status
    }
    TRIPS {
        bigint id PK
        bigint route_id FK
        bigint vehicle_id FK
        timestamp departure_time
        timestamp arrival_time
        decimal price
        int available_seats
        varchar status
        timestamp created_at
    }
    BOOKINGS {
        bigint id PK
        bigint user_id FK
        bigint trip_id FK
        varchar booking_code UK
        varchar passenger_name
        varchar passenger_phone
        int quantity
        decimal unit_price
        decimal total_amount
        varchar status
        timestamp booked_at
    }
```

Quan hệ `USERS` – `EMAIL_VERIFICATIONS` là **1 – 0..1**: mỗi người dùng có nhiều nhất một challenge OTP đang được lưu. Các quan hệ một–nhiều khác được thể hiện bằng khóa ngoại ở bảng phía nhiều.

## 2.3. Các bảng và trường chính

### 2.3.1. Tài khoản và xác thực

**`roles`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `name` | VARCHAR(30) | Vai trò duy nhất |

**`users`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `full_name` | VARCHAR(100) | Họ tên |
| `email` | VARCHAR(100) | Email đăng nhập, duy nhất |
| `password` | VARCHAR(255) | Hash mật khẩu |
| `phone` | VARCHAR(20) | Số điện thoại |
| `role_id` | BIGINT | FK → `roles.id` |
| `status` | VARCHAR(20) | Trạng thái tài khoản |
| `email_verified` | BOOLEAN | `NOT NULL DEFAULT FALSE`, độc lập với `status` |
| `created_at`, `updated_at` | TIMESTAMPTZ | Mốc thời gian tạo/cập nhật |

**`email_verifications`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `user_id` | BIGINT | PK, FK → `users.id`, `ON DELETE CASCADE` |
| `code_hash` | VARCHAR(64) | HMAC-SHA256 digest, không lưu OTP thô |
| `expires_at` | TIMESTAMPTZ | Hạn OTP |
| `sent_at` | TIMESTAMPTZ | Thời gian gửi |
| `failed_attempts` | INT | Số lần xác thực sai |

Khi xác minh thành công, challenge được xóa và `users.email_verified` được chuyển thành `TRUE` trong cùng giao dịch. Khi gửi lại OTP, challenge được thay mới.

### 2.3.2. Nhà xe, địa điểm và phương tiện

**`bus_operators`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `name` | VARCHAR(150) | Tên nhà xe |
| `address` | VARCHAR(255) | Địa chỉ |
| `phone` | VARCHAR(20) | Điện thoại |
| `email` | VARCHAR(100) | Email liên hệ |
| `status` | VARCHAR(20) | Trạng thái |
| `created_at` | TIMESTAMP | Thời điểm tạo |

**`locations`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `name` | VARCHAR(100) | Tên địa điểm |
| `province` | VARCHAR(100) | Tỉnh/thành phố |
| `address` | VARCHAR(255) | Địa chỉ |

**`vehicles`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `operator_id` | BIGINT | FK → `bus_operators.id` |
| `license_plate` | VARCHAR(20) | Biển số duy nhất |
| `vehicle_type` | VARCHAR(50) | Loại phương tiện |
| `seat_capacity` | INT | Sức chứa |
| `status` | VARCHAR(20) | Trạng thái |
| `created_at` | TIMESTAMP | Thời điểm tạo |

### 2.3.3. Tuyến, chuyến và đặt vé

**`routes`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `origin_id` | BIGINT | FK → `locations.id` |
| `destination_id` | BIGINT | FK → `locations.id` |
| `estimated_duration_minutes` | INT | Thời gian di chuyển dự kiến |
| `status` | VARCHAR(20) | Trạng thái tuyến |

**`trips`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `route_id` | BIGINT | FK → `routes.id` |
| `vehicle_id` | BIGINT | FK → `vehicles.id` |
| `departure_time`, `arrival_time` | TIMESTAMP | Thời gian đi/đến |
| `price` | DECIMAL(12,2) | Giá vé hiện tại |
| `available_seats` | INT | Số ghế còn trống |
| `status` | VARCHAR(20) | Trạng thái chuyến |
| `created_at` | TIMESTAMP | Thời điểm tạo |

`routes` thể hiện hành trình; `trips` thể hiện **một chuyến khởi hành cụ thể** trên hành trình đó.

**`bookings`**

| Trường | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | BIGINT | PK |
| `user_id` | BIGINT | FK → `users.id` |
| `trip_id` | BIGINT | FK → `trips.id` |
| `booking_code` | VARCHAR(30) | Mã đặt vé duy nhất |
| `passenger_name` | VARCHAR(100) | Tên hành khách |
| `passenger_phone` | VARCHAR(20) | Số điện thoại hành khách |
| `quantity` | INT | Số vé |
| `unit_price` | DECIMAL(12,2) | Đơn giá tại thời điểm đặt |
| `total_amount` | DECIMAL(12,2) | Tổng tiền tại thời điểm đặt |
| `status` | VARCHAR(30) | Trạng thái đặt vé |
| `booked_at` | TIMESTAMP | Thời điểm đặt |

Giữ `unit_price` và `total_amount` trong booking để không làm thay đổi lịch sử thanh toán khi giá của chuyến thay đổi.

## 2.4. Ràng buộc toàn vẹn

| Nhóm | Quy tắc đáng chú ý |
|---|---|
| Khóa chính/ngoại | Liên kết đúng các bảng như ERD; `email_verifications.user_id` đồng thời là PK và FK |
| Duy nhất | `roles.name`, `users.email`, `vehicles.license_plate`, `bookings.booking_code` |
| Một SUPER_ADMIN | Theo tài liệu migration V11, `uk_users_single_super_admin` giới hạn tối đa một tài khoản thuộc vai trò này, kể cả tài khoản `INACTIVE` |
| Nhà xe (V13) | Tên/email được kiểm soát trùng sau chuẩn hóa |
| Địa điểm (V12) | Bộ ba `(name, province, address)` duy nhất theo so sánh không phân biệt hoa/thường |
| Tuyến (V14) | Cặp có hướng `(origin_id, destination_id)` không được trùng; tuyến ngược chiều là bản ghi khác |
| Phương tiện (V15) | Biển số chuẩn hóa thành uppercase, bỏ khoảng trắng và phải duy nhất |
| CHECK cơ bản | `seat_capacity > 0`, `price >= 0`, `available_seats >= 0`, `quantity > 0`, `unit_price >= 0`, `total_amount >= 0`, `origin_id <> destination_id` |

Các quy tắc vượt phạm vi CHECK/FK do **tầng nghiệp vụ và transaction** xử lý, gồm: không bán vượt số ghế trống; không đặt vé cho chuyến không hợp lệ; hoàn ghế khi hủy booking hợp lệ; giới hạn thời gian và số lần nhập sai OTP; chỉ chủ sở hữu hoặc người có thẩm quyền được thao tác với booking.

## 2.5. Index và tra cứu

Các khóa `PRIMARY KEY`/`UNIQUE` tạo hoặc dựa trên index tương ứng trong PostgreSQL. Nhóm truy vấn đáng quan tâm khi đánh giá hiệu năng gồm:

| Truy vấn | Trường truy vấn liên quan |
|---|---|
| Đăng nhập | `users.email` |
| Tra cứu challenge | `email_verifications.user_id` |
| Tìm tuyến | `routes.origin_id`, `routes.destination_id` |
| Tìm chuyến | `trips.route_id`, `trips.departure_time` |
| Lịch sử đặt vé | `bookings.user_id` |
| Danh sách booking của chuyến | `bookings.trip_id` |

**Phân biệt thiết kế với triển khai:** V16 bỏ các index `idx_routes_destination_id`, `idx_trips_route_id`, `idx_vehicles_operator_id`, `idx_trips_vehicle_id`; PK/UNIQUE và các unique index nghiệp vụ được giữ. V17 chỉ tạo lại `idx_trips_route_id` sau khi benchmark xác nhận lợi ích. Không tạo index ghép `(route_id, departure_time)`.

### 2.5.1. Phân tích truy vấn phân trang chuyến xe

Phân trang hiện áp dụng cho `GET /api/trips` và `GET /api/admin/trips`. Tầng dữ liệu dùng `Pageable`; PostgreSQL trả về một đoạn kết quả theo `LIMIT`/`OFFSET` và thứ tự ổn định `departure_time, id`. Mỗi API định nghĩa truy vấn đếm để cung cấp tổng số bản ghi cho metadata trang; Spring Data có thể suy ra tổng từ nội dung của một số trang và bỏ qua truy vấn đếm ở các trường hợp đó.

| API | Truy vấn nội dung trang | Truy vấn đếm |
|---|---|---|
| `GET /api/trips` | Nối `trips` với `routes`, hai `locations`, `vehicles` và `bus_operators`; lọc tùy chọn theo `origin_id`, `destination_id`, khoảng ngày khởi hành | `COUNT(trips)` nối `routes`; dùng cùng bộ lọc điểm đi/đến và ngày |
| `GET /api/admin/trips` | Cùng nhóm quan hệ hiển thị; lọc tùy chọn theo `route_id`, `status`, ngày khởi hành | `COUNT(trips)` trên bảng chuyến; dùng cùng bộ lọc quản trị |

**Kết luận từ plan:** unique index V14 `routes(origin_id, destination_id)` được dùng để tìm tuyến theo hai đầu. Trên database V16 ban đầu, `trips` bị quét toàn bảng. Đã so sánh index đơn `trips(route_id)` với ứng viên ghép `(route_id, departure_time, id)`. Index đơn giảm mạnh thời gian và số buffer cho cả truy vấn trang lẫn count. Index ghép có thể giới hạn thêm khoảng ngày trong index, nhưng với workload đo được không cho thấy lợi ích ổn định đủ để biện minh cho index rộng hơn. Migration V17 thêm lại index hẹp `idx_trips_route_id`; V14 và V16 không bị sửa.

Các truy vấn dùng điều kiện tùy chọn dạng `skipFilter OR column = value`. Tùy cách PostgreSQL lập plan và giá trị tham số, điều kiện này có thể hạn chế việc dùng index. Phải đo riêng các trường hợp lọc phổ biến, không lọc và trang sâu. `OFFSET` lớn có thể làm PostgreSQL đọc/bỏ qua nhiều dòng; truy vấn đếm cũng có thể chiếm phần đáng kể thời gian trả trang.

#### Kết quả benchmark PostgreSQL

Đo ngày 06-12-2026 trên PostgreSQL 16.16 trong database test sau Flyway V16 (trước) và V17 (sau), với cùng fixture giả lập gồm 100.000 chuyến, 900 tuyến, 100 xe và 10 nhà xe. Không dùng dữ liệu người dùng thật. Lấy SQL do Hibernate sinh cho `GET /api/trips`; tham số là `originId=181`, `destinationId=211`, `page=0`, `size=20`. Trường hợp có ngày dùng `departureDate=2026-03-27` (khoảng `[2026-03-27 00:00, 2026-03-28 00:00)`). Truy vấn nội dung lấy đủ các quan hệ fetch và sort theo `departure_time, id`; count dùng đúng bộ lọc nhưng chỉ nối `trips` với `routes`.

| Workload | Trước V17: thời gian / shared buffers | Sau V17: thời gian / shared buffers | Plan chính sau V17 |
|---|---:|---:|---|
| Trang, không lọc ngày | 12.661 ms / 1,252 hit | 0.530 ms / 21 hit | Index Scan `idx_trips_route_id`, lấy 112 chuyến rồi sort top-N để trả 20 |
| Count, không lọc ngày | 10.839 ms / 1,238 hit | 0.096 ms / 7 hit | Index Scan theo `route_id`, đếm 112 chuyến |
| Trang, lọc ngày | 8.734 ms / 1,257 hit | 0.106 ms / 19 hit | Index Scan theo `route_id`, lọc còn 2 chuyến rồi sort |
| Count, lọc ngày | 7.371 ms / 1,241 hit | 0.029 ms / 7 hit | Index Scan theo `route_id`, lọc ngày còn 2 chuyến |

Toàn bộ plan trên đều có `shared read=0`; số buffer ở bảng là `shared hit`, tức trang dữ liệu đã nằm trong cache PostgreSQL. Trước V17, plan quét 100.000 dòng `trips`; với lọc ngày, 99.726 dòng bị loại bởi điều kiện thời gian. Sau V17, truy vấn đọc các dòng theo tuyến (112 dòng); truy vấn có ngày loại thêm 110 dòng. Sort vẫn còn do các phép join, nhưng chỉ sort 112 dòng hoặc 2 dòng. Thời gian là `Execution Time` của EXPLAIN, không gồm thời gian HTTP.

Thử thêm index ghép `(route_id, departure_time, id)` cho thấy index có thể áp dụng khoảng ngày ngay trong Index Cond và count có thể dùng Index Only Scan, nhưng các phép đo dưới một mili giây dao động và không cho thấy lợi ích nhất quán so với index hẹp. Chọn một index `route_id` để giảm chi phí lưu trữ và ghi. Kết luận này áp dụng cho workload tìm theo hai đầu tuyến trên fixture đã nêu; chưa benchmark trang sâu, bộ lọc trạng thái quản trị, hay phân bố dữ liệu production.

Fixture có thể dựng lại bằng [`load-tests/sql/pagination_benchmark_seed.sql`](../load-tests/sql/pagination_benchmark_seed.sql). Sau migration V17, `GET /api/trips` trả HTTP 200 và header tổng lần lượt là 112 (không ngày) và 2 (có ngày). Test liên quan: `TripServiceTest`, `AdminTripServiceTest`, `TripRepositoryAdapterTest` — 24 tests passed, 0 failures/errors. Chi tiết implementation phân trang vẫn giữ `PageResult` riêng ở business; Spring `Page` chỉ nằm tại data adapter/repository.

## 2.6. Migration và vận hành schema

Schema được quản lý bởi **Flyway** khi ứng dụng khởi động, với 17 file V1–V17 trong source. Các mốc thay đổi đáng chú ý đã đối chiếu migration là:

| Migration | Nội dung đối chiếu từ migration SQL |
|---|---|
| V9, V10 | V9 tạo `email_verifications`; V10 chỉ thêm `users.email_verified BOOLEAN NOT NULL DEFAULT FALSE` |
| V11 | Thêm vai trò `SUPER_ADMIN` và giới hạn tối đa một tài khoản giữ vai trò này |
| V12 | Chuẩn hóa và ràng buộc duy nhất dữ liệu địa điểm |
| V13 | Chuẩn hóa và kiểm soát trùng nhà xe |
| V14 | Ràng buộc duy nhất tuyến theo cặp điểm đi/đến có hướng |
| V15, V16 | V15 chuẩn hóa/kiểm soát biển số và thêm hai index tăng tốc; V16 bỏ bốn index tăng tốc của V14/V15, giữ toàn bộ ràng buộc toàn vẹn |
| V17 | Thêm lại index hẹp `idx_trips_route_id` trên `trips(route_id)` theo EXPLAIN workload phân trang |

Không sửa nội dung migration đã áp dụng trên database đang sử dụng. Nếu cần thay đổi schema, tạo migration mới và kiểm tra tương thích với dữ liệu cũ.

