# Xác minh kiểm tải và bảo mật Pha 2

Ngày chạy 02/12/2026 (UTC+7). Mọi lượt chạy sử dụng dịch vụ thử nghiệm riêng và dữ liệu giả lập. Mã nguồn trên nhánh làm việc dựa trên commit `fd6b5f3`, có các thay đổi Pha 2 chưa commit.

## Tranh ghế cuối

Tám tài khoản USER gửi yêu cầu đồng thời qua NGINX/HTTPS cho một chuyến còn đúng một ghế. Có 1 phản hồi `201` và 7 phản hồi `409 INSUFFICIENT_SEATS`. PostgreSQL ghi nhận 0 ghế trống và 1 ghế thuộc booking `CONFIRMED`. [Phản hồi](last-seat.json) · [Đối chiếu database](staging-smoke.json)

## Tải hỗn hợp

Locust 2.47.0 chạy trong 60 giây, lên 8 người dùng ảo với tốc độ 4 người dùng/giây. Mỗi người dùng có một tài khoản riêng, thực hiện tìm chuyến, xem chi tiết, đặt và hủy vé trên 100 chuyến tạo riêng. Locust, Java và PostgreSQL 16.16 chạy trực tiếp trên Windows, qua loopback tới backend. Mỗi lượt bao gồm ramp-up và không tách warm-up. Kết quả dùng để kiểm chứng các luồng ở mức tải đã chạy.

| Build | Request cuối lượt | RPS | p95 | p99 | Lỗi | Chuyến sai số ghế |
|---|---:|---:|---:|---:|---:|---:|
| Spring Boot 4.0.8 | 1.275 | 21,32 | 52 ms | 380 ms | 0 | 0/100 |
| Spring Boot 4.0.10 | 865 | 14,54 | 380 ms | 2.300 ms | 0 | 0/100 |

Bảng lấy số liệu từ tổng kết cuối phiên của Locust. CSV snapshot của lượt 4.0.8 có 1.273 request vì được ghi ở mốc khác. Hai lượt đều kết thúc với 0 vé `CONFIRMED` trong tập chuyến thử nghiệm. Bản 4.0.10 ghi nhận độ trễ cao hơn trong lượt chạy này. Mỗi build chỉ chạy một lượt, máy phát tải dùng chung máy với backend và database, và không có số liệu tài nguyên theo thời gian, nên nguyên nhân chênh lệch chưa được xác định. Kịch bản và môi trường cũng khác baseline Kaggle Pha 1. [CSV 4.0.8](mixed-native_stats.csv) · [Cân bằng ghế 4.0.8](mixed-native-seat-check.txt) · [Console 4.0.10](mixed-patched-console.txt) · [CSV 4.0.10](mixed-patched_stats.csv) · [Cân bằng ghế 4.0.10](mixed-patched-seat-check.txt)

## Bảo mật

- Trên bản 4.0.10, **70 bài kiểm thử đạt**, gồm 50 test tích hợp trên PostgreSQL 16.16 và 20 unit test. Các bài test bao phủ JWT, rate limit, quyền xem/hủy vé, đổi vai trò, nhật ký audit Flyway V17 và cạnh tranh khi đặt vé. [Maven 4.0.10](patched-tests.txt) · [Maven 4.0.8](integration-tests.txt)
- Staging cô lập dùng chứng chỉ TLS tạm và Mailpit làm SMTP thử nghiệm. HTTPS trả `200`, tài liệu OpenAPI qua gateway trả `404`, body trên 64 KiB trả `413`, luồng đăng ký/xác minh OTP/đăng nhập đạt và hạn mức đăng nhập trả `429` kèm `Retry-After`. [Kết quả staging](staging-smoke.json)
- Trivy 0.70.0 không ghi nhận HIGH/CRITICAL ở lượt quét `pom.xml` trước khi vá. Lượt quét image của cùng build ghi **10 HIGH và 4 CRITICAL** trong JAR đóng gói, nên dùng kết quả kiểm tra artefact đóng gói khi đánh giá phát hiện lúc bàn giao. [Quét POM](trivy-dependencies.txt) · [Quét image trước vá](trivy-image.txt)
- Đã cập nhật Spring Boot lên 4.0.10, quản lý Jackson 2.21.8, Jackson 3.1.8 và Tomcat 11.0.27. Trivy quét executable JAR sau vá bằng cùng bộ dữ liệu lỗ hổng và ghi **0 HIGH/CRITICAL**. Docker chuyển sang chế độ chỉ đọc khi ổ C hết chỗ nên lượt quét sau vá chạy trực tiếp trên JAR. Kết quả quét image mới và luồng SMTP của nhà cung cấp thực tế chưa được xác minh. [Quét JAR sau vá](trivy-jar-after.txt) · [Bản phát hành Spring Boot 4.0.10](https://spring.io/blog/2026/11/20/spring-boot-4-0-10-available-now/)
