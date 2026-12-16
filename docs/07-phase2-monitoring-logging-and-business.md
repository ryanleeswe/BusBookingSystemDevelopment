# Pha 2: Monitoring, logging và cải tiến nghiệp vụ Booking

Tài liệu này tổng hợp phần đã triển khai trong repository để nhóm dùng chạy thử, đối chiếu code và viết báo cáo. Các lệnh dưới đây dành cho PowerShell tại thư mục gốc repository. Trạng thái kiểm thử được ghi theo lần chạy ngày 05/12/2026; mỗi lần sửa code cần chạy lại trước khi báo cáo kết quả mới.

## 1. Tóm tắt Pha 2 và so sánh Pha 1

| Nội dung | Pha 1 | Pha 2 trong repository hiện tại |
|---|---|---|
| Quan sát hệ thống | Chủ yếu xem log ứng dụng và trạng thái API thủ công | Actuator health/metrics, HTTP request metric, HikariCP pool gauges và thời gian chờ khóa DB |
| Log HTTP | Không có request ID xuyên suốt và access log thống nhất | `X-Request-Id` được tạo/kiểm tra, trả lại client, đưa vào MDC và access log có method/path/status/duration |
| Vòng đời Booking | Tạo Booking theo luồng đơn giản và quản lý số ghế | `PENDING → CONFIRMED → CANCELLED` hoặc `PENDING → EXPIRED`; domain kiểm tra chuyển trạng thái |
| Giữ chỗ | Không có hạn giữ chỗ tự hết hạn | Giữ ghế tạm thời, mặc định 15 phút; scheduler quét mỗi 30 giây và hoàn ghế quá hạn |
| Ghế | Theo dõi chủ yếu bằng số ghế khả dụng | Ghi từng ghế trong `trip_seats`, unique theo chuyến và số ghế; giao dịch khóa chuyến để chống đặt trùng/vượt số ghế |
| Hủy vé | Chưa có chính sách hoàn tiền theo thời gian rõ ràng | Policy riêng: trước giờ chạy ≥24 giờ hoàn 100%; từ 6 đến dưới 24 giờ hoàn 50%; dưới 6 giờ hoàn 0%; sau giờ chạy từ chối hủy |
| Retry đặt vé | Retry có thể tạo thêm booking/giữ ghế | `Idempotency-Key` theo người dùng; cùng key/cùng payload trả booking cũ; key/payload khác bị từ chối; request đồng thời được tuần tự hóa |

Các điểm so sánh được rút từ code hiện tại và lịch sử repository, không hàm ý Pha 1 không có bất kỳ kiểm thử/kiểm soát concurrency nào. Những gì đã có ở Pha 1 vẫn giữ nguyên trừ khi migration hoặc code mới thay thế rõ ràng.

## 2. Chạy hệ thống để trình diễn

### 2.1 Docker Compose

Yêu cầu Docker Desktop đang chạy, file `.env` hợp lệ ở thư mục gốc. Compose cần `DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET`; hai secret phải là Base64 hợp lệ, độc lập và giải mã thành ít nhất 32 byte. Không chép secret thật vào tài liệu hay Git.

```powershell
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs --tail=100 backend
```

Các cổng host trong Compose hiện tại:

| Dịch vụ | Địa chỉ | Dùng để |
|---|---|---|
| Backend | `http://localhost:8086` | REST API, Swagger, Actuator |
| PostgreSQL dev | `localhost:5435` | Database development; không dùng làm DB chạy test |
| Mailpit UI | `http://localhost:8026` | Xem OTP/email trong môi trường dev |

Backend cùng Compose kết nối Mailpit bằng hostname nội bộ `mailpit`; profile dev đọc `SMTP_HOST` để cấu hình SMTP. Đợi backend khởi động xong và Flyway hoàn tất trước khi gọi API. Dừng container nhưng giữ dữ liệu bằng:

```powershell
docker compose down
```

Không thêm `-v` nếu muốn giữ dữ liệu database.

### 2.2 Swagger và Actuator

- Swagger UI: `http://localhost:8086/swagger-ui/index.html` (Compose) hoặc `http://localhost:8085/swagger-ui/index.html` (backend local).
- OpenAPI JSON: `/v3/api-docs` trên cùng base URL.
- Actuator Compose: `http://localhost:8086/actuator/health` và `/actuator/metrics`.
- Actuator local: dùng cổng `8085`.

Trong `dev`/`test`, health và metrics được phép gọi không cần JWT để thuận tiện kiểm tra. Các profile khác vẫn chặn endpoint Actuator theo SecurityConfig. Nếu mở endpoint ở môi trường triển khai, cần giới hạn bằng firewall/network policy/reverse proxy; không expose các endpoint khác ngoài health/metrics.

Kiểm tra nhanh PowerShell:

```powershell
Invoke-RestMethod http://localhost:8086/actuator/health
Invoke-RestMethod http://localhost:8086/actuator/metrics
Invoke-RestMethod http://localhost:8086/actuator/metrics/http.server.requests
Invoke-RestMethod http://localhost:8086/actuator/metrics/hikaricp.connections.active
Invoke-RestMethod 'http://localhost:8086/actuator/metrics/busbooking.lock.wait?tag=resource:trip'
```

Kết quả mong đợi: health trả `status: UP`; danh sách metrics có các meter đang được đăng ký. Lock wait chỉ xuất hiện sau luồng có lấy khóa tương ứng.

## 3. Monitoring: các thông số và cách đọc

| Endpoint / metric | Ý nghĩa | Cách diễn giải |
|---|---|---|
| `/actuator/health` | Trạng thái tổng quát của ứng dụng và health indicator | `UP` nghĩa là các indicator đang bật báo khỏe; không phải bảo đảm mọi API/nghiệp vụ đều thành công |
| `/actuator/metrics/http.server.requests` | Số request, thời gian xử lý tổng/max và các thống kê phân phối do Spring/Micrometer thu | Dùng `count` để biết lượng request; `totalTime/count` là latency trung bình gần đúng. Histogram bật để hỗ trợ phân vị nhưng endpoint này không thay dashboard |
| `/actuator/metrics/hikaricp.connections.active` | Kết nối DB đang được mượn từ pool | Tăng cao kéo dài có thể gợi ý query chậm hoặc nhiều request đồng thời; đối chiếu `idle`, `max`, timeout và log DB |
| `/actuator/metrics/hikaricp.connections.idle` | Kết nối pool đang rảnh | Thấp liên tục khi tải cao có thể báo pool gần cạn |
| `/actuator/metrics/hikaricp.connections.max` | Sức chứa tối đa của pool | Mốc so sánh với active; không tự tăng pool nếu chưa đo DB và workload |
| `/actuator/metrics/busbooking.lock.wait?tag=resource:trip` | Thời gian chờ lấy pessimistic row lock của Trip | `count`, `totalTime`, `max`; `totalTime/count` cho trung bình. Đây chỉ là thời gian gọi lấy lock, không phải toàn bộ transaction |
| `...?tag=resource:booking` | Thời gian lấy row lock Booking | Giúp so sánh tranh chấp theo loại tài nguyên |

Đường dẫn metric chỉ trả số liệu cho meter đã được ghi nhận. Nếu một metric trả 404, trước tiên gọi `/actuator/metrics` để xem tên meter và tạo workload tương ứng. Spring Boot có meter JVM/HTTP/Hikari; metric tùy chỉnh `busbooking.lock.wait` do `LockWaitMetrics` ghi lại. Repo hiện chưa cấu hình Prometheus scrape, Grafana dashboard hay cảnh báo ngoài ứng dụng. Có thể đề xuất bổ sung chúng như bước tiếp theo, nhưng đó chưa phải phần đã triển khai.

### Nếu được gợi ý cải tiến monitoring

Có thể trình bày theo thứ tự: (1) Prometheus scrape `/actuator/prometheus` cần thêm registry và cấu hình exposure/bảo vệ; (2) Grafana dashboard cho HTTP latency/error, JVM và pool; (3) alert theo SLO như p95 latency, tỷ lệ 5xx, DB pool cạn; (4) log aggregation/trace phân tán nếu hệ thống chạy nhiều service. Đây là hướng mở rộng, chưa có trong code hiện tại. Trước khi kết luận ngưỡng cảnh báo cần có tải đại diện và baseline; metric lock cũng cần được kiểm chứng dưới concurrency.

## 4. Logging và lần theo request

`RequestObservabilityFilter` áp dụng cho mỗi HTTP request:

1. Nếu client gửi `X-Request-Id` hợp lệ (tối đa 64 ký tự, chữ/số, `-`, `_`, `.`), backend dùng lại; nếu thiếu/không hợp lệ, backend tạo UUID.
2. Backend trả cùng ID trong response header `X-Request-Id` và gắn ID vào MDC.
3. Log console một dòng `http_request` chứa method, path, HTTP status và thời gian xử lý mili-giây. Request lỗi 5xx/exception được ghi mức WARN; 4xx/2xx ghi INFO.
4. Query string, body, headers, danh tính người dùng và nội dung exception không được ghi trong access log này để tránh lộ dữ liệu nhạy cảm.

Ví dụ gọi rồi đối chiếu header/log:

```powershell
Invoke-WebRequest http://localhost:8086/actuator/health -Headers @{'X-Request-Id'='demo-monitor-01'}
docker compose logs --since=2m backend
```

Tìm `demo-monitor-01` trong header response và trong log có dạng `requestId:demo-monitor-01`. Nếu ID gửi vào sai định dạng, xem UUID backend trả lại. Request log phục vụ tương quan và chẩn đoán; không ghi request/response đầy đủ và không thay thế audit log nghiệp vụ.

## 5. Cải tiến nghiệp vụ Booking

### 5.1 Vòng đời và giữ chỗ

- Khi tạo booking, backend kiểm tra Trip và ghế trong transaction; trạng thái mới là `PENDING`, kèm `expiresAt`.
- `confirm()` chỉ cho phép chuyển `PENDING` còn hạn sang `CONFIRMED`.
- `cancel()` chỉ cho phép chuyển trạng thái hợp lệ sang `CANCELLED`; sau giờ khởi hành không cho hủy.
- `expire()` chỉ cho phép booking `PENDING` quá hạn chuyển thành `EXPIRED`.
- Scheduler mặc định chạy mỗi 30 giây. Khi booking quá hạn, ứng dụng khóa booking/trip, cập nhật trạng thái, gỡ ghế giữ và cộng lại số ghế trong cùng giao dịch.
- Thời hạn giữ mặc định 15 phút; có thể đổi bằng `BOOKING_HOLD_DURATION_MINUTES`. Chu kỳ quét chỉnh bằng `BOOKING_HOLD_EXPIRY_SCAN_MS`.

Vì scheduler chạy theo chu kỳ, ghế hết hạn có thể được giải phóng muộn tối đa xấp xỉ một chu kỳ quét cộng thời gian xử lý. Không xem `expiresAt` là cơ chế tự kích hoạt chính xác tới từng mili-giây.

### 5.2 Ghế cụ thể và tính nhất quán

`GET /api/trips/{tripId}/seats` trả snapshot sức chứa và ghế đang trống. Snapshot có thể cũ ngay khi trả về; lúc tạo booking backend vẫn kiểm tra lại trong transaction. `trip_seats` có primary/unique key `(trip_id, seat_no)` giúp DB từ chối giữ trùng ghế. Lock Trip, cập nhật số ghế có điều kiện và ghi `trip_seats` cùng transaction giúp không vượt số ghế khi có request đồng thời.

Request `POST /api/bookings` có thể truyền `seatNumbers` để chọn ghế hoặc bỏ trường này để hệ thống tự chọn các ghế còn trống. Quantity phải khớp số ghế yêu cầu.

### 5.3 Chính sách hủy

`BookingCancellationPolicy` là policy riêng, tách mốc giờ khỏi controller/persistence:

| Thời điểm hủy so với giờ khởi hành | Hoàn tiền trên tổng tiền booking |
|---|---:|
| Từ 24 giờ trở lên | 100% |
| Từ 6 giờ đến dưới 24 giờ | 50% |
| Dưới 6 giờ, nhưng chưa khởi hành | 0% |
| Đã đến/sau giờ khởi hành | Từ chối hủy |

Hủy booking `PENDING` không có thanh toán nên không ghi khoản refund. Số tiền hoàn chỉ là dữ liệu nghiệp vụ, repo chưa tích hợp payment gateway hoặc thực hiện chuyển tiền thật.

### 5.4 Idempotency khi tạo booking

`POST /api/bookings` bắt buộc header `Idempotency-Key` (1–128 ký tự an toàn). Key được xét trong phạm vi user:

| Trường hợp | Hành vi |
|---|---|
| Cùng user, cùng key, cùng payload | Trả lại booking đã tạo; không giữ/trừ ghế lần hai |
| Hai request đồng thời cùng user/key | Khóa idempotency trong PostgreSQL tuần tự hóa hai request; chỉ một booking và một lần giữ ghế |
| Cùng user/key nhưng payload khác | Từ chối theo lỗi nghiệp vụ HTTP 400; không sửa booking cũ, không trừ ghế |
| User khác dùng cùng chuỗi key | Key độc lập theo user |

Payload được fingerprint để so sánh; key và fingerprint được lưu cùng booking, unique index bảo vệ phạm vi user/key. Key không nên được tái sử dụng cho một thao tác tạo vé mới.

## 6. Tự kiểm tra API nghiệp vụ

Trước khi thử tay, backend và DB dev phải chạy. Swagger: `http://localhost:8086/swagger-ui/index.html`. Cần user đã xác minh email, JWT, Trip `SCHEDULED` còn chỗ. Trong Swagger bấm **Authorize** và nhập Bearer token theo giao diện.

1. Gọi `GET /api/trips/{tripId}/seats` để xem danh sách ghế trống hiện tại.
2. Gọi `POST /api/bookings` với `Idempotency-Key: phase2-demo-001`, quantity 1 và một ghế trống trong `seatNumbers`. Thành công phải trả `PENDING`, `expiresAt`, số ghế và thông tin refund.
3. Gửi lại đúng header và body. Kết quả phải trỏ cùng booking; gọi API ghế lại để xác nhận không giảm lần hai.
4. Thử cùng key với passenger/quantity/ghế khác. Request phải bị từ chối và số ghế không đổi.
5. Thử `POST /api/bookings/{bookingId}/confirm` trước khi hết hạn; trạng thái chuyển `CONFIRMED`. Không thể confirm lại một booking đã hết hạn/hủy.
6. Thử `DELETE /api/bookings/{bookingId}` trên booking phù hợp để quan sát trạng thái `CANCELLED`, ghế được trả và `refundAmount` theo thời gian còn lại.

Không dùng lại key demo cho dữ liệu cần giữ. Gửi đồng thời cùng key và kiểm tra scheduler hết hạn phù hợp hơn với integration test; không cần chờ 15 phút khi trình diễn. Để kiểm tra nhanh expiry có thể dùng profile riêng với thời hạn ngắn, nhưng phải bảo đảm không thay đổi cấu hình Compose đang dùng chung.

## 7. Bản đồ code và kiểm thử

| Phần | Vị trí chính |
|---|---|
| Health/metrics, security endpoints | `src/main/resources/application.properties`, `src/main/java/com/example/busbooking/security/SecurityConfig.java` |
| Request ID và access log | `src/main/java/com/example/busbooking/config/RequestObservabilityFilter.java` |
| Lock wait timer | `src/main/java/com/example/busbooking/config/LockWaitMetrics.java`; adapters Trip/Booking |
| Domain state machine | `src/main/java/com/example/busbooking/domain/model/Booking.java`, `domain/enums/BookingStatus.java` |
| Booking flow, hold, idempotency | `src/main/java/com/example/busbooking/business/service/BookingService.java`, `BookingHoldExpiryScheduler.java` |
| Hủy/refund policy | `src/main/java/com/example/busbooking/domain/service/BookingCancellationPolicy.java` |
| Ghế theo chuyến | `src/main/java/com/example/busbooking/data/entity/TripSeatEntity.java`, `data/adapter/BookingRepositoryAdapter.java` |
| Schema | `src/main/resources/db/migration/V17__booking_lifecycle_seats_and_idempotency.sql` |
| API | `src/main/java/com/example/busbooking/api/controller/BookingController.java`, `TripController.java`; chi tiết ở [`04-api-design.md`](04-api-design.md) |
| Unit tests nghiệp vụ | `src/test/java/com/example/busbooking/business/BookingServiceTest.java` và các domain/API tests |
| Idempotency/concurrency/seat integration | `src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java` |
| Monitoring integration | `src/test/java/com/example/busbooking/api/ActuatorMonitoringIntegrationTest.java` |

### Chạy test

Integration test cần PostgreSQL test riêng; không trỏ vào DB dev `5435`. Cấu hình mặc định trong `application-test.properties` dùng `localhost:55433`; có thể override bằng `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD` nếu PostgreSQL test trên máy dùng cổng khác. Trước khi chạy, xác nhận PostgreSQL test đang hoạt động và DB test có thể được làm sạch bởi test setup.

```powershell
# Chạy riêng monitoring integration test
.\mvnw.cmd "-Dtest=ActuatorMonitoringIntegrationTest" test

# Chạy nhóm integration test booking
.\mvnw.cmd "-Dtest=TripBookingIntegrationTest" test

# Chạy các smoke test HTTP/SMTP (yêu cầu PostgreSQL test và Mailpit trên host:1025/8025)
.\mvnw.cmd "-Dtest=AuthLiveHttpSmokeIT,SuperAdminLiveHttpSmokeIT,SmtpMailpitSmokeIT" test

# Chạy toàn bộ suite, giới hạn JVM phù hợp máy có RAM ít
$env:MAVEN_OPTS = "-Duser.timezone=UTC -Xmx1024m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xss512k"
.\mvnw.cmd "-DforkCount=0" "-Dspring.test.context.cache.maxSize=2" test
```

Lần kiểm tra gần nhất đã ghi nhận toàn suite: **277 tests, 0 failures, 0 errors, 0 skipped; BUILD SUCCESS**. Test `TripBookingIntegrationTest` gần nhất: **9/9 passed**; Actuator integration test: **1/1 passed**. Kết quả phụ thuộc source, DB và cấu hình ở thời điểm chạy; khi tổng hợp chính thức, chạy lại trên commit sẽ nộp và ghi kết quả mới. Test cấu hình `test` tắt health indicator mail để không phụ thuộc SMTP. Các bài smoke test `*SmokeIT` được Maven Surefire bỏ qua theo quy ước tên mặc định; chạy tường minh theo mục 6.7 của Running Guide.

Smoke test cần Mailpit truy cập được từ host ở cổng SMTP `1025` và API `8025`. Mailpit service mặc định trong Compose chỉ publish UI `8026`, không publish các cổng này ra host. Có thể khởi động Mailpit local riêng theo hướng dẫn phần 6.5 của [`06-running-guide.md`](06-running-guide.md), hoặc tự cấu hình/publish đúng cổng trước khi chạy smoke test.

## 8. Giới hạn và hướng mở rộng có thể nêu trong báo cáo

- Hiện có Actuator endpoint và Micrometer metrics, chưa có Prometheus/Grafana, dashboard hoặc cảnh báo ngoài ứng dụng.
- Monitoring chỉ expose health/metrics; chưa có tracing phân tán hay hệ thống gom log tập trung.
- Health tổng quát không đồng nghĩa đã kiểm tra hết luồng mail, booking và mọi API.
- Hold expiry dựa trên polling scheduler; nhiều backend instance cần cơ chế phối hợp/đảm bảo job không gây tải lặp quá mức.
- Refund là phép tính và trạng thái nghiệp vụ, chưa kết nối thanh toán.
- API danh sách ghế là snapshot; quyết định cuối cùng luôn được kiểm tra lại trong transaction đặt vé.
- Các mốc refund, thời hạn hold và quy ước lỗi idempotency là quyết định hiện tại của bài tập; nếu nhóm đổi quy ước, phải cập nhật policy, test và API docs đồng thời.
