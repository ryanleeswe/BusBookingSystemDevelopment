# Báo cáo Gateway / NGINX

**Ngày cập nhật:** 18/12/2026  
**Phạm vi:** Cổng tiếp nhận (ingress) cho backend BusBooking trên môi trường staging.

## Kiến trúc

```text
Client / Postman
  -> HTTPS :8443 (cổng trên máy host)
  -> NGINX gateway (kết thúc TLS, giới hạn request, tạo request ID)
  -> backend:8085 trên mạng ingress riêng
  -> PostgreSQL và Redis trên mạng dữ liệu nội bộ
```

Compose staging chỉ mở HTTPS của NGINX trên loopback. API HTTP của Mailpit cũng chỉ mở trên loopback để probe nghiệp vụ giả lập. Mailpit kết nối mạng dữ liệu nội bộ để gửi SMTP và một mạng bridge `probe_access` riêng để probe trên host đọc OTP; Mailpit không tham gia mạng ingress của NGINX. Backend không mở cổng ra host, chỉ tham gia mạng ingress và mạng dữ liệu. PostgreSQL và Redis chỉ ở mạng dữ liệu nội bộ. Redis phục vụ cache đọc danh mục có TTL ngắn; profile staging dùng PostgreSQL để chia sẻ trạng thái rate limit xác thực (`AUTH_RATE_LIMIT_SHARED=true`). Không dịch vụ dữ liệu nào được publish cổng ra host.

NGINX xử lý TLS 1.2/1.3, giới hạn body 64 KiB, timeout nhận body 10 giây, giới hạn request theo IP (30 request/giây, burst 60), timeout upstream và ghi đè header chuyển tiếp. Spring vẫn chịu trách nhiệm JWT, vai trò, quyền sở hữu và CORS của ứng dụng. Gateway xóa các header `Forwarded` và host/port chuyển tiếp không đáng tin cậy, đồng thời ghi đè `X-Forwarded-For` bằng địa chỉ kết nối trực tiếp. Backend chỉ tin header chuyển tiếp từ địa chỉ staging cố định của gateway.

## Thay đổi đã thực hiện

### Cân tải và xử lý upstream lỗi

API hiện chuyển tiếp qua upstream NGINX có tên, thay vì dùng URL biến đổi cho từng lần proxy. Upstream dùng DNS nội bộ của Docker, vùng trạng thái peer chia sẻ và thuật toán `least_conn`; NGINX làm mới danh sách replica backend mỗi 10 giây. Cấu hình này cần NGINX Open Source 1.27.3 trở lên, phiên bản hỗ trợ phân giải DNS động cho upstream. Image `nginx:stable-alpine` cần tiếp tục đáp ứng phiên bản tối thiểu này.

Khi có lỗi kết nối/đọc upstream hoặc nhận 502/503/504, NGINX thử peer khác một lần nếu có. Connect timeout là một giây; một lần kết nối lỗi đánh dấu peer không khả dụng trong năm giây. Cấu hình không bật `non_idempotent`, vì vậy NGINX không gửi lại booking POST sau khi đã chuyển request tới backend. Cơ chế phát hiện peer lỗi là thụ động, không phải health check chủ động cho từng backend. Health check Compose tiếp tục gọi API qua gateway.

Access log của gateway được ghi ra stdout container, gồm request ID, trạng thái, tổng thời gian request, địa chỉ/trạng thái upstream và thời gian phản hồi upstream. URI trong log không có query parameter. Có thể xem replica xử lý request và kiểm tra failover bằng `docker compose logs gateway`, mà không trả địa chỉ backend nội bộ cho client.

Đã cập nhật `deploy/nginx/staging.conf` để:

- Dùng upstream `least_conn` có làm mới DNS Docker, phát hiện peer lỗi thụ động và retry có giới hạn. Booking POST không được cấu hình để gửi lại.
- Ghi địa chỉ upstream, trạng thái và thời gian xử lý vào stdout; bỏ query parameter khỏi access log.
- Tạo `X-Request-ID` tại gateway, trả lại cho client và chuyển cùng ID tới backend.
- Thêm header bảo mật `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer` và HSTS cho phản hồi TLS.
- Giữ header bảo mật trên phản hồi rate limit tùy chỉnh; named location có chỉ thị `add_header` riêng.
- Ẩn bản sao header bảo mật do backend trả về để client chỉ nhận một giá trị thống nhất từ gateway.
- Tắt thông tin phiên bản NGINX và đặt timeout gửi tới upstream là 30 giây.

Workflow `.github/workflows/security.yml` đã được cập nhật để smoke test chạy `nginx -t` trong gateway; xác nhận mỗi header bảo mật chỉ xuất hiện một lần; kiểm tra CORS cho origin được phép/bị từ chối; kiểm tra header trên lỗi 429 của quota xác thực; và gửi burst catalog chỉ đọc song song để xác nhận NGINX trả 429 kèm `Retry-After` và header bảo mật.

Đã bổ sung Redis vào `compose.staging.yaml` và cấu hình cả hai backend replica dùng Redis đó. Probe `/api/trips` ban đầu trả 500 vì staging chưa có Redis mà `TripSearchReadCache` cần. Sau khi thêm Redis, health check và điều kiện chờ Redis trước khi chạy backend, probe trả 200.

Đã thêm `scripts/business_probe.py` để kiểm tra lặp lại luồng đăng ký giả lập, nhận OTP qua Mailpit, xác minh email, đăng nhập và đọc hồ sơ đã xác thực qua HTTPS gateway. Script kiểm tra status/body/header, không in OTP/JWT và chỉ chấp nhận URL dịch vụ trên localhost. `compose.staging.yaml` chỉ publish API Mailpit ở `127.0.0.1:8027` để lấy OTP; SMTP vẫn ở mạng nội bộ. Mạng bridge riêng cho phép Docker Desktop publish cổng loopback mà không đưa Mailpit vào mạng ingress NGINX. CI cấu hình SMTP dùng Mailpit và chạy probe trên staging tạm.

HSTS phù hợp vì máy chủ chỉ lắng nghe HTTPS. Proxy không đặt Content-Security-Policy vì API trả response chứ không phục vụ giao diện trình duyệt; danh sách CORS vẫn do Spring quản lý qua `CORS_ALLOWED_ORIGINS`.

## Bảng kiểm chứng

| Hạng mục | Kết quả mong đợi | Kết quả |
|---|---|---|
| Cấu hình Compose | Không thiếu biến hoặc sai cấu hình | Đã qua với biến cục bộ giả lập (`docker compose ... config --quiet`) |
| Chứng chỉ TLS cục bộ | SAN có `localhost` và `127.0.0.1`; private key đọc được | Đã qua với OpenSSL 3.2.4 |
| Dịch vụ staging | PostgreSQL, Redis khỏe; hai backend và gateway đang chạy | Đã kiểm tra lại 18/12/2026: hai backend, gateway, PostgreSQL, Redis và Mailpit đều Up/healthy |
| Kiểm tra NGINX (`nginx -t`) | Cú pháp hợp lệ với chứng chỉ/key đã mount | Đã qua cục bộ ngày 18/12/2026 với NGINX 1.30.9; CI cũng có smoke test |
| `GET /api/trips` qua HTTPS | Phản hồi backend qua gateway, có request ID và header bảo mật | Đã qua; kiểm tra lại ngày 17/12/2026, gateway HTTPS cục bộ trả 200 |
| Probe nghiệp vụ giả lập | Đăng ký qua NGINX, lấy OTP ở Mailpit, xác minh, đăng nhập, đọc `/api/auth/me`; không in thông tin xác thực | Đã qua ba lần cục bộ ngày 17/12/2026 với hai backend replica; lần cuối xác nhận Flyway V22 và USER giả lập đã xác minh trong DB staging; cũng có trong CI |
| CORS qua gateway | Origin cho phép được phản hồi; origin không được phép bị từ chối | Đã qua: origin hợp lệ trả 200 kèm ACAO; origin lạ trả 403, không có ACAO |
| Đường dẫn lạ và `/v3/api-docs` | Gateway trả 404 | Đã qua: `/v3/api-docs` trả 404 |
| Body lớn hơn 64 KiB | Trả 413 | Đã qua: body 65.537 byte trả 413 |
| Vượt quota đăng nhập của ứng dụng | Trả 429 có `Retry-After` và header bảo mật gateway | Đã qua cục bộ qua IPv4: 10 request trả 401, request thứ 11 trả 429; CI cũng kiểm tra |
| Quota theo IP tại NGINX | `limit_req` trả 429, kèm header bảo mật và `Retry-After` | Đã thêm vào CI với 120 request catalog chỉ đọc chạy song song; thử song song cục bộ chưa gửi được request do lỗi TLS Windows Schannel |
| Giả mạo header chuyển tiếp | Backend thấy địa chỉ/protocol đã được gateway ghi đè | Chưa chạy |
| Không publish cổng backend/DB/cache | Backend, PostgreSQL, Redis không mở cổng ra host; API Mailpit chỉ ở loopback | Đã qua khi kiểm tra Compose; chỉ HTTPS NGINX và API Mailpit loopback được publish |
| Phân phối và xử lý lỗi backend | Request tới cả hai replica; GET an toàn có thể retry sang peer khác | Đã qua cục bộ ngày 18/12/2026: lượt cuối 20/20 GET trả 200, chia 10/10. Khi dừng một backend, 10/10 GET vẫn trả 200; request retry sang peer khỏe trong 1,012 giây. |

## Chạy cục bộ

Mô hình Compose đã được kiểm tra với file biến cục bộ. Backend, PostgreSQL và Redis không mở cổng ra host; NGINX publish cổng 8443; API HTTP Mailpit chỉ publish ở loopback 8027. Mailpit dùng mạng bridge `probe_access` riêng cho cổng probe và mạng dữ liệu vẫn là internal. Chứng chỉ localhost tự ký hạn bảy ngày và private key nằm trong `dev-certs/` đã ignore; `.env.staging.local` chứa thông tin DB/JWT/OTP ngẫu nhiên cục bộ và được ignore. SMTP staging dùng Mailpit cục bộ (`mailpit:1025`, tắt auth/STARTTLS); không gửi email tới dịch vụ ngoài.

Để khởi chạy staging:

```powershell
$env:SMTP_HOST = "mailpit"
$env:SMTP_PORT = "1025"
$env:SMTP_AUTH = "false"
$env:SMTP_STARTTLS = "false"
$env:SMTP_FROM = "no-reply@example.invalid"
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml config --quiet
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml up -d --build --scale backend=2
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml ps
py -3 scripts/business_probe.py --base-url https://localhost:8443 --mailpit-url http://127.0.0.1:8027 --ca-cert dev-certs/fullchain.pem
```

### Đo cân tải và failover (18/12/2026)

Stack cục bộ dùng NGINX 1.30.9, hai backend replica, PostgreSQL/Redis trong Compose và chứng chỉ TLS cục bộ. `nginx -t` thành công sau mỗi lần cập nhật cấu hình. Lượt đầu gồm 20 request tuần tự `GET /api/trips` qua `https://localhost:8443`; tất cả trả HTTP 200, chia 9/11 giữa hai peer. Sau khi chỉnh failover, lượt cuối có 20/20 HTTP 200, chia đều 10 request tới `172.30.85.129:8085` và 10 request tới `172.30.85.130:8085`. Đây là kiểm tra phân phối nhỏ theo request tuần tự, không phải benchmark thông lượng.

Lần dừng backend đầu tiên phát hiện failover chậm: với connect timeout 5 giây và `max_fails=2`, một trong mười GET trả 504 sau 5,001 giây; chín request còn lại trả 200. Sau đó cấu hình đổi connect timeout thành 1 giây và `max_fails=1`. Khi chạy lại, cả mười GET đều trả HTTP 200. Request ban đầu được gửi tới peer đã dừng có upstream status `504, 200` và upstream time `1.001, 0.011` giây, tổng thời gian 1,012 giây; các request tiếp theo đi tới peer còn sống trong khoảng 5–11 ms. Replica đã dừng được khởi động lại sau từng lượt.

Kết quả xác nhận failover thụ động cho GET an toàn với retry có giới hạn. Request đầu tiên vẫn có thể chậm khoảng một giây trong lúc nhận ra peer đã dừng. Kết quả này chưa chứng minh thông lượng tải cao, không gián đoạn tuyệt đối hoặc hành vi retry POST; booking POST cố ý không được dùng làm probe. Khi trình bày, có thể nói: “Gateway chia request qua hai replica; GET được retry thành công khi một replica dừng”, đồng thời nêu độ trễ khoảng một giây của request đầu và cỡ mẫu nhỏ.

Để xem replica nào xử lý request, gửi một loạt GET rồi xem log:

```powershell
docker compose --env-file .env.staging.local -p busbooking-staging -f compose.staging.yaml logs gateway
```

Các trường `upstream_addr`, `upstream_status` và `upstream_time` cho biết peer, status và thời gian, kể cả khi có retry. Để tái hiện lỗi, dừng tạm một backend, gửi GET chỉ đọc qua gateway rồi khởi động lại backend; không dùng booking thật làm probe failover.

Dùng Postman với `https://localhost:8443/api/trips` (hoặc `https://127.0.0.1:8443/api/trips`) và tin cậy chứng chỉ tự ký cục bộ. Xác nhận response có `X-Request-ID`, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy` và `Strict-Transport-Security`. Các kiểm tra runtime trước đó đã xác nhận cú pháp NGINX, catalog HTTPS, CORS cho phép/từ chối, chặn docs, giới hạn body 413 và quota đăng nhập. Ngày 16/12/2026, stack Compose chạy lại với hai backend và gateway Up, PostgreSQL/Redis healthy, `nginx -t` qua và catalog HTTPS trả 200. Probe nghiệp vụ đã có trong CI; kết quả GitHub Actions từ xa chưa được ghi nhận. Quota theo IP của NGINX vẫn chưa chạy thành công cục bộ vì client curl song song trên Windows gặp lỗi Schannel trước khi gửi request; CI có bài quota trên Linux, cùng quota xác thực dùng chung và kiểm tra image replica.

## Ranh giới triển khai

Subnet ingress cố định và IP gateway phải khớp với `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`. Nếu đặt thêm load balancer trước NGINX, hãy cấu hình và giới hạn nguồn `real client IP` đáng tin cậy trước khi dùng IP cho quota; không tin header chuyển tiếp do client tự gửi.

## Hướng kiến trúc và nghiệp vụ tiếp theo

Đây là đề xuất backlog, chưa nằm trong phần gateway vừa làm. Source hiện có giữ ghế bằng PostgreSQL, tạo booking có idempotency (`BookingService`, `Booking`, migration V17), scheduler giải phóng ghế hết hạn và PostgreSQL outbox gửi email xác nhận (migration V18). Source chưa có adapter thanh toán hoặc trạng thái payment; trạng thái booking hiện là `PENDING`, `CONFIRMED`, `CANCELLED`, `EXPIRED`.

| Ưu tiên | Đề xuất | Vì sao phù hợp với hệ thống vé xe | Bàn giao đầu tiên |
|---:|---|---|---|
| 1 | Thiết kế vòng đời thanh toán trước khi tích hợp nhà cung cấp thật | Hệ thống có giữ chỗ nhưng chưa mô hình hóa ủy quyền, thành công/thất bại, hoàn tiền và callback; đây là ranh giới nghiệp vụ còn thiếu để thành quy trình bán vé hoàn chỉnh. | Tài liệu hóa trạng thái, chính sách hết hạn/hoàn tiền; thêm model/bảng `Payment` và provider port; làm callback idempotent và đối soát trạng thái. Không để secret nhà cung cấp trong Compose hoặc log. |
| 2 | Củng cố giữ ghế/xác nhận booking khi có request đồng thời | Hai khách không được nhận cùng ghế, ghế hết hạn phải được trả và retry không được tạo booking trùng. Lock, unique seat, idempotency và scheduler hiện có là nền tảng tốt. | Thêm kịch bản tích hợp/tải cho tranh cùng ghế, trùng idempotency key, scheduler chạy trên hai replica và callback thanh toán đến lúc hold hết hạn. Đảm bảo DB constraint là lớp bảo vệ cuối. |
| 3 | Làm outbox xác nhận có thể quan sát và giới hạn retry | Outbox dùng `SKIP LOCKED` và lease hai phút, nhưng SMTP lỗi liên tục vẫn được thử lại; bảng chưa có trạng thái lỗi cuối hoặc giao diện vận hành. | Thêm exponential retry có giới hạn, nhóm lỗi cuối, trạng thái lỗi kết thúc, metric/cảnh báo và thao tác gửi lại an toàn. Không log OTP, token hoặc thông tin thanh toán đầy đủ. |
| 4 | Bổ sung health vận hành và shutdown an toàn cho gateway stack | Compose hiện kiểm tra readiness PostgreSQL/Redis; cần quan sát rõ readiness/liveness của gateway và backend. Hai replica hữu ích ở local nhưng không tạo HA production nếu thiếu orchestrator và dịch vụ ngoài có lưu trữ bền vững. | Thêm health check NGINX và probe backend; ghi tài liệu khởi động, shutdown, backup/restore và hành vi khi Redis lỗi. Quyết định rõ cache lỗi thì đọc DB dự phòng hay trả lỗi. |
| 5 | Đưa cam kết gateway thành kiểm tra CI lặp lại được | Workflow đã có staging smoke test. Bài quota TLS song song chưa chạy được bằng client Windows cục bộ; kết quả GitHub Actions từ xa của lượt này chưa được quan sát. | Chạy workflow trên GitHub; bảo đảm kiểm tra quota edge/auth, header, CORS, kích thước request và header chuyển tiếp đều qua trên Linux. Tránh phụ thuộc giả định không ổn định về IP client/IPv6. |

Với dự án sinh viên, ưu tiên hoàn thiện mục 1 và 2 làm phần mở rộng nghiệp vụ/kiến trúc, sau đó làm mục 3 về độ tin cậy. Triển khai production, Kubernetes, message broker và microservices có thể để giai đoạn sau; modular Spring hiện tại với PostgreSQL phù hợp cho đến khi có số đo tải hoặc ranh giới nhóm đủ rõ để cần các lựa chọn đó.
