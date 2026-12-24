# Báo cáo triển khai thanh toán giả lập

**Ngày:** 16/12/2026
**Phạm vi:** Vòng đời thanh toán minh họa cho booking xe khách; không tích hợp nhà cung cấp thanh toán bên ngoài.

## Kiến trúc và mẫu thiết kế

Use case thanh toán được triển khai trong `PaymentService`. Service này phụ thuộc vào port `PaymentProvider` và `PaymentRepository`; `SimulatedPaymentProvider` cùng `JdbcPaymentRepositoryAdapter` là các adapter. Cách tổ chức này tuân theo kiến trúc Ports and Adapters của dự án và sử dụng mẫu Strategy, cho phép bổ sung nhà cung cấp thật sau này mà không khiến `PaymentService` phụ thuộc vào SDK của nhà cung cấp.

Flyway V22 bổ sung bảng lưu các lần thử thanh toán, mã tham chiếu nhà cung cấp duy nhất, idempotency key theo từng booking và partial unique index để mỗi booking chỉ có tối đa một thanh toán đang hoạt động hoặc thành công. Dòng booking được khóa trước khi tạo thanh toán và xử lý callback. Xử lý callback thành công, xác nhận booking, cập nhật trạng thái thanh toán và thêm sự kiện vào outbox xác nhận cùng nằm trong một transaction cơ sở dữ liệu.

Vòng đời đã triển khai: `PENDING -> SUCCEEDED | FAILED`; nếu booking đã thanh toán thành công bị hủy, hệ thống ghi nhận `PARTIALLY_REFUNDED` hoặc `REFUNDED` theo chính sách hủy hiện có. Lần thanh toán thất bại giải phóng vị trí thanh toán đang hoạt động, cho phép người dùng thử lại bằng idempotency key mới khi thời hạn giữ booking vẫn còn.

## API được bổ sung

| Phương thức và đường dẫn | Hành vi |
|---|---|
| `POST /api/bookings/{bookingId}/payments` | Chủ sở hữu khởi tạo lần thanh toán giả lập; bắt buộc có `Idempotency-Key` |
| `POST /api/payments/{paymentId}/simulate-callback` | Chủ sở hữu gửi kết quả minh họa `SUCCESS` hoặc `FAILURE`; gửi lại cùng kết quả có tính idempotent |
| `GET /api/payments/{paymentId}` | Chủ sở hữu xem trạng thái thanh toán và số tiền hoàn |

API cũ `POST /api/bookings/{bookingId}/confirm` hiện chỉ dành cho ADMIN/SUPER_ADMIN như một cơ chế ghi đè tường minh. Người dùng thông thường xác nhận booking thông qua thanh toán thành công.

Tính năng giả lập mặc định bị tắt trong application profile thông thường. Staging Compose mặc định đặt `PAYMENTS_SIMULATION_ENABLED=true`; đổi thành `false` để tắt các endpoint minh họa. Callback giả lập tin cậy kết quả do người dùng đã xác thực gửi lên, không phải webhook của nhà cung cấp thanh toán thật.

## Xác minh

Đã chạy `TripBookingIntegrationTest`, `BookingServiceTest`, `BookingControllerTest` và `AdminBookingServiceTest` trên PostgreSQL 16 sau khi áp dụng đủ 22 migration Flyway: **30 bài kiểm thử đạt, 0 lỗi thất bại, 0 lỗi thực thi**. Sau đó, cả 14 bài kiểm thử tích hợp booking được chạy lại khi bổ sung tình huống callback thành công trùng lặp đến đồng thời; cả 14 đều đạt. Phạm vi kiểm thử gồm thanh toán thành công và thất bại, callback lặp đồng thời, kết quả mâu thuẫn, idempotency khi khởi tạo thanh toán, quy tắc chỉ có một thanh toán đang hoạt động, kiểm tra chủ sở hữu, ngăn người dùng bỏ qua bước thanh toán để xác nhận booking, chỉ tạo một sự kiện outbox xác nhận và hoàn tiền toàn bộ khi hủy.

Các bài kiểm thử sử dụng database tạm thời riêng tại cổng localhost 55433, không sử dụng database staging. Container PostgreSQL tạm thời được gỡ bỏ sau khi chạy test.

Image staging đã cập nhật cũng được build và triển khai lên cả hai backend replica. Database staging hiện có đã áp dụng migration V22; bảng `payments` tồn tại, `PAYMENTS_SIMULATION_ENABLED=true`, PostgreSQL/Redis hoạt động bình thường và `/api/trips` vẫn trả HTTP 200 qua NGINX. Yêu cầu đọc thanh toán không có JWT trả HTTP 401, xác nhận API vẫn yêu cầu xác thực. Các yêu cầu thanh toán end-to-end được xác minh bằng kiểm thử tích hợp PostgreSQL thay vì ghi dữ liệu vào staging có lưu trữ lâu dài.

## Giới hạn

Trình giả lập không giao tiếp với ngân hàng và không chuyển tiền. Hệ thống chưa có webhook có chữ ký, quyết toán/đối soát, chargeback, chuyển tiền hoàn thật hoặc mô hình lỗi riêng của nhà cung cấp. Không mở endpoint giả lập trong môi trường production công khai. Khi tích hợp nhà cung cấp thật, cần giữ nguyên idempotency key, cơ chế tuần tự hóa bằng khóa dòng booking, các chuyển trạng thái thanh toán và hành vi outbox nguyên tử; đồng thời bổ sung xác minh chữ ký callback và đối soát.

Các bước thử bằng Postman: [`simulated-payment-guide.md`](simulated-payment-guide.md).
