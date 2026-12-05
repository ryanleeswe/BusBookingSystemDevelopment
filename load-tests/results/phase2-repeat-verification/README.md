# Pha 2 — Đo lặp kiểm tải và xác minh bảo mật ngày 03/12/2026

## Kiểm tải hỗn hợp

So sánh lại hai JAR đã dùng trong Pha 2. Mỗi bản chạy trên database thử nghiệm riêng, với 100 chuyến 4 ghế và 8 tài khoản USER. Locust 2.47.0 chạy 3 lượt mỗi bản, 8 người dùng ảo, ramp-up 4 người/giây, warm-up riêng 30 giây và lượt đo 60 giây. Locust đặt lại số liệu khi đạt 8 người dùng. Lưu lượng gọi trực tiếp backend qua loopback. Java 21.0.12 và Locust chạy trên Windows, PostgreSQL 16 chạy trong Docker Desktop trên cùng máy.

Lần đo đầu của 4.0.8 lấy nhầm CPU/RSS từ tiến trình khởi chạy Java trên Windows. Bảng dùng loạt 4.0.8 chạy lại với JVM trực tiếp. Một phần loạt 4.0.10 trùng với kiểm thử và quét image, nên tải nền giữa hai loạt có thể khác nhau. Hai JAR được dùng để đối chiếu phép đo Pha 2. Image bảo mật được build lại từ workspace sau khi bổ sung các thay đổi.

| JAR | SHA-256 |
|---|---|
| Spring Boot 4.0.8 | `f3666c528d1ea9ffe371748e8d055e1dd506de57bacc3d410d30ca6842492f0c` |
| Spring Boot 4.0.10 | `86edaa16f882ea761190492707d74cd2d18dfadf67f2b354e7b24b7b258cf1b1` |

| Build | Lượt | Request | Lỗi | RPS | p95 (ms) | p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|
| 4.0.8 | 1 | 1.329 | 0 | 22,73 | 28 | 50 |
| 4.0.8 | 2 | 1.327 | 0 | 22,70 | 23 | 30 |
| 4.0.8 | 3 | 1.316 | 0 | 22,54 | 21 | 29 |
| 4.0.10 | 1 | 1.148 | 0 | 19,77 | 240 | 400 |
| 4.0.10 | 2 | 1.306 | 0 | 22,36 | 56 | 96 |
| 4.0.10 | 3 | 1.360 | 0 | 23,27 | 24 | 36 |

Trung vị của ba p95 là **23 ms** trên 4.0.8 và **56 ms** trên 4.0.10. Trung vị p99 lần lượt là **30 ms** và **96 ms**. `POST /api/bookings` có trung vị p95 từ 28 lên 99 ms, mức tăng lớn nhất trong các endpoint đo. Lượt cuối của 4.0.10 đạt p95 24 ms. Độ dao động giữa các lượt cùng với chênh lệch tải nền khiến nguyên nhân giảm hiệu năng vẫn chưa được xác định. [CSV 4.0.8](before/summary.csv) · [CSV 4.0.10](after/summary.csv)

| Build | CPU Java TB | RSS đỉnh (MiB) | Kết nối PostgreSQL | Mẫu có chờ khóa | Pause GC dài nhất (ms) |
|---|---:|---:|---:|---:|---:|
| 4.0.8 | 19,13% | 491,32 | 10 | 0/272 | 13,826 |
| 4.0.10 | 19,77% | 442,42 | 10 | 0/276 | 25,685 |

CPU, RSS và kết nối được lấy mẫu mỗi giây trong cả warm-up và lượt đo. CPU 100% tương ứng một lõi logic. Chờ khóa ngắn hơn chu kỳ lấy mẫu có thể không xuất hiện trong CSV. Đối soát cuối mỗi loạt cho thấy **0/100 chuyến lệch ghế** và **0 vé còn xác nhận** ở cả hai bản. [Tài nguyên 4.0.8](before/resources.csv) · [Tài nguyên 4.0.10](after/resources.csv) · [GC 4.0.8](before/gc.log) · [GC 4.0.10](after/gc.log) · [Đối soát 4.0.8](before/seat-check.txt) · [Đối soát 4.0.10](after/seat-check.txt)

## Bảo mật và tính nhất quán

- Maven chạy **290 bài kiểm thử**, tất cả đạt trên PostgreSQL. Ca mới xác minh gửi lại yêu cầu đặt vé đồng thời trả về cùng booking, dùng lại khóa với dữ liệu khác trả `409 IDEMPOTENCY_KEY_CONFLICT`, hủy lặp đồng thời với đặt mới giữ đúng số ghế, và hai bộ giới hạn độc lập dùng chung hạn mức.
- Smoke test chạy hai replica qua NGINX/HTTPS từ cùng image `sha256:ec6782953c64c49a544ecc90277baf666bbb9652fc6896c588ac6da598167e85`. API tìm chuyến trả `200`, OpenAPI trả `404`, body vượt 64 KiB trả `413`. Mười lượt đăng nhập bằng tài khoản thử nghiệm không tồn tại trả `401`, lượt thứ 11 trả `429` với `Retry-After: 58`. PostgreSQL lưu tổng bộ đếm bằng 10. Lượt chạy local dùng TLS tạm, subnet và cổng riêng để tránh xung đột với stack đang có.
- Trivy 0.70.0 quét chính image trên ở mức HIGH/CRITICAL với cơ sở dữ liệu lỗ hổng cập nhật lúc 20:06 UTC+7 ngày 03/12/2026. Báo cáo ghi **0 phát hiện HIGH/CRITICAL** trên Ubuntu, JAR và binary Go được nhận diện. [Báo cáo Trivy](trivy-image.txt)
- Workflow GitHub Actions đã được kiểm tra cú pháp YAML và bước smoke tương đương đã chạy local. Kết quả từ runner GitHub sẽ có khi thay đổi được đưa lên remote. SMTP dùng thông số giữ chỗ vì ca xác thực chỉ gọi đăng nhập.
