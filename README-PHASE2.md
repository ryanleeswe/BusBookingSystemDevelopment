# Pha 2 — Kiểm tải và bảo mật

- **Kiểm tải:** Thêm kịch bản Locust tìm chuyến, đặt vé và hủy vé, cùng script kiểm tra nhiều tài khoản tranh ghế cuối. Bản đã vá xử lý **865 request trong 60 giây** với 8 người dùng ảo, 0 lỗi và 0/100 chuyến sai số ghế. Lượt tranh ghế ghi nhận một booking thành công và bảy phản hồi hết ghế.
- **Staging:** Thêm NGINX với HTTPS, giới hạn tần suất và kích thước request. Backend và PostgreSQL dùng mạng Docker riêng. Đã xác minh luồng OTP qua Mailpit và sửa trùng IP gateway.
- **Phân quyền:** Thêm Flyway V17 để ghi lịch sử đổi vai trò và mở rộng kiểm thử quyền hủy vé. **70 bài kiểm thử đạt** trên bản đã vá.
- **Quét bảo mật:** Nâng Spring Boot lên 4.0.10 và thêm GitHub Actions cho Maven, kiểm tra HTTPS và quét Trivy. Quét JAR sau vá ghi **0 phát hiện HIGH/CRITICAL**. Lượt quét Docker image sau vá chưa được xác minh.

[Kết quả và giới hạn kiểm chứng](load-tests/results/phase2-verification/README.md) · [Hướng dẫn kiểm tải](load-tests/scripts/load_testing.md) · [Hướng dẫn staging](docs/06-running-guide.md)
