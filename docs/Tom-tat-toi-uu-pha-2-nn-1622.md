# Tóm tắt 9 nâng cấp Pha 2 của nn-1622

| STT | Nâng cấp | Mục đích | Pha 1 làm thế nào? | Pha 2 nâng cấp gì? | Link code so sánh | Kết quả đạt được |
|:---:|---|---|---|---|---|---|
| 1 | Projection | Giảm xử lý khi xem chuyến | Tải dữ liệu thành Entity rồi dùng Mapper đổi sang Trip. | Lấy đúng các trường cần dùng để tạo thẳng Trip. | [Pha 1][doi-cu] → [Pha 2][doi-moi]<br>[Truy vấn mới][doc-moi] | Bỏ một bước chuyển đổi. p95 đọc chuyến giữ ở [5 ms trên Kaggle][kaggle] và [8 ms trên Windows][windows]. |
| 2 | Gộp câu SQL | Giảm số lượt hỏi cơ sở dữ liệu | Khóa và đọc chuyến, sau đó gửi lệnh trừ ghế riêng. | **Bản thử** gộp khóa, kiểm tra, trừ ghế và lấy giá trong một lệnh. | [Pha 1][dat-cu] → [Bản thử][dat-thu]<br>[Main hiện tại][dat-main] | p95 đặt vé giảm từ [23 xuống 22 ms][moc-do] trên Kaggle và [88 xuống 48 ms][windows] trên Windows. |
| 3 | Idempotency-Key | Tránh tạo đơn trùng khi bấm lại | Mỗi lần gửi có thể tạo thêm một đơn. | Tra mã lần đặt theo tài khoản. Nội dung khớp thì trả đơn cũ. | [Pha 1][gui-cu] → [Pha 2][gui-main]<br>[Test][bam-lai] | Test kiểm tra **2 lần gửi, 1 đơn**, chỉ trừ 1 ghế. Đổi nội dung với mã cũ thì trả 409. |
| 4 | Transactional Outbox | Thử lại khi gửi thư lỗi | Lưu vé nhưng chưa ghi việc gửi thư xác nhận. | Lưu việc gửi thư cùng lúc xác nhận vé. Tác vụ nền gửi sau. | [Pha 1][thu-cu] → [Pha 2][thu-main]<br>[Gửi lại][xu-ly-thu] | [Test][thu-test] kiểm tra việc gửi thư vẫn còn sau lỗi và được xóa khi gửi thành công. |
| 5 | Locust | Đo tải khi nhiều khách cùng dùng | Thử đọc chuyến và đặt vé riêng. | Trộn tìm, xem, đặt và hủy. Đo lặp rồi tăng số người dùng. | [Pha 1 đọc][tai-get] · [đặt][tai-post]<br>[Pha 2][hon-hop] · [tăng tải][tang] | [60 người ảo trên Windows][kq-tang] tạo **116,75 yêu cầu/giây**, 0 lỗi, 0/72 chuyến lệch ghế. |
| 6 | Last Seat Test | Kiểm tra tranh ghế cuối | Cho 2 yêu cầu tranh 1 ghế trong bài thử tích hợp. | Cho 8 tài khoản cùng gửi yêu cầu mua ghế cuối qua API. | [Pha 1][test-cu] → [Pha 2][ghe-cuoi] | [1 người đặt được, 7 người nhận 409][kq-ghe] vì hết ghế. [Còn 0 ghế trống][kq-db]. |
| 7 | Mở rộng kiểm thử | Phát hiện sai lệch khi gặp lỗi | Kiểm tra hoàn ghế và xóa đơn khi lưu thất bại. | Thử mã sai, trùng mã khác tài khoản, gửi lại sau hủy và hoàn tác cả thư. | [Pha 1][test-cu] → [Pha 2][diff-test]<br>[Hoàn tác][test-loi] | **Thêm 5 ca mới** và mở rộng test hoàn tác để kiểm tra đơn, ghế, mã đặt và thư. |
| 8 | Rate Limiting | Dùng chung hạn mức đăng nhập | Mỗi máy chủ tự đếm số lần đăng nhập. | Hai máy chủ dùng chung bộ đếm PostgreSQL theo IP và đường dẫn. | [Pha 1][dem-cu] → [Pha 2][dem-moi]<br>[Cấu hình][staging] | [Thử trên 2 máy chủ][kq-bm] ghi nhận 10 lần sai trả 401, **lần 11 bị chặn với mã 429**. |
| 9 | NGINX, Trivy, ArchUnit, Audit Log | Kiểm soát truy cập, bảo mật và kiến trúc | Đã đổi được quyền nhưng chưa ghi lịch sử. Chưa có bộ kiểm tra này. | Thêm cổng HTTPS, quét thư viện và Docker, kiểm tra kiến trúc, ghi lịch sử đổi quyền. | [Pha 1][audit-cu] → [Nhật ký][audit-moi]<br>[NGINX][nginx] · [Trivy][quy-trinh] · [ArchUnit][cau-truc] | [Lần quét cũ][kq-bm] có **0 phát hiện HIGH/CRITICAL**. Thêm 3 luật kiến trúc và [test nhật ký][test-audit]. |

**Cách đọc bảng.** Mục 1 đã có trên main. Mục 2 chỉ có ở bản thử nghiệm. Số đo ở hai mục này so sánh Pha 1 dựng lại với Pha 2 thử nghiệm, cùng 20 người dùng ảo trong 60 giây. p95 là ngưỡng thời gian mà khoảng 95% yêu cầu được xử lý trong khoảng đó hoặc nhanh hơn.

[So sánh Pha 1 với main][diff-main] · [So sánh Pha 1 với bản thử nghiệm][diff-thu] · [Xem phần tối ưu đọc đã tích hợp][doc-main]

## 1. Projection

- **Pha 1** — [Tải dữ liệu chuyến, tuyến và xe][doc-cu] rồi [chuyển từ `TripEntity` sang `Trip`][doi-cu].
- **Pha 2** — Em dùng [`SELECT new Trip(...)`][doc-moi] để lấy đúng trường cần dùng và [bỏ bước chuyển đổi][doi-moi]. Ví dụ, phần tóm tắt xe chỉ lấy loại xe, sức chứa và tên nhà xe.
- **Kết quả** — Thời gian phản hồi p95 khi đọc chuyến giữ nguyên ở [5 ms trên Kaggle][kaggle] và [8 ms trên Windows][windows]. [Test đọc lại chuyến][kiem-doc] kiểm tra 4 ghế ban đầu, còn 2 sau khi đặt và trở về 4 sau khi hủy.

Trên main, [xem chi tiết][chi-tiet] và [tìm không phân trang][tim-moi] dùng Projection. [Danh sách phân trang][phan-trang] vẫn dùng Entity.

## 2. Gộp câu SQL

- **Pha 1** — Java [khóa và đọc chuyến][dat-cu], kiểm tra rồi gửi [lệnh trừ ghế riêng][ghe-cu].
- **Pha 2 thử nghiệm** — Em viết [`reserveSeats`][goi-thu] để [gộp khóa, kiểm tra, trừ ghế và lấy giá vào một câu SQL][dat-thu]. Bớt một lượt chờ cơ sở dữ liệu. Lưu đơn vẫn là bước riêng.
- **Kết quả** — p95 đặt vé giảm **23 → 22 ms trên Kaggle** và **88 → 48 ms trên Windows**. [Xem code thay đổi ở `9cb5fa4`][diff-giu].

Trên main, [dòng 76][dat-main] khóa chuyến, dòng 92 chọn số ghế, [dòng 93][tru-ghe] trừ ghế riêng. Đơn mới ở trạng thái `PENDING` chờ thanh toán.

## 3. Idempotency-Key

- **Pha 1** — [Yêu cầu đặt vé][gui-cu] chưa có mã để nhận ra khách đang gửi lại đơn cũ.
- **Pha 2** — Em [thêm khóa theo tài khoản][gui-pt]. Main [nhận mã lần đặt][nhan-ma] và [trả đơn cũ ở dòng 72][gui-main] nếu nội dung khớp. Giữ mã nhưng đổi số lượng thì trả lỗi 409.
- **Kiểm chứng** — [Bài thử gửi hai lần][bam-lai] yêu cầu hai phản hồi 201 giống nhau, chỉ một đơn trong cơ sở dữ liệu và số ghế giảm từ 4 xuống 3.

## 4. Transactional Outbox

- **Pha 1** — [Lưu vé][thu-cu] nhưng chưa ghi lại việc gửi thư xác nhận vé.
- **Pha 2** — Em [thêm bảng chờ gửi thư][thu-pt]. Main [ghi việc gửi thư khi xác nhận vé][thu-main]. [Tác vụ nền][xu-ly-thu] gửi sau khi lưu thành công.
- **Kiểm chứng** — [Test giả lập lỗi gửi thư][thu-test] yêu cầu giữ lại việc chưa gửi và xóa sau khi thử lại thành công. Thư vẫn có thể trùng nếu ứng dụng dừng sau khi gửi nhưng trước khi xóa.

## 5. Locust

- **Pha 1** — Có kịch bản riêng cho [đọc chuyến][tai-get] và [đặt vé][tai-post].
- **Pha 2** — Em [trộn tìm chuyến, xem chi tiết, đặt rồi hủy][hon-hop] theo trọng số 3:1:1, [đo lặp][lap], [tái lập bài đo Pha 1][dung-lai] và [tăng tải][tang].
- **Kết quả** — [60 người ảo trên Windows][kq-tang] tạo 7.005 yêu cầu trong 60 giây, đạt **116,75 yêu cầu/giây** cho nhiều thao tác, 0 lỗi, 0/72 chuyến lệch ghế. Trong [bài đo lặp riêng][kq-lap], trung vị p95 tăng từ 23 lên 56 ms giữa hai bản Pha 2. Tải nền khác nhau nên chưa kết luận nguyên nhân.

## 6. Last Seat Test

- **Pha 1** — [Hai yêu cầu đồng thời][test-cu] tranh một ghế trong bài kiểm thử tích hợp.
- **Pha 2** — Em viết [bài thử tám tài khoản][ghe-cuoi]. Mỗi tài khoản chờ ở cùng điểm xuất phát rồi gửi yêu cầu mua một ghế.
- **Kết quả** — [Một lần 201 và bảy lần 409 vì hết ghế][kq-ghe]. [Đối chiếu cơ sở dữ liệu][kq-db] còn 0 ghế trống và 1 ghế đã xác nhận.

## 7. Mở rộng kiểm thử

- **Pha 1** — [Đã kiểm tra hoàn tác][test-cu] khi lưu vé lỗi, yêu cầu trả ghế và không để lại đơn.
- **Pha 2** — Em thêm [trường hợp hai yêu cầu cùng đặt khi còn đủ ghế][dat-2] và [hủy lặp trong lúc đặt mới][test-huy-lap]. Em mở rộng [test hoàn tác][test-loi] để kiểm tra cả khóa, thư và khả năng dùng lại mã đặt.
- **Kết quả cần đạt** — [Năm ca mới ở `0a7094e`][diff-test] gồm [ba mã sai bị từ chối][test-key], [hai tài khoản dùng cùng mã vẫn có đơn riêng][test-2] và [gửi lại sau hủy không giữ ghế lần nữa][test-huy].

## 8. Rate Limiting

- **Pha 1** — [Mỗi máy chủ tự đếm][dem-cu]. Nếu máy A nhận 6 lần và máy B nhận 4 lần, từng máy đều thấy chưa đến 10.
- **Pha 2** — Em thêm [bộ đếm chung trên PostgreSQL][dem-moi] theo địa chỉ IP và đường dẫn, [bật trên môi trường thử triển khai][staging].
- **Kết quả** — [Lần thử với hai máy chủ][kq-bm] ghi nhận 10 lần đăng nhập sai trả 401. Lần thứ 11 trong cùng 60 giây bị chặn với mã 429.

## 9. NGINX, Trivy, ArchUnit, Audit Log

- **NGINX** — Em [thiết lập cổng HTTPS][diff-bao-mat] để giới hạn lưu lượng. Nhóm tiếp tục sửa [cấu hình trên main][nginx].
- **Trivy** — Em nâng Spring Boot từ 4.0.8 lên 4.0.10 và [thêm kiểm thử Maven, quét thư viện và bản Docker][quy-trinh]. [Lần quét đã lưu][kq-bm] ghi 0 phát hiện mức HIGH/CRITICAL trên bản đó.
- **ArchUnit** — Em viết [ba luật kiểm tra kiến trúc][cau-truc]. Ví dụ, lớp nhận yêu cầu không được gọi thẳng tầng dữ liệu.
- **Audit Log** — Pha 1 đã [cho phép đổi quyền][audit-cu]. Em [ghi thêm người thao tác, người được đổi, quyền cũ và quyền mới][audit-moi]. [Xem test đối chiếu nhật ký][test-audit].

## Bảng số liệu đối chiếu Pha 1 → Pha 2

Pha 1 dựng lại `4183e27` → Pha 2 thử nghiệm `9cb5fa4`. p95 và p99 là ngưỡng thời gian để lần lượt 95% và 99% yêu cầu nhận được phản hồi. RPS là số yêu cầu trung bình mỗi giây.

| Nơi đo và thao tác | p95 (ms) | p99 (ms) | RPS | Thay đổi p95 |
|---|---:|---:|---:|---|
| [Kaggle · đọc chuyến][kaggle] | 5 → 5 | 7 → 7 | 48,28 → 48,40 | Giữ nguyên |
| Kaggle · đặt vé [Pha 1][kg1] / [Pha 2][kg2] | 23 → 22 | 39 → 38 | 47,00 → 47,06 | Giảm 4,35% |
| [Windows · đọc chuyến][windows] | 8 → 8 | 14 → 11 | 47,53 → 47,82 | Giữ nguyên |
| Windows · đặt vé [Pha 1][win1] / [Pha 2][win2] | 88 → 48 | 190 → 84 | 44,50 → 45,49 | Giảm 45,5% |

Cả hai bản ghi nhận 0 lỗi Locust và 0/1.000 chuyến lệch ghế trong bài đặt vé đối chứng. Trên Kaggle, CPU Java tăng từ 71,05% lên 81,27% và bộ nhớ đỉnh tăng từ 571,50 lên 622,31 MiB. Mỗi mức mới đo một lượt.

> **Dễ nhầm khi thi.** Mức giảm 35,3% là [34 → 22 ms giữa hai bản Pha 2][moc-do]. Pha 1 lưu ban đầu là 25 ms. Bảng dùng 23 ms vì đây là Pha 1 dựng lại cùng phiên Kaggle.

**Muốn đánh giá main**, cần sửa [kịch bản đòi `CONFIRMED` ngay khi đặt][phan-hoi] và [cách đếm bỏ sót ghế `PENDING`][doi-soat]. Đo riêng tạo đơn, thanh toán và hủy. Kiểm tra ghế trống cộng [số ghế trong `trip_seats`][xem-ghe] bằng sức chứa trên chuyến có đủ dữ liệu.

**Phần nhóm tích hợp** gồm [Redis][redis], [phân trang][phan-trang], [đo thời gian lấy khóa][toc-do], [thanh toán mô phỏng][payment], [hoàn tiền][hoan], các thay đổi NGINX về sau, Semgrep và ZAP.

[diff-main]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/compare/4183e276faf49aea1961bcfab1a063c47ba6461f...0a7094e25631b58769873df9978650cdde74b648
[diff-thu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/compare/4183e276faf49aea1961bcfab1a063c47ba6461f...9cb5fa42c04e5786b1742740fc50658429d3ff34
[doc-main]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/commit/f9d4b34cedb54839e9ec9b58215161da6b5af041
[diff-giu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/commit/9cb5fa42c04e5786b1742740fc50658429d3ff34
[diff-bao-mat]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/commit/1086cb6c62b8cdacdd8efb87371326ce7d47e58e
[diff-test]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/commit/0a7094e25631b58769873df9978650cdde74b648
[doc-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L59-L100
[doi-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/data/adapter/TripRepositoryAdapter.java#L59-L75
[doc-moi]: ../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L22
[doi-moi]: ../src/main/java/com/example/busbooking/data/adapter/TripRepositoryAdapter.java#L105
[tim-moi]: ../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L104
[chi-tiet]: ../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L158
[phan-trang]: ../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L126
[kiem-doc]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L152
[dat-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/business/service/BookingService.java#L27-L47
[dat-thu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/9cb5fa42c04e5786b1742740fc50658429d3ff34/src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L118-L135
[goi-thu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/9cb5fa42c04e5786b1742740fc50658429d3ff34/src/main/java/com/example/busbooking/business/service/BookingService.java#L39-L54
[dat-main]: ../src/main/java/com/example/busbooking/business/service/BookingService.java#L76
[tru-ghe]: ../src/main/java/com/example/busbooking/business/service/BookingService.java#L93
[ghe-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java#L102-L124
[dat-2]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L196
[kaggle]: ../load-tests/results/phase2-performance/README.md#L21
[windows]: ../load-tests/results/phase2-performance/README.md#L55
[win1]: ../load-tests/results/phase2-performance/data/windows-phase1-rebuilt/booking_summary.csv
[win2]: ../load-tests/results/phase2-performance/data/windows-phase2/booking_summary.csv
[kg1]: ../load-tests/results/phase2-performance/data/kaggle-phase1-rebuilt/booking_summary.csv
[kg2]: ../load-tests/results/phase2-performance/data/kaggle-phase2/booking_summary.csv
[gui-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/api/controller/BookingController.java#L27-L33
[gui-pt]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/a1c08f193a6993a5d8d91d1860ff65d1741cc2bf/src/main/java/com/example/busbooking/business/service/BookingService.java#L60-L84
[gui-main]: ../src/main/java/com/example/busbooking/business/service/BookingService.java#L64
[nhan-ma]: ../src/main/java/com/example/busbooking/api/controller/BookingController.java#L27
[thu-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/business/service/BookingService.java#L42-L46
[thu-pt]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/a1c08f193a6993a5d8d91d1860ff65d1741cc2bf/src/main/java/com/example/busbooking/business/service/BookingService.java#L51-L57
[thu-main]: ../src/main/java/com/example/busbooking/business/service/BookingService.java#L106
[xu-ly-thu]: ../src/main/java/com/example/busbooking/notification/BookingConfirmationDispatcher.java#L25
[thu-test]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L530
[test-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L190-L226
[bam-lai]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L419
[test-key]: ../src/test/java/com/example/busbooking/business/BookingServiceTest.java#L63
[test-2]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L451
[test-huy]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L468
[test-loi]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L502
[test-huy-lap]: ../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java#L381
[tai-get]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/load-tests/scripts/get_trip_locust.py#L4-L11
[tai-post]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/load-tests/scripts/post_booking_locust.py#L21-L46
[hon-hop]: ../load-tests/scripts/mixed_locust.py#L26
[ghe-cuoi]: ../load-tests/scripts/last_seat_test.py#L73
[lap]: ../load-tests/scripts/mixed_benchmark.py#L10
[tang]: ../load-tests/scripts/expanded_benchmark.py#L125
[dung-lai]: ../load-tests/scripts/phase1_replay.py#L232
[kq-lap]: ../load-tests/results/phase2-repeat-verification/README.md#L5
[kq-tang]: ../load-tests/results/phase2-performance/README.md#L69
[kq-ghe]: ../load-tests/results/phase2-verification/last-seat.json
[kq-db]: ../load-tests/results/phase2-verification/staging-smoke.json
[dem-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/security/ratelimit/AuthRequestRateLimiter.java#L6-L26
[dem-moi]: ../src/main/java/com/example/busbooking/security/ratelimit/PostgresAuthRateLimiter.java#L17
[staging]: ../compose.staging.yaml#L29
[audit-cu]: https://github.com/ryanleeswe/BusBookingSystemDevelopment/blob/4183e276faf49aea1961bcfab1a063c47ba6461f/src/main/java/com/example/busbooking/data/adapter/RoleManagementRepositoryAdapter.java#L21-L38
[audit-moi]: ../src/main/java/com/example/busbooking/data/adapter/RoleManagementRepositoryAdapter.java#L21
[cau-truc]: ../src/test/java/com/example/busbooking/ArchitectureTest.java#L14
[nginx]: ../deploy/nginx/staging.conf#L27
[quy-trinh]: ../.github/workflows/security.yml#L38
[kq-bm]: ../load-tests/results/phase2-repeat-verification/README.md#L32
[phan-hoi]: ../load-tests/scripts/expanded_benchmark.py#L172
[doi-soat]: ../load-tests/scripts/phase1_replay.py#L116
[xem-ghe]: ../src/main/resources/db/migration/V17__booking_lifecycle_seats_and_idempotency.sql#L19
[toc-do]: ../src/main/java/com/example/busbooking/config/LockWaitMetrics.java#L18
[redis]: ../src/main/java/com/example/busbooking/api/service/TripSearchReadCache.java#L25
[payment]: ../src/main/java/com/example/busbooking/business/service/PaymentService.java#L65
[hoan]: ../src/main/java/com/example/busbooking/business/service/StandardBookingCancellationPolicy.java#L15
[moc-do]: ../load-tests/results/phase2-performance/README.md#L34
[test-audit]: ../src/test/java/com/example/busbooking/api/ProfileAndRolesIntegrationTest.java#L145
