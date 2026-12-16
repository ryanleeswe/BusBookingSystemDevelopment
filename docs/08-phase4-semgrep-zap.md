# Mục 4: Semgrep và ZAP passive scan

Tài liệu ghi nhận việc rà workflow bảo mật, thêm bốn rule Semgrep riêng cho BusBooking và khả năng chạy ZAP passive scan. Nội dung này tách rõ cấu hình đã thêm với lần chạy scanner thực tế.

## Cấu hình đã thêm

- Bốn custom Semgrep rule tại [`.semgrep/phase4-security.yml`](../.semgrep/phase4-security.yml).
- Staging riêng trong [`compose.staging.yaml`](../compose.staging.yaml): database dùng volume riêng; backend không publish port ra host; chỉ Nginx mở `127.0.0.1:8088` (HTTP redirect) và `127.0.0.1:8443` (HTTPS). Secrets là biến môi trường bắt buộc, không lấy từ `.env` thật trong CI.
- [`deploy/nginx/staging.conf`](../deploy/nginx/staging.conf): TLS 1.2/1.3, HSTS, CSP và các security headers, giới hạn request body 1 MiB, rate limit, chặn `/actuator`.
- [`.github/workflows/security.yml`](../.github/workflows/security.yml): chạy Semgrep khi push, pull request hoặc dispatch thủ công; dựng staging disposable, kiểm tra các proxy control, chạy ZAP Baseline passive, tạo summary và upload report. Job dọn report cũ trước scan, có timeout và thu log backend/Nginx khi proxy check lỗi.
- Chứng thư TLS tự ký và ngắn hạn được tạo cho lần kiểm thử local; private key nằm trong `deploy/nginx/certs/`, đã thêm vào `.gitignore`.
- GitHub Actions workflow đã được kiểm tra bằng actionlint 1.7.12 trên riêng file workflow và không có lỗi.

## Bốn rule Semgrep

| Rule ID | Mục tiêu | Mức độ | Hướng xử lý khi có finding |
|---|---|---|---|
| `busbooking.hardcoded-auth-secret` | JWT/OTP secret bị ghi literal trong cấu hình runtime | ERROR | Chuyển sang environment/secret manager; chỉ giữ giá trị fixture riêng trong test profile và không đưa `.env` vào Git |
| `busbooking.weak-crypto-digest` | Dùng MD5, SHA-1 hoặc HmacSHA1 trong Java production | ERROR | Password dùng BCrypt; OTP dùng HMAC-SHA-256; chọn thuật toán theo mục đích và cập nhật test |
| `busbooking.sensitive-data-in-log` | Log có trường `password`, `otp`, `token`, `secret` hoặc `authorization` được gán giá trị | WARNING | Bỏ giá trị nhạy cảm khỏi log; nếu cần chẩn đoán, chỉ log request ID, loại sự kiện và kết quả đã lọc |
| `busbooking.actuator-overexposure` | Expose toàn bộ/sensitive Actuator hoặc bật health details | ERROR | Chỉ expose endpoint cần dùng; giữ health details tắt; giới hạn network/auth ở môi trường triển khai |

### Chạy Semgrep

Tại thư mục gốc repository:

```powershell
$env:Path += ";$env:APPDATA\Python\Python312\Scripts"
semgrep --version
semgrep scan --config .semgrep/phase4-security.yml --metrics=off .
```

Semgrep exit code 0 thường nghĩa là không có finding ở mức chặn, exit code 1 là có finding, còn lỗi cấu hình/runtime cần sửa scanner trước khi đánh giá code. Đọc từng finding, xác minh đúng/sai dương tính, sửa code hoặc tinh chỉnh rule có lý do rồi chạy lại. Không suppress hàng loạt hoặc bỏ qua finding chỉ để CI xanh.

Các rule dùng `generic` regex, phù hợp phát hiện nhanh trong repository nhỏ nhưng có thể bỏ sót cấu trúc hoặc tạo false positive. Cần review finding theo từng thay đổi; chúng không thay thế phân tích mã và review bảo mật.

## ZAP passive scan

ZAP Baseline chạy trong container trên target disposable `https://nginx:8443/api/locations`. Baseline thực hiện crawl và passive rules, không gửi active attack payloads. Report được lưu tại [`artifacts/zap/zap-report.html`](../artifacts/zap/zap-report.html) và [`artifacts/zap/zap-report.json`](../artifacts/zap/zap-report.json). Tổng hợp cảnh báo do [`scripts/security/summarize_zap.py`](../scripts/security/summarize_zap.py) tạo ra.

Nginx thêm `Cache-Control: no-store` và `Cross-Origin-Resource-Policy: same-origin` sau lần quét đầu. Đây là staging local dùng dữ liệu trống/thử nghiệm; không dùng target hay tài khoản thật. Workflow CI tạo certificate một ngày, lên stack riêng và xóa cả volume khi kết thúc.

### Chạy staging và ZAP trên Windows PowerShell

Các giá trị dưới đây chỉ dùng cho dữ liệu staging local bỏ đi sau khi kiểm thử. Tạo chứng thư tự ký trong thư mục đã ignore, rồi dựng stack:

```powershell
$env:DB_PASSWORD = 'StagingOnlyTest_2026'
$env:JWT_SECRET = 'Y2ktZGlzcG9zYWJsZS1qd3Qtc2VjcmV0LTAxMjM0NTY3ODktQUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo='
$env:EMAIL_OTP_SECRET = 'Y2ktZGlzcG9zYWJsZS1vdHAtc2VjcmV0LTAxMjM0NTY3ODktQUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo='
New-Item -ItemType Directory -Force deploy/nginx/certs, artifacts/zap | Out-Null
$certDir = (Resolve-Path deploy/nginx/certs).Path
docker run --rm -v "${certDir}:/certs" alpine/openssl req -x509 -nodes -days 1 -newkey rsa:2048 `
  -keyout /certs/staging.key -out /certs/staging.crt -subj '/CN=localhost' `
  -addext 'subjectAltName=DNS:localhost,DNS:nginx,IP:127.0.0.1'
docker compose -p busbooking-staging -f compose.staging.yaml up --build -d
```

Kiểm tra API/proxy rồi chạy passive scan; report được ghi vào `artifacts/zap`:

```powershell
curl.exe -skI https://localhost:8443/api/locations
curl.exe -s -o NUL -w '%{http_code}' http://localhost:8088/api/locations
$reportDir = (Resolve-Path artifacts/zap).Path
docker run --rm --network busbooking-staging -v "${reportDir}:/zap/wrk/:rw" `
  ghcr.io/zaproxy/zaproxy:stable zap-baseline.py `
  -t https://nginx:8443/api/locations -m 1 -T 90 `
  -J zap-report.json -r zap-report.html
```

Sau khi đọc report, dừng riêng stack kiểm thử và xóa volume staging:

```powershell
docker compose -p busbooking-staging -f compose.staging.yaml down -v --remove-orphans
```

## Kết quả kiểm thử ngày 16/12/2026

**Semgrep 1.189.0:** cấu hình hợp lệ; chạy bốn rule trên 221 file, 0 finding và 0 scanner error. Positive-control test trên hai fixture tạm phát hiện đủ 4/4 rule (mỗi rule một mẫu); fixture đã được xóa. Đây chỉ xác nhận các mẫu thử được phát hiện, không chứng minh toàn bộ mã nguồn không có lỗ hổng.

**ZAP Baseline passive:** lần quét đầu có 66 checks PASS, 0 FAIL và cảnh báo thiếu `Cross-Origin-Resource-Policy`; sau khi thêm CORP và `Cache-Control: no-store`, lần quét staging mới nhất có 67 checks PASS, 0 FAIL và 1 cảnh báo informational `Non-Storable Content` trên `GET /api/locations`. Đây là tín hiệu response API chủ đích không cache; không có finding High/Medium/Low. ZAP spider cũng ghi nhận 401 tại `/` vì chỉ endpoint locations là public. Report JSON/HTML chứa alert để nhóm review.

**Proxy checks:** HTTP `308` sang HTTPS; HTTPS endpoint trả `200`; HSTS/CSP/CORP/nosniff/cache headers xuất hiện; body >1 MiB bị `413`; `/actuator/health` trả `404`; TCP host port 8085 không mở. TLS local dùng self-signed cert nên kiểm thử bỏ qua xác minh trust chain; CI cũng dùng cert tạm. Chưa xác minh cấu hình chứng thư CA thật hay TLS tại hạ tầng production.

**CI trên GitHub:** run #9 của commit `ff42431` chạy Semgrep thành công. Job ZAP thất bại trước scan vì test secret cũ không hợp lệ Base64; backend log báo `JWT_SECRET must be valid Base64`, dẫn đến Nginx 502. ZAP bị skip; report được upload ở run đó là report local cũ đã nằm trong repository, không phải kết quả scan CI.

**Đã sửa sau run #9:** thay test secrets bằng Base64 có 62 byte giải mã; kiểm tra staging bằng curl có timeout/ngắn hơn và in log backend khi lỗi; xóa report cũ trước scan và để lỗi scanner làm job thất bại; nâng các GitHub Actions khỏi Node 20. Xác nhận local với đúng test secrets: API qua Nginx `200`, redirect `308`, headers đạt, body limit `413`, Actuator `404`, backend không public; ZAP chạy lại 67 checks PASS/0 FAIL; actionlint 1.7.12 đạt. Các sửa đổi này cần được push để chạy lại GitHub Actions; chưa có CI result xác nhận sau sửa.

**GitHub run #10:** Semgrep, staging checks và ZAP scanner đều chạy; ZAP ghi 67 PASS, 0 FAIL và 1 informational alert (`Non-Storable Content`, 5 URL instances). Summary phát hiện không có JSON report vì container không có quyền ghi vào mount `/zap/wrk`; workflow dừng đúng và không upload artifact. Đã bổ sung `chmod 0777 artifacts/zap` cho thư mục report tạm trước khi khởi chạy container; cần push thay đổi này để kiểm tra lại report trên GitHub.
