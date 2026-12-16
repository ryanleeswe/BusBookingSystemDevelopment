# Bus Booking System — Tổng hợp cải tiến Pha 2

Tài liệu này ghi lại các cải tiến sau Pha 1 và cách chạy, kiểm thử dự án trên Windows PowerShell. Chạy các lệnh từ thư mục gốc repository.

[Đo lại theo cấu hình Kaggle của nhóm 1 và tải tăng 20–60 người dùng](results/phase2-performance/README.md)

## 1. Mốc đối chiếu Pha 1

Pha 1 xây nền tảng đặt vé với Java 21, Spring Boot, PostgreSQL, Flyway, JWT và OTP qua email. Nhóm đã dùng Locust trên Kaggle CPU để đo riêng tải đọc chuyến và tải đặt vé. Tại 20 người dùng ảo, snapshot CSV ghi 48,01 request/giây cho GET chuyến và 47,21 request/giây cho POST đặt vé, cả hai 0 lỗi. Các lượt này dùng workload và môi trường riêng, nên dùng làm mốc Pha 1. [Kết quả chi tiết](README.md)

## 2. Những gì đã cải tiến trong Pha 2

| Hạng mục | Thay đổi |
|---|---|
| Kiểm tải | Thêm Locust tải hỗn hợp tìm chuyến, xem chi tiết, đặt và hủy vé bằng nhiều tài khoản. Thêm kịch bản tranh ghế cuối. Runner đo lặp tách warm-up và xuất RPS, lỗi, p95/p99 theo endpoint. Các lượt xác minh lưu thêm CPU, RSS, GC, kết nối và mẫu chờ khóa PostgreSQL. |
| Tính nhất quán đặt vé | Mở rộng kiểm thử đặt/hủy đồng thời, hủy lặp và đối soát ghế. Flyway V19 lưu `Idempotency-Key` theo tài khoản để gửi lại yêu cầu đặt vé với cùng dữ liệu sẽ dùng lại booking. Cùng khóa nhưng thay dữ liệu trả `409 IDEMPOTENCY_KEY_CONFLICT`. |
| Phân quyền và audit | Mở rộng kiểm thử JWT, quyền sở hữu booking, quyền xem/hủy và đổi vai trò. Flyway V17 ghi lịch sử đổi vai trò. |
| Staging và rate limit | Thêm NGINX/HTTPS, giới hạn body 64 KiB và hạn mức theo IP tại gateway. Backend chỉ tin địa chỉ chuyển tiếp từ gateway đã cấu hình. Flyway V20 dùng PostgreSQL để chia sẻ bộ đếm xác thực giữa các replica staging. |
| Vá và xác minh bảo mật | Nâng Spring Boot lên 4.0.10, cập nhật Jackson và Tomcat. GitHub Actions chạy Maven test, quét dependency và Docker image bằng Trivy, rồi smoke test hai replica từ chính image đã quét. Phát hiện HIGH/CRITICAL làm job quét thất bại. |
| Các thay đổi Pha 2 khác có trong workspace | Flyway V18 thêm outbox gửi email xác nhận booking. Sự kiện được ghi cùng transaction đặt vé; worker gửi sau commit và thử lại khi SMTP lỗi. ArchUnit kiểm tra hướng phụ thuộc giữa Domain, Business, API và tầng dữ liệu. |

### Kết quả xác minh

- **Tranh ghế cuối** với 8 tài khoản qua staging cho 1 phản hồi `201` và 7 phản hồi `409 INSUFFICIENT_SEATS`. PostgreSQL ghi nhận 0 ghế trống và đúng 1 ghế xác nhận.
- **Kiểm tải hỗn hợp đo lặp** với 8 người dùng ảo, 3 lượt mỗi bản, warm-up riêng 30 giây và lượt đo 60 giây. Cả 6 lượt có 0 lỗi và 0/100 chuyến lệch ghế ở cuối mỗi loạt.

| Spring Boot | RPS trung vị | p95 trung vị | p99 trung vị |
|---|---:|---:|---:|
| 4.0.8 | 22,70 | 23 ms | 30 ms |
| 4.0.10 | 22,36 | 56 ms | 96 ms |

- **Kiểm thử và bảo mật** đạt 290 bài test Maven. Smoke HTTPS với hai replica xác nhận tìm chuyến trả `200`, OpenAPI trả `404`, body vượt giới hạn trả `413`, yêu cầu đăng nhập thứ 11 trả `429` kèm `Retry-After`. Trivy ngày 03/12/2026 ghi 0 HIGH/CRITICAL trên image cuối.
- Hai JAR dùng để đối chiếu hiệu năng thuộc lần xác minh Pha 2 trước đó. Image dùng để xác minh bảo mật được build từ workspace sau khi bổ sung các cải tiến. Tải nền giữa các lượt có thể khác nhau, nên nguyên nhân tăng độ trễ chưa được xác định. Workflow đã được xác minh tương đương ở local và còn chờ lượt chạy trên GitHub Actions. [Xác minh ban đầu](results/phase2-verification/README.md) · [Đo lặp và xác minh image](results/phase2-repeat-verification/README.md)

## 3. Chạy dự án

### Chạy local bằng Docker Compose

Cần Docker Desktop với Linux containers và Docker Compose. Tạo hai secret Base64 độc lập cho local và một mật khẩu database phát triển trong phiên PowerShell hiện tại.

```powershell
function New-LocalSecret {
    $bytes = [byte[]]::new(32)
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    [Convert]::ToBase64String($bytes)
}
$env:DB_PASSWORD = New-LocalSecret
$env:JWT_SECRET = New-LocalSecret
$env:EMAIL_OTP_SECRET = New-LocalSecret

docker compose config --quiet
@"
services:
  backend:
    environment:
      SPRING_MAIL_HOST: mailpit
"@ | docker compose -f compose.yaml -f - up -d --build

docker compose ps
docker compose logs --tail=100 backend
curl.exe -i http://localhost:8086/api/trips
```

Đoạn cấu hình bổ sung đặt host SMTP trong container. Profile `dev` mặc định dùng `localhost`, nên cần override này cho Mailpit chạy ở container riêng. Dùng lại mật khẩu PostgreSQL nếu volume local đã được khởi tạo. Khi muốn dùng lại cùng cấu hình qua các phiên, lưu giá trị riêng theo [mẫu Docker](../.env.docker.example) và giữ tệp cấu hình cá nhân ngoài Git.

- API local ở `http://localhost:8086`, Swagger ở `http://localhost:8086/swagger-ui/index.html`, Mailpit ở `http://localhost:8026`.
- Flyway áp dụng migration khi backend khởi động. Database mới có thể trả danh sách chuyến rỗng.
- Dừng stack bằng `docker compose down`. Volume PostgreSQL được giữ lại.

Nếu chạy trực tiếp với JDK 21, cấu hình PostgreSQL, hai secret và SMTP theo [hướng dẫn chạy trực tiếp](../docs/06-running-guide.md), rồi chạy `.\mvnw.cmd spring-boot:run` với `SPRING_PROFILES_ACTIVE=dev`. API mặc định ở cổng 8085. Spring Boot chạy trực tiếp cần biến môi trường trong tiến trình.

### Chạy staging HTTPS

Chuẩn bị `TLS_CERT_DIR` chứa `fullchain.pem` và `privkey.pem` khớp hostname. Đặt `STAGING_DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET`, `SMTP_HOST`, `SMTP_USERNAME`, `SMTP_PASSWORD` và `SMTP_FROM` trong PowerShell. SMTP staging cần xác thực và STARTTLS. Cổng HTTPS mặc định là 8443. Nếu subnet gateway trùng mạng Docker hiện có, xem mục staging trong [hướng dẫn chạy](../docs/06-running-guide.md).

```powershell
docker compose -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose -p busbooking-staging -f compose.staging.yaml up -d --build --scale backend=2
docker compose -p busbooking-staging -f compose.staging.yaml ps
```

Chỉ NGINX publish cổng HTTPS. Dùng hostname khớp chứng chỉ khi kiểm tra sau khi khởi động.

## 4. Kiểm tra dự án

### Kiểm thử Maven với database riêng

Cần JDK 21. Lệnh dưới tạo PostgreSQL thử nghiệm tại cổng 55433. Nếu cổng đang bận, đổi cổng host và `TEST_DB_URL` tương ứng.

```powershell
docker run -d --rm --name busbooking-readme-test-db -p 127.0.0.1:55433:5432 -e POSTGRES_DB=busbooking_test -e POSTGRES_USER=busbooking_test -e POSTGRES_PASSWORD=local_test_only postgres:16
docker logs busbooking-readme-test-db
$env:TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:55433/busbooking_test'
$env:TEST_DB_USERNAME = 'busbooking_test'
$env:TEST_DB_PASSWORD = 'local_test_only'
.\mvnw.cmd test
```

Chờ PostgreSQL báo sẵn sàng trước khi chạy Maven. Chạy riêng các ca liên quan bằng `.\mvnw.cmd "-Dtest=TripBookingIntegrationTest,AuthServiceIntegrationTest,AuthRequestRateLimiterTest,ArchitectureTest" test`. Xem báo cáo ở `target/surefire-reports/`. Khi xong, chạy `docker stop busbooking-readme-test-db`. Database này dành cho dữ liệu test.

### Kiểm tra API và email bằng tay

1. Thử `GET /api/trips` qua Swagger. Dùng [requests/auth.http](../requests/auth.http), đổi `baseUrl` thành `http://localhost:8086` nếu chạy Docker. Đăng ký tài khoản test, đọc OTP trong Mailpit, xác minh và đăng nhập để lấy JWT.
2. Tạo hoặc chọn chuyến test còn ghế. Gửi `POST /api/bookings` theo [hợp đồng API](../docs/04-api-design.md) với JWT, một khóa `Idempotency-Key` mới và cùng JSON hai lần. Cả hai trả `201` với cùng ID booking. Giữ khóa rồi đổi tên hành khách hoặc số lượng để kiểm tra `409 IDEMPOTENCY_KEY_CONFLICT`.
3. Với local SMTP đã cấu hình, mở Mailpit để kiểm tra email xác nhận sau khi đặt vé. Hủy bằng `DELETE /api/bookings/{id}`, kiểm tra ghế được hoàn đúng một lần. Các bài Maven kiểm tra thêm rollback và thử gửi lại email khi SMTP lỗi.
4. Trên staging cô lập, dùng tài khoản test không tồn tại để gọi nhanh `POST /api/auth/login` 11 lần từ cùng IP trong một cửa sổ mới. Với ngưỡng mặc định, 10 lần đầu trả `401`, lần thứ 11 trả `429` và có `Retry-After`. [Workflow có đầy đủ lệnh smoke HTTPS](../.github/workflows/security.yml)

### Chạy Locust và kiểm tra tranh ghế cuối

Dùng backend và database **riêng cho kiểm tải**. Cài Locust vào môi trường Python riêng. Chuẩn bị 8 tài khoản USER đã xác minh và các chuyến test `SCHEDULED` còn đủ ghế. Nạp `BUSBOOKING_TEST_JWTS` và `BUSBOOKING_BOOKING_TRIP_IDS` vào PowerShell dưới dạng mảng JSON. Mỗi người dùng ảo cần một token riêng.

```powershell
python -m pip install locust==2.47.0
python load-tests/scripts/mixed_benchmark.py --host http://localhost:8086 --output target/load-run-01 --users 8 --spawn-rate 4 --warmup 30 --duration 60 --runs 3
```

Đường dẫn output phải mới. Đọc `summary.csv` để so sánh RPS, lỗi và p95/p99 theo endpoint. Sau lượt tải, đối chiếu `available_seats + tổng quantity của booking CONFIRMED = seat_capacity` cho từng chuyến test.

Dùng một chuyến test riêng còn đúng một ghế cho ca tranh chấp. Thay 42 bằng ID thật của fixture.

```powershell
python load-tests/scripts/last_seat_test.py --base-url http://localhost:8086 --trip-id 42
```

Kết quả đạt gồm một `201`, các yêu cầu còn lại trả `409 INSUFFICIENT_SEATS`, và chuyến còn 0 ghế. Tạo fixture mới trước khi chạy lại. [Chi tiết fixture và cách đọc kết quả](scripts/load_testing.md)

### Quét Docker image

Cần Docker và Trivy. Build và quét image local bằng cùng tag.

```powershell
docker build -t busbooking:verify .
trivy image --scanners vuln --severity HIGH,CRITICAL --exit-code 1 busbooking:verify
```

Để smoke test chính image đã quét, dùng các biến staging đã cấu hình ở trên và chạy:

```powershell
$env:BUSBOOKING_BACKEND_IMAGE = 'busbooking:verify'
docker compose -p busbooking-staging -f compose.staging.yaml up -d --no-build --scale backend=2
```

GitHub Actions chạy khi push, mở pull request hoặc kích hoạt thủ công. Xem báo cáo trong artifact `trivy-reports` và kết quả kiểm thử trong `maven-test-summaries`. [Workflow bảo mật](../.github/workflows/security.yml)
