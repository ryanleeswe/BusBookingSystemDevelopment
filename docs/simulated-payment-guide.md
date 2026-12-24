# Luồng thanh toán giả lập

Đây là nội dung minh họa dành cho môi trường local/staging. `SIMULATED` không thu tiền, không liên hệ với công ty thanh toán và không xác minh giao dịch ngân hàng. Tính năng giả lập mặc định bị tắt trong profile ứng dụng thông thường (`PAYMENTS_SIMULATION_ENABLED=false`); cấu hình Compose cho staging mặc định bật tính năng này. Không công khai callback giả lập như webhook thanh toán thật.

Migration Flyway V22 tạo bảng `payments`. Mỗi lần thử lưu nhà cung cấp, mã tham chiếu, số tiền, trạng thái, idempotency key và tổng tiền hoàn. Nhà cung cấp được trừu tượng hóa sau port `PaymentProvider`; `SimulatedPaymentProvider` cung cấp mã tham chiếu và kết quả minh họa.

## Quy trình

```text
USER tạo đơn đặt vé -> PENDING (đã giữ ghế)
USER khởi tạo thanh toán -> trạng thái thanh toán PENDING
USER mô phỏng callback:
  SUCCESS -> thanh toán SUCCEEDED + đơn đặt vé CONFIRMED + sự kiện outbox xác nhận
  FAILURE -> thanh toán FAILED; đơn đặt vé vẫn PENDING và giữ ghế đến khi hết hạn
USER hủy đơn đã thanh toán -> đơn đặt vé CANCELLED + trạng thái hoàn tiền toàn phần/một phần giả lập
```

Callback sử dụng khóa transaction của đơn đặt vé và kiểm tra trạng thái thanh toán đã lưu. Gửi lại cùng kết quả sẽ trả về thông tin thanh toán hiện có và không xác nhận đơn đặt vé lần thứ hai. Gửi kết quả khác sau khi thanh toán đã ở trạng thái kết thúc sẽ nhận `409 PAYMENT_CONFLICT`. Có thể thử lại lần thanh toán thất bại bằng idempotency key mới khi thời hạn giữ chỗ vẫn còn. Mỗi đơn đặt vé chỉ được có một lần thanh toán đang hoạt động.

## Gửi yêu cầu bằng Postman

Trước tiên, tạo đơn đặt vé với vai trò `USER` bằng `POST /api/bookings`, gửi `Idempotency-Key` của đơn và lưu lại ID. Sau đó, khởi tạo thanh toán giả lập:

```http
POST /api/bookings/{bookingId}/payments
Authorization: Bearer <JWT của người dùng>
Idempotency-Key: payment-attempt-1
```

Phản hồi gồm `id`, `providerReference`, `amount` và `status: PENDING` của lần thanh toán. Gửi lại cùng key khởi tạo sẽ trả về cùng lần thanh toán. Nếu đang có lần thanh toán hoạt động, dùng key khác sẽ nhận `409`.

Mô phỏng thanh toán thành công:

```http
POST /api/payments/{paymentId}/simulate-callback
Authorization: Bearer <JWT của cùng người dùng>
Content-Type: application/json

{"outcome":"SUCCESS"}
```

Dùng `{"outcome":"FAILURE"}` để kiểm tra trường hợp thanh toán bị từ chối. Khi thành công, hệ thống xác nhận đơn đặt vé và thêm một sự kiện xác nhận đơn vào outbox. Khi thất bại, đơn đặt vé vẫn ở trạng thái `PENDING` và cho phép thử lại bằng key khởi tạo mới. Chỉ chủ sở hữu đơn đặt vé mới được khởi tạo hoặc mô phỏng thanh toán.

Kiểm tra kết quả bằng `GET /api/payments/{paymentId}`. Hủy đơn đặt vé đã thanh toán thành công bằng endpoint hiện có `DELETE /api/bookings/{bookingId}`. Trạng thái thanh toán giả lập chuyển thành `REFUNDED` hoặc `PARTIALLY_REFUNDED` theo chính sách hủy hiện tại; phản hồi GET bao gồm số tiền hoàn đã ghi nhận.

## Giới hạn phạm vi

Tính năng giả lập tin cậy giá trị `SUCCESS` hoặc `FAILURE` trong yêu cầu minh họa đã xác thực. Tính năng này không có chữ ký, secret, xác thực callback, quyết toán ngân hàng, tác vụ đối soát hay chuyển tiền thật. Chỉ bổ sung các cơ chế đó khi thay trình giả lập bằng adapter của nhà cung cấp thật. Endpoint dành cho quản trị viên hiện có `POST /api/bookings/{bookingId}/confirm` là cơ chế ghi đè tường minh, không đại diện cho việc thanh toán.
