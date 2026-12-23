# 6. Hướng dẫn chạy

## Staging qua HTTPS

`compose.staging.yaml` chạy độc lập với Compose phát triển. Cung cấp `TLS_CERT_DIR` chứa `fullchain.pem` và `privkey.pem` phù hợp với tên máy chủ. Cấu hình `STAGING_DB_PASSWORD`, hai khóa độc lập `JWT_SECRET` và `EMAIL_OTP_SECRET`, cùng `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD` và `SMTP_FROM`. Mặc định staging gửi SMTP nội bộ tới Mailpit trên cổng 1025, không bật auth/STARTTLS; chỉ cấu hình SMTP ngoài khi cần gửi qua nhà cung cấp thật. Nếu frontend khác origin, đặt `CORS_ALLOWED_ORIGINS` thành danh sách origin cụ thể.

```powershell
$env:SMTP_HOST = "mailpit"
$env:SMTP_PORT = "1025"
$env:SMTP_AUTH = "false"
$env:SMTP_STARTTLS = "false"
$env:SMTP_FROM = "no-reply@example.invalid"
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml up -d --build
```

NGINX publish HTTPS (mặc định 8443, cấu hình bằng `HTTPS_PORT`). Mailpit chỉ publish HTTP API trên loopback `127.0.0.1:8027` để probe lấy OTP; SMTP vẫn ở mạng nội bộ. PostgreSQL và Redis ở mạng dữ liệu nội bộ; backend không publish cổng host. NGINX chỉ chuyển tiếp `/api/`, giới hạn body 64 KiB và áp hạn mức khởi điểm 30 request/giây/IP với burst 60. Spring vẫn kiểm tra JWT, vai trò, quyền sở hữu và hạn mức xác thực riêng. Tomcat chỉ nhận thông tin chuyển tiếp từ IP cố định của NGINX, và NGINX ghi đè thông tin địa chỉ client. Nếu subnet `172.30.85.0/24` trùng mạng hiện có, cập nhật subnet, dải cấp IP động, IP gateway và regex Tomcat cùng nhau. Giữ IP cố định của gateway ngoài dải cấp IP động.

### Probe nghiệp vụ qua NGINX

Probe dùng email `example.invalid`, mật khẩu/điện thoại ngẫu nhiên và Mailpit; không gửi email ra ngoài hoặc dùng dữ liệu người thật. Các API đăng ký, xác minh, đăng nhập và hồ sơ đều được gọi qua HTTPS NGINX. Script lấy OTP từ Mailpit qua cổng loopback `8027`, kiểm tra status/body, trạng thái `USER`/`emailVerified`, không để lộ OTP/JWT trong phản hồi đăng ký, và xác minh `X-Request-ID`, HSTS, `nosniff` cùng `Cache-Control: no-store`.

Khi staging stack đang chạy và chứng chỉ local nằm ở `dev-certs/fullchain.pem`, chạy từ PowerShell tại gốc repository:

```powershell
py -3 .\scripts\business_probe.py `
  --base-url https://localhost:8443 `
  --mailpit-url http://127.0.0.1:8027 `
  --ca-cert .\dev-certs\fullchain.pem
```

Kết quả thành công kết thúc bằng `BUSINESS PROBE PASSED`. Script chỉ chấp nhận gateway HTTPS và Mailpit HTTP trên localhost. Mỗi lần chạy tạo tài khoản thử mới để có thể chạy lặp lại; stack staging cô lập nên chỉ dùng database thử nghiệm. Workflow CI được cấu hình chạy cùng probe với database và Mailpit dùng riêng cho job, sau đó xóa stack cùng volume.

Kiểm tra HTTPS bằng tên máy chủ khớp chứng chỉ và gọi `GET /api/trips`. Kiểm tra Swagger, DB và cổng backend không được công khai từ host staging. Nếu benchmark qua NGINX, ghi riêng tỷ lệ `429` từ hạn mức ở biên. Dùng chế độ kết nối nội bộ riêng cho benchmark năng lực backend.

Staging bật `AUTH_RATE_LIMIT_SHARED` để các backend dùng chung hạn mức trong PostgreSQL. Có thể chạy staging với `--scale backend=2`. Các replica cần cùng dùng một database và cùng ngưỡng hạn mức. Khi bộ đếm dùng chung gặp lỗi, API xác thực trả `503 RATE_LIMIT_UNAVAILABLE`. Cấu hình ngoài staging mặc định giữ bộ đếm trong tiến trình và có thể bật chế độ chia sẻ bằng `AUTH_RATE_LIMIT_SHARED=true`.

Workflow `.github/workflows/security.yml` chạy khi push, mở/cập nhật pull request, chạy thủ công hoặc theo lịch 03:23 UTC mỗi thứ Hai. Thay đổi chỉ gồm Markdown không khởi chạy pipeline; run cũ cùng nhánh/PR sẽ bị hủy khi có run mới. Workflow chạy Maven verify với PostgreSQL riêng, tạo JaCoCo coverage report và tóm tắt line/branch coverage trong trang run, quét dependency Maven và image backend bằng Trivy, rồi chạy hai replica từ image đã quét. Lỗ hổng HIGH hoặc CRITICAL làm job thất bại. Báo cáo test/coverage, Trivy và ZAP được lưu thành artifact. Kiểm thử HTTPS xác minh probe nghiệp vụ đăng ký/OTP/đăng nhập, API công khai, giới hạn kích thước body và phản hồi `429` kèm `Retry-After` khi vượt hạn mức đăng nhập.

Sau khi các job test, Semgrep, Trivy/staging smoke và ZAP đều thành công, push vào `main` hoặc tag dạng `v*` sẽ build một image release, quét chính image đó rồi publish lên GHCR. Image được gắn tag commit SHA; push vào `main` thêm tag `latest`, còn tag Git `vX.Y.Z` tạo tag image `X.Y.Z`. SBOM CycloneDX và kết quả Trivy được lưu trong artifact `release-image-security`. Job publish dùng `GITHUB_TOKEN` với quyền `packages: write`, không cần PAT riêng. Muốn máy staging kéo image private từ GHCR, cần đăng nhập GHCR trên máy đó; cấu hình Compose chấp nhận `BUSBOOKING_BACKEND_IMAGE` để chọn image.


## 6.1. Các thành phần cần chạy

- **Spring Boot backend:** REST API, mặc định ở `http://localhost:8085` khi chạy local với cấu hình hiện dùng.
- **PostgreSQL:** lưu tài khoản, danh mục, chuyến xe và booking; **Flyway** thực thi/kiểm tra migration khi ứng dụng khởi động.
- **SMTP:** dùng để gửi mã xác thực email (OTP). Có thể dùng **Mailpit** để kiểm tra email trong môi trường phát triển.
- **Swagger/OpenAPI:** thử các endpoint; trong Pha 1 hệ thống có **32 REST API** theo phạm vi đã chốt.

## 6.2. Yêu cầu môi trường

| Công cụ | Yêu cầu / ghi chú |
|---|---|
| Git | Clone source từ GitHub |
| Docker Desktop + Docker Compose | Cách chạy ưu tiên; bật Linux containers |
| JDK 21 | Cần khi build/chạy backend trực tiếp trên Windows |
| Maven | **Không cần cài riêng** nếu dùng Maven Wrapper (`mvnw.cmd`) |
| Python 3.11+ | Dùng để chạy probe nghiệp vụ và một số script kiểm thử; probe chỉ dùng thư viện chuẩn Python |
| PostgreSQL / Redis | Có thể chạy bằng Docker; không cần cài trực tiếp trên Windows nếu Compose đã cung cấp dịch vụ |

Kiểm tra nhanh:

```powershell
java -version
.\mvnw.cmd -v
docker version
docker compose version
```

## 6.3. Chuẩn bị cấu hình

1. Clone repository, mở PowerShell ở thư mục `busbooking/`.
2. Kiểm tra `compose.yaml`, `.env.example` và `src/main/resources/application*.properties` trước khi chạy.
3. Nếu Compose sử dụng `.env`, sao chép mẫu và **tự điền các giá trị còn thiếu**, không đưa mật khẩu/secret thật lên GitHub:

   ```powershell
   if (-not (Test-Path .env)) { Copy-Item .env.example .env }
   ```

   Chỉ dùng lệnh này khi `.env.example` có tồn tại; `.env` là cấu hình cá nhân và phải được `.gitignore` loại trừ.
4. Đảm bảo secret JWT và OTP **khác nhau**, là chuỗi Base64 giải mã ra **ít nhất 32 byte**. Với cấu hình đã được dùng trước đây, các biến quan trọng gồm:

   | Nhóm | Biến tiêu biểu |
   |---|---|
   | Database / pool | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DB_POOL_MAX_SIZE`, `DB_POOL_CONNECTION_TIMEOUT_MS`, `DB_POOL_VALIDATION_TIMEOUT_MS` |
   | Cache / lock | `REDIS_HOST`, `REDIS_PORT`, `DB_LOCK_TIMEOUT_MS` |
   | JWT | `JWT_SECRET`, `JWT_EXPIRATION_MS`, `JWT_ISSUER` |
   | OTP | `EMAIL_OTP_SECRET` |
   | SMTP | `SMTP_HOST`, `SMTP_PORT`, `SMTP_FROM`, `SMTP_AUTH`, `SMTP_STARTTLS`; profile `dev` cố định host `localhost`, dùng `SPRING_MAIL_HOST` để override host |
   | Docs / môi trường | `SPRING_PROFILES_ACTIVE`, `API_DOCS_ENABLED` |

   **Chú ý:** `.env.example` hiện ghi DB ở `5433/busbooking`, khác Compose (`5435/busbooking_dev_fresh`); dùng đúng URL của môi trường thực tế. Spring Boot chạy **trực tiếp bằng Maven không tự đọc `.env`**; Compose chỉ chuyển các biến đã khai báo trong `environment` vào backend, không tự chuyển mọi biến trong `.env`.

## 6.4. Cách 1: Chạy bằng Docker Compose (khuyến nghị)

**Bước 1.** Kiểm tra Compose hợp lệ và xem tên service thực tế: `compose.yaml` có `postgres`, `redis`, `backend`, `mailpit`; PostgreSQL publish `5435:5432`, Redis chỉ publish trên loopback `127.0.0.1:6379`, backend `8086:8085`, Mailpit UI `8026:8025`; SMTP 1025 chỉ dùng trong Docker network.

```powershell
docker compose config --quiet
docker compose config --services
```

Nếu repository chưa có `compose.yaml` hoặc lệnh kiểm tra báo lỗi, **không tiếp tục với lệnh khởi chạy**; kiểm tra lại bản bàn giao và cấu hình cần thiết.

**Bước 2.** Build và khởi động các service được định nghĩa trong Compose. Backend chờ PostgreSQL và Redis khỏe mạnh trước khi chạy. **Hạn chế SMTP hiện tại:** backend bật `dev`, đặt `SMTP_HOST=mailpit`, nhưng `application-dev.properties` cố định `spring.mail.host=localhost`. Cần override `SPRING_MAIL_HOST=mailpit` trong môi trường backend để dùng Mailpit qua network; chỉ thêm biến này vào `.env` chưa đủ vì Compose chưa chuyển nó vào container. Cấu hình hiện tại chưa sửa và luồng OTP qua Compose chưa được xác minh hoạt động:

```powershell
docker compose up -d --build
docker compose ps
```

**Bước 3.** Xem log khởi động để kiểm tra kết nối database và Flyway:

```powershell
docker compose logs --tail=100
docker compose logs -f
```

Thoát chế độ xem log bằng `Ctrl+C` (không dừng container).

**Bước 4.** Mở Swagger tại `http://localhost:8086/swagger-ui/index.html`, Mailpit UI tại `http://localhost:8026`; đối chiếu **cổng host trong `docker compose ps`** nếu môi trường đã đổi cổng. Việc backend trả HTTP không xác nhận luồng OTP hoạt động khi còn hạn chế SMTP nêu trên.

**Dừng hệ thống** (không xóa database volume):

```powershell
docker compose down
```

> **Không dùng `docker compose down -v`** khi muốn giữ dữ liệu. Compose hiện có backend service; khi dùng cách 2 để chạy Java local, dừng backend Compose nếu đang chạy (`docker compose stop backend`), chỉ khởi động `postgres` và dùng SMTP truy cập được từ host theo mục 6.5.

## 6.5. Cách 2: Chạy Spring Boot trực tiếp trên Windows

Dùng cách này khi cần debug backend bằng VS Code/IntelliJ hoặc khi Compose chỉ chạy các dịch vụ phụ trợ.

**Bước 1.** Khởi động PostgreSQL và Redis (có thể dùng `docker compose up -d postgres redis`) cùng SMTP thử nghiệm trước; kiểm tra host/port đang publish:

```powershell
docker ps
```

Mailpit trong Compose không publish SMTP 1025 ra host, nên backend local không dùng được cổng đó của service này. Có thể chạy **một container Mailpit riêng** cho backend local, miễn là cổng 1025/8025 chưa bị chiếm:

```powershell
docker run -d --name busbooking-auth-mailpit `
  -p 127.0.0.1:1025:1025 `
  -p 127.0.0.1:8025:8025 `
  axllent/mailpit:v1.27.8
```

Mailpit UI: `http://localhost:8025`. Nếu container đã tồn tại, dùng `docker start busbooking-auth-mailpit` thay vì `docker run` lần nữa.

**Bước 2.** Khai báo biến môi trường cho tiến trình PowerShell. Ví dụ dưới dùng PostgreSQL của `compose.yaml` tại `5435/busbooking_dev_fresh`; nếu tự tạo database khác, thay cả cổng và tên DB theo môi trường thực tế. Cung cấp mật khẩu/secret **của môi trường phát triển**, không đưa chúng vào source code:

```powershell
$env:SPRING_PROFILES_ACTIVE = "dev"
$env:DB_URL = "jdbc:postgresql://localhost:5435/busbooking_dev_fresh"
$env:DB_USERNAME = "busbooking_user"
$env:DB_PASSWORD = Read-Host "Mật khẩu PostgreSQL dev"

# Tạo hai secret độc lập dùng trong phiên demo.
# Giữ giá trị ổn định nếu muốn JWT/OTP còn hiệu lực sau restart.
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$jwtBytes = New-Object byte[] 32
$otpBytes = New-Object byte[] 32
$rng.GetBytes($jwtBytes)
$rng.GetBytes($otpBytes)
$env:JWT_SECRET = [Convert]::ToBase64String($jwtBytes)
$env:EMAIL_OTP_SECRET = [Convert]::ToBase64String($otpBytes)
$rng.Dispose()
$env:JWT_ISSUER = "busbooking"
$env:JWT_EXPIRATION_MS = "86400000"

$env:SPRING_MAIL_HOST = "127.0.0.1" # Override host cố định của profile dev
$env:SMTP_PORT = "1025"
$env:SMTP_AUTH = "false"
$env:SMTP_STARTTLS = "false"
$env:SMTP_FROM = "noreply@example.com"
$env:API_DOCS_ENABLED = "true"
$env:BOOTSTRAP_SUPER_ADMIN_ENABLED = "false"
```

**Bước 3.** Build và chạy. Với DB mới chưa có quản trị viên, trước khi chạy hãy đặt `$env:BOOTSTRAP_SUPER_ADMIN_ENABLED = "true"` thay giá trị `false` ở trên và khai báo `BOOTSTRAP_SUPER_ADMIN_EMAIL`, `BOOTSTRAP_SUPER_ADMIN_PASSWORD`, `BOOTSTRAP_SUPER_ADMIN_FULL_NAME`, `BOOTSTRAP_SUPER_ADMIN_PHONE` trong cùng phiên PowerShell. Bootstrap chỉ cho profile `dev`/`test`, tạo tài khoản mới chưa xác minh, không nâng quyền/reset tài khoản cũ hoặc thay SUPER_ADMIN khác. Xác minh OTP qua Mailpit trước khi login; sau khởi tạo đặt lại flag `false`. Compose hiện cố định flag `false` và chưa chuyển bốn biến tài khoản, nên quy trình này áp dụng cho backend local:

```powershell
.\mvnw.cmd -DskipTests clean package
.\mvnw.cmd spring-boot:run
```

Ứng dụng sử dụng cấu hình `dev` trong phiên PowerShell trên. Khi chạy bằng IDE, cần khai báo **cùng các biến môi trường** trong Run Configuration. Nếu PostgreSQL/SMTP chạy **trong container** và backend cũng chạy **trong container**, không dùng `localhost` để kết nối container khác; thay bằng hostname/service tương ứng của Docker network.

## 6.6. Kiểm tra sau khi khởi chạy

### Monitoring và request logs (Phase 2)

Actuator cung cấp `GET /actuator/health` (readiness/liveness) và `GET /actuator/metrics`. Với Compose, dùng cổng host `8086`; chạy local dùng `8085`. Health được truy cập công khai nhưng không tiết lộ chi tiết dependency; metrics chỉ dành cho tài khoản `ADMIN` hoặc `SUPER_ADMIN` và cần Bearer JWT. Khi deployment, vẫn nên giới hạn cổng quản trị bằng network policy hoặc reverse proxy. Có thể đổi cổng quản trị bằng `MANAGEMENT_SERVER_PORT` nếu cần tách khỏi API.

Các HTTP request trả `X-Request-Id` và log một dòng gồm `requestId`, method, path, status, thời gian xử lý. Client có thể gửi ID hợp lệ (tối đa 64 ký tự chữ/số, `-`, `_`, `.`) để nối log; ID khác định dạng sẽ được thay bằng UUID. Không log query string, body, headers, email, số điện thoại hoặc thông điệp exception. Micrometer tự thu `http.server.requests` và HikariCP pool gauges; histogram latency bật để quan sát phân vị. Metric `busbooking.lock.wait` có tag `resource=trip|booking` đo thời gian chờ truy vấn pessimistic lock; đây là thời gian call lấy khóa, không phải toàn bộ thời gian transaction.

Kiểm tra nhanh:

```powershell
Invoke-RestMethod http://localhost:8085/actuator/health
$adminToken = Read-Host "JWT của tài khoản ADMIN/SUPER_ADMIN"
$metricsHeaders = @{ Authorization = "Bearer $adminToken" }
Invoke-RestMethod http://localhost:8085/actuator/metrics/http.server.requests -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/hikaricp.connections.active -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/busbooking.lock.wait -Headers $metricsHeaders
```

Metric lock xuất hiện sau khi có luồng tương ứng; các tag `resource` là `trip`, `booking` và `idempotency`. Metric đo thời gian gọi truy vấn lấy khóa (bao gồm round-trip DB và thời gian chờ khóa), không cô lập riêng thời gian chờ trong PostgreSQL. Hikari `active`, `pending`, `max` và `timeout` giúp phân biệt chờ connection với chờ row lock. Cache `gets` có tag cache/result để theo dõi hit/miss.

```powershell
Invoke-RestMethod "http://localhost:8085/actuator/metrics/busbooking.lock.wait?tag=resource:trip" -Headers $metricsHeaders
Invoke-RestMethod "http://localhost:8085/actuator/metrics/busbooking.lock.wait?tag=resource:booking" -Headers $metricsHeaders
Invoke-RestMethod "http://localhost:8085/actuator/metrics/busbooking.lock.wait?tag=resource:idempotency" -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/hikaricp.connections.pending -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/hikaricp.connections.active -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/hikaricp.connections.max -Headers $metricsHeaders
Invoke-RestMethod http://localhost:8085/actuator/metrics/cache.gets -Headers $metricsHeaders
```

### Redis cache và kiểm tra booking đồng thời

Cache dùng JSON có kiểu rõ ràng, prefix phiên bản `busbooking:v1`, TTL 10 phút cho địa điểm và 15 giây cho tìm chuyến. Thay đổi địa điểm, tuyến, chuyến, xe, nhà xe hoặc booking xóa cache liên quan sau khi transaction commit. `GET /api/trips/{id}` và `/seats` không cache. Trường `availableSeats` trong kết quả tìm chuyến có thể trễ tối đa TTL; `POST /api/bookings` vẫn khóa trip và kiểm tra/cập nhật PostgreSQL nên không thể đặt dựa trên số ghế cache.

Chạy backend local thì Redis của Compose ở `localhost:6379`; chạy toàn bộ bằng Compose thì backend kết nối nội bộ tới host `redis`. Khi test profile, cache dùng bộ nhớ cục bộ để test không bắt buộc phải có Redis.

Để so sánh cache-off/cache-on trên cùng môi trường, fixture và tải, chạy lần lượt với `SPRING_CACHE_TYPE=none` rồi `SPRING_CACHE_TYPE=redis`. Mặc định Compose dùng Redis; biến môi trường PowerShell có thể ghi đè giá trị trong `.env`:

```powershell
$env:SPRING_CACHE_TYPE = "none"
docker compose up -d --force-recreate backend
# Chạy cùng bài tải, ghi lại latency và tải PostgreSQL.

$env:SPRING_CACHE_TYPE = "redis"
docker compose up -d --force-recreate backend
# Chạy lại đúng fixture/workload; đọc cache.gets với JWT ADMIN/SUPER_ADMIN.
```

Để xác nhận hit và vô hiệu hóa, gọi cùng request hai lần; sau đó thay đổi địa điểm hoặc booking và gọi lại để kiểm tra dữ liệu mới. Redis giữ cache tạm, không phải nơi lưu dữ liệu nghiệp vụ.

Đo tải booking chỉ trên database test/fixture riêng. Tạo ít nhất 8 tài khoản USER test đã xác minh và các chuyến `SCHEDULED` còn đủ ghế, rồi đặt token/ID vào biến môi trường:

```powershell
$env:BUSBOOKING_TEST_JWTS = '["<jwt-user-1>","<jwt-user-2>","<jwt-user-3>","<jwt-user-4>","<jwt-user-5>","<jwt-user-6>","<jwt-user-7>","<jwt-user-8>"]'
$env:BUSBOOKING_BOOKING_TRIP_IDS = "[101,102,103,104,105,106,107,108]"
locust -f load-tests/scripts/mixed_locust.py --host http://localhost:8085 --headless -u 8 -r 4 -t 60s --csv mixed --only-summary
```

Kịch bản trộn tìm chuyến, xem chi tiết, đặt rồi hủy; `409 INSUFFICIENT_SEATS` được thống kê riêng. Sau lượt tải, xem lock/Hikari/cache metrics và đối chiếu cân bằng ghế trong PostgreSQL. Để xác minh đúng tranh chấp ghế cuối, dùng database test riêng chỉ còn một ghế:

```powershell
$env:BUSBOOKING_TEST_JWTS = '["<jwt-user-1>","<jwt-user-2>","<jwt-user-3>","<jwt-user-4>","<jwt-user-5>","<jwt-user-6>","<jwt-user-7>","<jwt-user-8>"]'
python .\load-tests\scripts\last_seat_test.py --base-url http://localhost:8085 --trip-id 42
```

Kết quả mong đợi là đúng một request `201`, các request còn lại `409 INSUFFICIENT_SEATS`, và database còn 0 ghế trống. Dùng fixture mới hoặc khôi phục database sau lượt chạy.

Với backend local cổng 8085 hoặc Compose publish 8086, khi tài liệu API được bật:

| Thành phần | URL |
|---|---|
| Swagger UI | http://localhost:8085/swagger-ui/index.html (local); http://localhost:8086/swagger-ui/index.html (Compose) |
| OpenAPI JSON | http://localhost:8085/v3/api-docs (local); http://localhost:8086/v3/api-docs (Compose) |
| Base API | http://localhost:8085/api (local); http://localhost:8086/api (Compose) |
| Mailpit (nếu có) | http://localhost:8025 (container riêng cho local); http://localhost:8026 (Compose) |

Kiểm tra HTTP và xuất đặc tả API từ **ứng dụng đang chạy**:

```powershell
Invoke-WebRequest http://localhost:8085/v3/api-docs `
  -OutFile docs/openapi.json
```

Swagger có thể bị tắt ngoài profile `dev`/`test` nếu chưa bật `API_DOCS_ENABLED`; **404 từ Swagger không đồng nghĩa backend bị lỗi**.

**Luồng kiểm tra chức năng tối thiểu:**

1. `POST /api/auth/register` — đăng ký một email thử nghiệm; chưa nhận JWT.
2. Mở Mailpit hoặc hộp thư đã cấu hình để lấy OTP; gọi `POST /api/auth/verify-email`.
3. `POST /api/auth/login` — nhận JWT, dùng Swagger **Authorize** với Bearer token.
4. `GET /api/auth/me`, `GET /api/locations`, `GET /api/trips?page=0&size=20` — kiểm tra xác thực và dữ liệu công khai; API chuyến trả metadata trang qua các header `X-Page-*` và `X-Total-*`.
5. `POST /api/bookings` — tạo booking cho chuyến còn ghế; kiểm tra xem/hủy booking theo quyền.
6. Dùng tài khoản có quyền phù hợp để thử API quản trị; `USER` không được truy cập endpoint chỉ dành cho `ADMIN`/`SUPER_ADMIN`.

Chi tiết request/response, quyền và 32 endpoint: [`04-api-design.md`](04-api-design.md). `docs/openapi.json` hiện còn lỗi response/validation và chứa `/error` nội bộ; chỉ xuất lại JSON không bảo đảm các lỗi đặc tả đã được sửa.

## 6.7. Kiểm thử và benchmark

```powershell
# Chạy các bài kiểm thử Maven; cần môi trường test và database test độc lập
.\mvnw.cmd test

# Build JAR để đóng gói/bàn giao
.\mvnw.cmd -DskipTests clean package
```

**Không trỏ integration test vào database development có dữ liệu cần giữ.** Kiểm tra `application-test.properties`, `TEST_DB_URL` và các biến liên quan trước khi chạy test. Lệnh `test` mặc định chưa bao gồm các class `*SmokeIT`. Có thể chạy riêng bằng `.\mvnw.cmd "-Dtest=AuthLiveHttpSmokeIT,SuperAdminLiveHttpSmokeIT,SmtpMailpitSmokeIT" test` khi database test và Mailpit sẵn sàng.

Baseline hiệu năng GET Trip / POST Booking Pha 1 trên Kaggle CPU, script Locust, dữ liệu giả lập và kết quả nằm ở [`../load-tests/`](../load-tests/). Bài benchmark Kaggle chạy Java + PostgreSQL + Locust trong notebook, **không yêu cầu Docker bên trong Kaggle**.

### JUnit cho yêu cầu đặt vé gửi lại

Mục tiêu là kiểm tra mỗi tài khoản chỉ bị trừ ghế một lần khi gửi lại cùng yêu cầu với cùng `Idempotency-Key`. Quy tắc trả về mã vé và trạng thái hiện tại được mô tả trong [thiết kế API](04-api-design.md).

```powershell
# Chỉ chạy unit test, dùng Mockito
.\mvnw.cmd "-Dtest=BookingServiceTest" test

# Chạy cả unit test và integration test với PostgreSQL riêng
.\mvnw.cmd "-Dtest=BookingServiceTest,TripBookingIntegrationTest" test
```

Lệnh thứ hai dùng profile `test`. Có thể chạy PostgreSQL trực tiếp trên Windows. Mặc định, [application-test.properties](../src/main/resources/application-test.properties) kết nối đến `localhost:55433/busbooking_test`. Dùng các biến `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD` để chọn máy chủ, cổng và tài khoản khác. Flyway tạo các bảng khi chạy test.

Các test tìm kiếm và phát hiện trùng tên địa điểm, nhà xe cần PostgreSQL chuyển đúng chữ hoa tiếng Việt. Kiểm tra bằng `SELECT lower('BẾN') = 'bến';` trong database test. Kết quả cần là `true`. Nếu đã có role `busbooking_test`, bạn có thể tạo database mới trên PostgreSQL 16 với ICU bằng lệnh sau.

```sql
CREATE DATABASE busbooking_test OWNER busbooking_test TEMPLATE template0
    ENCODING 'UTF8' LOCALE_PROVIDER icu ICU_LOCALE 'vi-VN';
```

| Phạm vi | Phương thức JUnit | Kết quả cần kiểm tra |
|---|---|---|
| Có sẵn | `concurrentBookingRetriesReuseBookingAndRejectChangedPayload` | Hai yêu cầu đồng thời trả cùng vé và chỉ trừ một ghế. Đổi dữ liệu với cùng khóa trả `409 IDEMPOTENCY_KEY_CONFLICT`. |
| Có sẵn | `bookingLifecyclePersistsValuesProtectsOwnershipAndRestoresSeats` | Người dùng khác nhận `403` khi đọc vé. Chủ vé hủy thành công và được hoàn ghế một lần. |
| Mở rộng | `rollingBackBookingAlsoRollsBackConfirmationEvent` | Sau rollback, PostgreSQL không còn vé, khóa hay sự kiện gửi thư. Số ghế được khôi phục. Dùng lại khóa tạo đúng một vé. Khi xác nhận vé, hệ thống tạo một sự kiện mới. |
| Mới, 3 ca | `create_whenIdempotencyKeyIsInvalid_shouldRejectBeforeReservingSeats` | Khóa rỗng, chứa khoảng trắng hoặc dài 129 ký tự bị từ chối trước khi gọi repository hay ghi sự kiện gửi thư. |
| Mới | `sameIdempotencyKeyIsIndependentForEachUser` | Hai tài khoản dùng cùng khóa và dữ liệu nhận hai vé riêng. Mỗi tài khoản gửi lại vẫn nhận đúng vé của mình. Chuyến xe còn 2 trong 4 ghế. |
| Mới | `retryAfterCancellationReturnsCancelledBookingWithoutReservingSeatsAgain` | Gửi lại sau khi hủy trả `201` với ID và mã vé cũ, trạng thái `CANCELLED`. PostgreSQL vẫn có đúng một vé và đủ 4 ghế trống. |

Ba phương thức mới bổ sung 5 lượt kiểm thử vào [BookingServiceTest](../src/test/java/com/example/busbooking/business/BookingServiceTest.java) và [TripBookingIntegrationTest](../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java).

## 6.8. Xử lý lỗi thường gặp

| Hiện tượng | Kiểm tra / xử lý |
|---|---|
| `Connection refused` PostgreSQL | `docker compose ps` hoặc `docker ps`; kiểm tra đúng **cổng host**, database, user, password và network |
| Thanh toán giả lập | Xem [simulated payment guide](simulated-payment-guide.md); không chuyển tiền thật |
| Flyway checksum mismatch / missing table | Đối chiếu migration **V1–V22** với lịch sử DB; **không tự ý sửa migration cũ, tắt validation hoặc chạy `flyway repair`** để che lỗi |
| Backend không lên vì JWT/OTP secret | Kiểm tra hai secret Base64 khác nhau, tối thiểu 32 byte sau giải mã |
| Không nhận OTP | Kiểm tra SMTP và Mailpit; profile `dev` cố định host `localhost`, cần `SPRING_MAIL_HOST` để override. Compose chưa chuyển biến này; backend local cần SMTP publish ra host |
| Swagger trả 404 | Kiểm tra profile `dev`, `API_DOCS_ENABLED` và cổng publish backend |
| HTTP `401` / `403` | Kiểm tra JWT, trạng thái xác minh email, role và ownership; đây có thể là phản hồi phân quyền đúng |
| HTTP `429` khi thử auth | Rate limit đăng ký/đăng nhập/OTP; chờ hết cửa sổ giới hạn thay vì gọi liên tục |
| Port 8085/8086/5435/1025/8025/8026 bị chiếm | Dùng `docker ps`, `Get-NetTCPConnection -State Listen`; điều chỉnh cổng phù hợp trong cấu hình |
| Chạy Java trong container không kết nối được DB | JDBC URL không được dùng `localhost` để chỉ container PostgreSQL khác; dùng tên service/network thực tế |

