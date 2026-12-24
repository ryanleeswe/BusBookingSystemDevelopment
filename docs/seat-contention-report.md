# Báo cáo bảo vệ khi có tranh chấp ghế

**Ngày:** 16/12/2026
**Phạm vi:** Đặt giữ ghế đồng thời trong backend BusBooking.

## Các cơ chế bảo vệ hiện có trong mã nguồn

Luồng đặt vé hiện bảo vệ việc phân bổ ghế ở hai cấp:

1. `BookingService.create` mở transaction cơ sở dữ liệu và khóa dòng chuyến bằng `TripRepository.findByIdForUpdate` trước khi đọc các ghế đã được đặt hoặc thay đổi sức chứa còn trống. Vì vậy, các yêu cầu cùng đặt ghế trên một chuyến được xử lý tuần tự.
2. Migration V17 của PostgreSQL tạo bảng `trip_seats` với khóa chính `(trip_id, seat_no)`. Ngay cả khi lỗi ứng dụng bỏ qua khóa chuyến, PostgreSQL vẫn từ chối việc giữ trùng một ghế trên cùng chuyến.
3. Booking, các dòng ghế và cập nhật `available_seats` được commit hoặc rollback cùng nhau. Khi hủy vé hoặc hết hạn giữ chỗ, hệ thống khóa booking và chuyến trước khi trả ghế và khôi phục sức chứa.
4. API đặt vé hỗ trợ idempotency key. Khi gửi lại yêu cầu với cùng key và payload, hệ thống dùng lại booking ban đầu thay vì giữ ghế lần nữa.

Điều kiện bất biến quan trọng: mỗi cặp chuyến/ghế chỉ thuộc tối đa một booking đang hoạt động, và `available_seats` phải phản ánh đúng số ghế đang được giữ.

## Công việc đã hoàn thành

Đã bổ sung `concurrentRequestsForSameSeatAllowExactlyOneReservation` vào `TripBookingIntegrationTest`. Bài kiểm thử gửi đồng thời hai lời gọi service cùng yêu cầu ghế số 1 trên một chuyến và xác nhận:

- đúng một yêu cầu thành công và yêu cầu còn lại nhận `InsufficientSeatsException`;
- chỉ có đúng một dòng `trip_seats` cho chuyến đó và ghế số 1;
- chỉ tạo đúng một booking đang chờ;
- số ghế còn trống giảm đúng một ghế.

Không cần thay đổi logic production: khóa dòng, khóa duy nhất trong cơ sở dữ liệu và các thao tác ghi trong transaction đã cung cấp cơ chế bảo vệ cần thiết. Phần còn thiếu là kiểm thử tích hợp trực tiếp cho tình huống hai yêu cầu riêng biệt cùng chọn một ghế.

## Xác minh

Đã chạy `TripBookingIntegrationTest` trên database kiểm thử PostgreSQL 16 riêng, sử dụng các migration của repository. Kết quả: **12 bài kiểm thử đạt, 0 lỗi thất bại, 0 lỗi thực thi**, gồm bài kiểm thử mới về hai yêu cầu tranh cùng ghế, bài kiểm thử vượt bán ghế cuối đã có, tranh chấp giữa hủy và gửi lại yêu cầu, cùng kiểm thử gửi lại idempotency key.

Lần chạy đầu không kết nối được vì không có PostgreSQL lắng nghe tại `localhost:55433` như cấu hình test profile. Sau đó, một container PostgreSQL tạm thời chỉ dành cho kiểm thử được khởi động trên cổng này; database kiểm thử tách biệt với database staging đang chạy. Container kiểm thử tạm thời đã được dừng sau khi xác minh.

## Lưu ý vận hành và thiết kế

- Giữ lại khóa dòng chuyến và khóa chính của `trip_seats`; chúng bảo vệ ở các lớp khác nhau, còn ràng buộc cơ sở dữ liệu là chốt cuối cùng bảo vệ tính toàn vẹn dữ liệu.
- Không tách việc chọn ghế và giữ ghế thành các transaction riêng.
- Nếu sau này việc phân bổ được chuyển sang nhiều service độc lập hoặc dùng distributed lock, vẫn cần giữ ràng buộc duy nhất ở cơ sở dữ liệu hoặc một điều kiện nguyên tử tương đương.
- Nếu cần tăng thông lượng cho một chuyến phổ biến, hãy cân nhắc bổ sung metric tranh chấp và cảnh báo thời gian chờ khóa trước khi thay đổi chiến lược khóa. Ưu tiên tính đúng đắn hơn việc phân bổ ghế song song.
