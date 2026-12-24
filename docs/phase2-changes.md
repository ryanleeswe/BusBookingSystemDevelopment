# Pha 2 — Nâng cấp quy trình đặt vé sát với nghiệp vụ thực tế

## Mục tiêu

Pha 1 xây dựng nền tảng đặt vé: tìm chuyến, tạo booking, quản lý tài khoản và phân quyền. Pha 2 tiếp tục từ điểm đó bằng một câu hỏi xuyên suốt: **làm sao để kết quả đặt vé vẫn đúng khi có thời gian chờ, retry, lỗi dịch vụ hoặc nhiều khách cùng thao tác?** Vì vậy, các hạng mục của pha này không phải một danh sách tính năng rời nhau. Chúng tạo thành một đường đi: mô hình hóa vòng đời booking, bảo vệ việc giữ ghế trong database, nối booking với thanh toán và thông báo, rồi bổ sung khả năng quan sát, triển khai và kiểm chứng.

## 1. Bắt đầu từ vòng đời Booking

Một booking không còn được xem như một bản ghi “đã đặt” duy nhất. Nó đi qua các trạng thái `PENDING`, `CONFIRMED`, `CANCELLED` hoặc `EXPIRED`; các hành vi domain như `confirm()`, `cancel()` và `expire()` kiểm soát chuyển trạng thái hợp lệ. Cách mô hình hóa này đặt quy tắc ở gần đối tượng nghiệp vụ, để service điều phối use case thay vì tùy ý ghi trạng thái.

Khi tạo booking, ghế được giữ tạm trong trạng thái `PENDING`. Thời hạn mặc định là 15 phút và có thể cấu hình; scheduler kiểm tra booking quá hạn định kỳ, chuyển trạng thái rồi trả ghế trong transaction. Hủy vé cũng dùng policy riêng: từ 24 giờ trước giờ chạy được hoàn 100%, từ 6 đến dưới 24 giờ hoàn 50%, dưới 6 giờ hoàn 0%; booking không được hủy sau giờ khởi hành. `refundAmount` ghi nhận quyết định nghiệp vụ để API và các bước sau có dữ liệu nhất quán.

Quy tắc thời gian này tạo ra một chuỗi trạng thái dễ giải thích: booking mới giữ ghế; xác nhận giữ kết quả; hủy hoặc hết hạn giải phóng tài nguyên. Những thao tác giải phóng phải chống chạy lặp, bởi scheduler, khách hàng hoặc request retry có thể cùng tác động trong khoảng thời gian gần nhau.

**Tài liệu liên quan:** [Hướng dẫn nghiệp vụ Booking và monitoring](07-phase2-monitoring-logging-and-business.md), [thiết kế API](04-api-design.md), [báo cáo tranh chấp ghế](seat-contention-report.md).

## 2. Bảo vệ tính đúng đắn khi có cạnh tranh và retry

State machine xác định thao tác nào hợp lệ, nhưng chưa đủ để ngăn hai request đồng thời lấy cùng ghế. Pha 2 đặt các lớp bảo vệ vào cùng giao dịch PostgreSQL. Luồng đặt vé khóa dòng chuyến trước khi kiểm tra và phân bổ ghế; các dòng ghế nằm trong `trip_seats`, có ràng buộc duy nhất theo cặp `(trip_id, seat_no)`. Booking, ghế đã chọn và số ghế khả dụng được ghi cùng transaction, vì vậy hoặc cùng commit, hoặc cùng rollback. Khóa dòng tuần tự hóa thao tác trên một chuyến; unique constraint là chốt toàn vẹn cuối cùng nếu ứng dụng có lỗi.

API cho phép gửi `seatNumbers` cụ thể hoặc để hệ thống tự chọn ghế. Danh sách ghế có thể xem trước chỉ là snapshot: lúc tạo booking, backend vẫn kiểm tra lại trong transaction. Khi hết ghế, request thất bại có kiểm soát thay vì tạo booking làm lệch số lượng. Hủy và hết hạn cũng khóa tài nguyên cần thiết trước khi trả ghế để tránh cộng lại nhiều lần.

Mạng có thể làm client không biết request đầu đã được xử lý hay chưa. `Idempotency-Key` giải quyết tình huống đó: cùng người dùng, khóa và payload sẽ nhận lại booking đã tạo; dùng cùng khóa với payload khác bị từ chối; các request đồng thời dùng cùng khóa được tuần tự hóa. Fingerprint payload, khóa giao dịch và index duy nhất trong PostgreSQL phối hợp với transaction đặt vé. Nhờ vậy, retry không biến thành một lần giữ ghế thứ hai.

Khi booking được tạo, sự kiện email xác nhận cũng được ghi vào outbox trong cùng giao dịch. Worker gửi email sau commit và có thể thử lại nếu SMTP tạm lỗi. Outbox tách việc gửi thông báo khỏi request đặt vé nhưng vẫn giữ liên hệ nguyên tử giữa booking và sự kiện cần gửi: không có booking commit mà thiếu sự kiện outbox tương ứng.

**Tài liệu liên quan:** [báo cáo tranh chấp ghế](seat-contention-report.md), [README tổng hợp Pha 2 và kiểm thử](../load-tests/README-PHASE2.md), [báo cáo xác minh ban đầu](../load-tests/results/phase2-verification/README.md). Schema hiện tại cũng có [thiết kế database](02-database-design.md) và [migration Flyway](../src/main/resources/db/migration/).

## 3. Hoàn thiện nhánh thanh toán theo hướng giả lập

Sau khi booking và giữ ghế có vòng đời rõ ràng, Pha 2 bổ sung payment để mô phỏng bước xác nhận thông thường của khách hàng. `PaymentService` phụ thuộc vào các port; adapter hiện tại là `SimulatedPaymentProvider` và adapter lưu trữ JDBC. Payment có trạng thái `PENDING`, `SUCCEEDED` hoặc `FAILED`. Người dùng bắt đầu một payment cho booking, sau đó gửi callback mô phỏng thành công hoặc thất bại. Callback lặp cùng kết quả là idempotent; các thao tác thanh toán khóa booking để kết quả cập nhật payment, xác nhận booking và ghi sự kiện outbox nằm trong cùng transaction.

Thanh toán thất bại cho phép tạo attempt mới khi hold còn hiệu lực. Hủy booking đã thanh toán lưu trạng thái hoàn một phần hoặc hoàn toàn dựa trên policy booking. API đọc/trả trạng thái payment có kiểm tra chủ sở hữu; thao tác confirm booking trực tiếp của USER bị hạn chế để tránh bỏ qua bước payment trong luồng thường.

Ranh giới ở đây rất cụ thể: đây là **mô phỏng**, không gọi ngân hàng hay cổng thanh toán và không chuyển tiền. Callback mô phỏng tin vào kết quả do người dùng đã xác thực gửi lên; nó không thay thế webhook có chữ ký, đối soát hay xử lý hoàn tiền thật. Điều này giữ cho thiết kế use case và port có thể trình bày được mà không khẳng định đã tích hợp provider ngoài.

**Tài liệu liên quan:** [báo cáo triển khai thanh toán giả lập](simulated-payment-report.md), [hướng dẫn thử thanh toán giả lập](simulated-payment-guide.md).

## 4. Cải thiện đường đọc và khả năng vận hành

Các thay đổi nghiệp vụ làm tăng số nhánh cần chẩn đoán: tranh ghế, retry, cache, scheduler, DB pool và SMTP. Pha 2 bổ sung hai nhóm hỗ trợ.

Thứ nhất, API tìm chuyến được phân trang tại PostgreSQL với kết quả trang và tổng số bản ghi được mô hình hóa riêng ở tầng business. Đo `EXPLAIN (ANALYZE, BUFFERS)` trên fixture lớn đã chỉ ra lợi ích của index `trips(route_id)`, sau đó index được đưa vào migration V21. Redis cache phục vụ các endpoint đọc như địa điểm và tìm chuyến với TTL; thay đổi dữ liệu liên quan làm mất cache tìm chuyến. Cache phục vụ hiển thị, không quyết định ghế được chấp nhận khi booking, vì bước ghi vẫn xác nhận lại từ PostgreSQL.

Thứ hai, Actuator/Micrometer phơi bày health và metrics đã chọn, gồm thời gian/đếm request HTTP, pool HikariCP, cache và metric tùy chỉnh `busbooking.lock.wait`. Metric lock đo thời gian của lời gọi lấy khóa, gồm round-trip query và thời gian bị chặn; nó không phải toàn bộ thời gian transaction. `RequestObservabilityFilter` tạo hoặc nhận `X-Request-Id` hợp lệ, trả ID về client, gắn vào MDC và ghi method, path, status cùng duration. Access log không ghi body, query string, headers, danh tính hoặc nội dung exception. Điều đó giúp nối request với log mà giảm nguy cơ lộ dữ liệu nhạy cảm.

Health/metrics hỗ trợ kiểm tra tại chỗ, nhưng repository chưa cấu hình Prometheus/Grafana, cảnh báo SLO hoặc hệ thống log tập trung. Các dashboard và cảnh báo cần được gọi là hướng mở rộng, không phải phần đã giao.

**Tài liệu liên quan:** [báo cáo benchmark phân trang PostgreSQL](postgresql-pagination-benchmark-report.md), [hướng dẫn monitoring và log](07-phase2-monitoring-logging-and-business.md), [hướng dẫn chạy và cấu hình Redis](06-running-guide.md).

## 5. Đóng gói triển khai và xác minh theo nhiều lớp

Khi luồng nghiệp vụ đã được mở rộng, Pha 2 đưa các thay đổi vào môi trường có gateway và nhiều backend replica để kiểm tra đường đi gần với staging. NGINX cung cấp HTTPS, giới hạn kích thước request, quota theo IP và phân phối request; backend chỉ tin thông tin client-forwarded từ gateway được cấu hình. Compose staging chạy hai backend cùng PostgreSQL và Redis. Workflow CI chạy kiểm thử, quét dependency/image và smoke test image đã build. Một số xác minh quota hoặc gateway được chạy trong workflow/môi trường Linux; cần phân biệt kết quả local với kết quả runner GitHub khi báo cáo.

Kiểm chứng không dựa vào một số đo duy nhất. Kiểm thử PostgreSQL bao phủ state transition, idempotency, quyền sở hữu, hủy, rollback và cạnh tranh. Kịch bản tranh ghế cuối gửi nhiều request vào cùng một ghế và đối soát database sau đó. Locust chạy tải hỗn hợp gồm tìm chuyến, xem chi tiết, đặt, xem lịch sử và hủy; bài đo lặp tách warm-up và đọc p95/p99, đồng thời đối chiếu ghế sau mỗi loạt. Smoke test staging kiểm tra HTTPS, giới hạn body, phân phối replica và giới hạn đăng nhập. Trivy quét image theo mức HIGH/CRITICAL.

Các báo cáo hiện có thể hiện những góc nhìn khác nhau. Báo cáo tải tăng ghi 20/40/60 người dùng ảo đạt lần lượt 38,83/77,80/116,75 request/giây với 0 lỗi và 0 chuyến lệch ghế trong lượt đó. Báo cáo đo lặp khác dùng 8 người dùng ảo, ba lượt cho mỗi build và ghi nhận dao động latency đáng kể giữa các lượt; chính báo cáo nêu tải nền khác nhau và chưa xác định nguyên nhân chênh lệch. Do workload, máy, build và thời điểm khác nhau, không nên ghép các con số này thành một tuyên bố “Pha 2 nhanh hơn” bao trùm. Chúng chứng minh các kịch bản đã chạy và cho thấy dữ liệu cần xem xét khi đánh giá hiệu năng.

Tương tự, kết quả 290/290 test, 0 lỗi tải hoặc 0 HIGH/CRITICAL chỉ mô tả build và môi trường tương ứng trong báo cáo. Chúng không tự khẳng định production readiness. Khi tái lập, cần dùng database thử nghiệm riêng, tạo fixture mới cho bài tranh ghế, ghi lại commit/image và đọc file CSV/đối soát kèm theo.

**Báo cáo kiểm chứng:**

- [Tổng hợp Pha 2: cách chạy, bài test và liên kết kết quả](../load-tests/README-PHASE2.md)
- [Kiểm thử tải, phân quyền và bảo mật ban đầu](../load-tests/results/phase2-verification/README.md)
- [Đo lặp tải và xác minh bảo mật](../load-tests/results/phase2-repeat-verification/README.md)
- [Benchmark đọc chuyến và tải tăng 20–60 người](../load-tests/results/phase2-performance/README.md)
- [Gateway NGINX, HTTPS và failover](gateway-nginx-report.md)

## Kết luận

Pha 2 bắt đầu bằng việc xác định booking được tạo, xác nhận, hủy hay hết hạn như thế nào. PostgreSQL transaction, row lock, unique seat và idempotency biến các quy tắc đó thành kết quả bền vững trước retry và cạnh tranh. Payment giả lập mở rộng vòng đời đến bước xác nhận; outbox nối booking đã commit với thông báo. Phân trang, cache, metrics và request ID hỗ trợ hiệu năng đọc và chẩn đoán; gateway, CI và các báo cáo kiểm thử cho biết hành vi đã được kiểm chứng trong những điều kiện nào.
