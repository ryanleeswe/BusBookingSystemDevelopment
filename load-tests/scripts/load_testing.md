# Hướng dẫn kiểm thử tải BusBooking trên Kaggle CPU

## Tải hỗn hợp tìm chuyến, đặt vé và hủy vé

Chạy `mixed_locust.py` với một worker, trên database test riêng. Cung cấp `BUSBOOKING_TEST_JWTS` là mảng JSON chứa một token từ mỗi tài khoản USER đã xác minh và `BUSBOOKING_BOOKING_TRIP_IDS` là mảng JSON các ID chuyến `SCHEDULED` dành riêng cho bài test. Số token phải đủ cho số người dùng ảo. Fixture nên dùng các chuyến có số ghế trống ban đầu bằng sức chứa xe.

```powershell
locust -f load-tests/scripts/mixed_locust.py --host http://localhost:8085 --headless -u 8 -r 4 -t 60s --stop-timeout 20 --csv mixed --only-summary
```

Kịch bản chọn tác vụ với trọng số 3 tìm chuyến, 1 xem chi tiết và 1 đặt vé rồi hủy ngay khi đặt thành công. `409 INSUFFICIENT_SEATS` của luồng đặt vé có dòng thống kê riêng. HTTP `429`, `5xx` và lỗi bất ngờ được tính là thất bại của workload. Đọc RPS, p95/p99 và cả CSV lỗi để phân loại theo endpoint. Sau lượt chạy, đối chiếu số ghế của mỗi chuyến với sức chứa và vé `CONFIRMED`, kiểm tra không còn vé `CONFIRMED` trong fixture hỗn hợp và tạo fixture mới cho lượt tiếp theo. Ghi rõ lượt chạy đi thẳng vào backend hay qua gateway.

Để so sánh hai build, chạy mỗi build trên một database thử nghiệm tạo từ cùng fixture, với cùng cấu hình JVM, PostgreSQL và số người dùng. Dùng một máy riêng để phát tải nếu có thể. Mỗi lượt mặc định có 30 giây warm-up, sau đó đo 120 giây. Locust đặt lại bộ đếm khi đạt số người dùng mục tiêu. Kết quả warm-up và kết quả đo được ghi vào các CSV riêng.

```sh
python load-tests/scripts/mixed_benchmark.py --host http://localhost:8085 --output results/build-a
```

Runner thực hiện ba lượt và ghi `summary.csv` gồm số request, số lỗi, RPS, p95 và p99 theo endpoint và theo lượt. Đối chiếu DB trước và sau benchmark. Chạy lại trên fixture sạch nếu còn vé xác nhận hoặc số ghế mất cân bằng. Khi so sánh, ghi SHA-256 của JAR và lấy mẫu CPU/RSS của Java, log GC và số kết nối/chờ khóa trong `pg_stat_activity` theo cùng mốc thời gian với CSV.

## Tải tăng với nhiều hành vi

`expanded_benchmark.py` đo lần lượt **20, 40 và 60 người dùng ảo**. Mỗi người dùng đăng nhập bằng tài khoản USER riêng trước khi đo. Fixture mô phỏng một hãng xe với 3 tuyến, 6 lượt khởi hành mỗi tuyến mỗi ngày trong 4 ngày, 36 ghế/chuyến. Tác vụ có trọng số 12 tìm theo điểm đi, điểm đến và ngày, 3 xem danh sách, 8 xem chi tiết chuyến, 4 đặt một ghế với `Idempotency-Key`, 2 xem lịch sử đặt vé và 1 hủy vé đã đặt. Nếu chưa có vé để hủy, người dùng xem lịch sử. Nhịp nghỉ 0,3–0,7 giây tạo đợt tập trung nhiều thao tác trong thời gian ngắn. Số người dùng ảo là số phiên hoạt động đồng thời. Đọc RPS thực tế trong CSV để xác định tải.

Khởi động một backend trỏ vào **database benchmark mới** đã được Flyway tạo schema. Trên tiến trình backend test, đặt `AUTH_RATE_LOGIN_LIMIT=120` cho bước phát token fixture ngoài cửa sổ đo. Dùng Mailpit nếu muốn giữ luồng gửi xác nhận hoạt động trong lúc đo. Chạy các lệnh dưới đây từ gốc repository và sửa DSN theo database benchmark.

```powershell
python -m pip install locust==2.47.0 'psycopg[binary]' bcrypt psutil tzdata
$env:BUSBOOKING_BENCH_DSN = 'host=127.0.0.1 port=55433 dbname=busbooking_bench user=busbooking_test password=local_test_only'
python load-tests/scripts/expanded_benchmark.py --host http://127.0.0.1:8085 --output target/load-expanded-01 --users 20 40 60 --warmup 20 --duration 60 --spawn-rate 10
```

Thêm `--java-pid <PID>` nếu muốn đo CPU và RSS của tiến trình Java theo chu kỳ một giây. Runner đi thẳng vào backend và dùng PostgreSQL trong DSN để đối soát. Runner tự tạo dữ liệu giả, cho mỗi mức warm-up đủ 20 giây sau khi tất cả người dùng được tạo, sau đó tính thống kê từ các request bắt đầu trong đúng 60 giây đo. Runner chờ request đang thực hiện kết thúc trước khi đối soát, xóa booking fixture và khôi phục ghế trước khi sang mức tiếp theo. Dữ liệu ở mức cuối còn trong database để kiểm tra lại, do đó dùng database trống mới và thư mục kết quả mới cho lần chạy sau.

- `summary.csv` có RPS tổng, RPS thành công, trung bình, p50, p95, p99 và tỷ lệ lỗi theo mỗi API. `409 INSUFFICIENT_SEATS` được đếm riêng trong `seat_conflicts` và có mặt trong RPS tổng. Lỗi mạng, HTTP 429, 5xx và mã bất ngờ được tính là lỗi yêu cầu.
- `u*_requests.csv` lưu thời điểm bắt đầu tương đối, mã HTTP và độ trễ từng request. `u*_resources.csv` lưu CPU/RSS Java khi có PID, số kết nối PostgreSQL và số kết nối đang chờ khóa tại từng mẫu. CPU Java 100% tương ứng một lõi logic. `manifest.json` lưu cấu hình và các mốc UTC của cửa sổ đo.
- `seat-check.csv` kiểm tra `ghế trống + số ghế đã xác nhận = sức chứa xe` ở từng chuyến. Số vé xác nhận có thể lớn hơn 0 do kịch bản giữ phần lớn vé. Số liệu đối soát bao gồm cả ramp-up và warm-up. Runner trả mã lỗi nếu còn chuyến lệch ghế, xảy ra lỗi yêu cầu trong cửa sổ đo hoặc phát hiện lỗi trong tác vụ Locust.

## Kiểm tra tranh chấp ghế cuối

Dùng database test riêng với một Trip `SCHEDULED` chỉ còn đúng một ghế và 2–50 tài khoản USER test độc lập. Nạp access token của các tài khoản vào biến môi trường `BUSBOOKING_TEST_JWTS` dưới dạng mảng JSON. Script dùng thư viện chuẩn Python, mở các request đồng thời và chỉ in số lượng phản hồi.

```powershell
python load-tests/scripts/last_seat_test.py --base-url http://localhost:8085 --trip-id 42
```

Thay ID bằng fixture thực tế. Với HTTPS staging, dùng hostname khớp chứng chỉ và thêm `--ca-file` nếu máy test cần CA riêng. Kết quả đạt khi có đúng một `201`, tất cả phản hồi còn lại là `409 INSUFFICIENT_SEATS` và API trả 0 ghế trống sau lượt chạy. HTTP `429`, lỗi mạng và mã lỗi khác làm lượt kiểm tra thất bại. Dùng fixture mới hoặc khôi phục dữ liệu cho mỗi lần chạy vì lượt thành công tiêu thụ ghế. Đối chiếu thêm booking `CONFIRMED` trong DB test nếu cần kiểm chứng toàn vẹn lưu trữ.

## Chuẩn bị

1. Trên Windows, build backend Spring Boot từ đúng commit cần đo:
   ```powershell
   .\mvnw.cmd -DskipTests clean package
   ```
   Chọn JAR chạy được trong `target/` (**không chọn `.jar.original`**); lưu Git commit, trạng thái source lúc build và hash JAR/fixture/script. Manifest cũ chỉ ghi hash JAR, chưa đủ xác minh commit source đã đo.
2. Tạo **Private Kaggle Dataset** chứa JAR và một dataset chứa `busbooking_seed.sql` (chỉ dữ liệu giả lập).
3. Tạo Kaggle Notebook; chọn **Accelerator: None (CPU)**, **Internet: On**, rồi đính kèm hai dataset.
4. Import notebook tại `load-tests/notebook/busbooking-kaggle-cpu-test.ipynb` (đường dẫn từ gốc repository).

## Thứ tự chạy trong notebook

1. **Phần 1–5:** Cài Locust/Java/PostgreSQL, chọn JAR, khởi động backend; kiểm tra `GET /api/trips` trả HTTP 200. Kiểm tra phiên bản psutil thực sự được nạp: output cũ ghi `5.9.5` dù cell cài yêu cầu `>=6,<9`; nguyên nhân chưa xác minh, không mặc định chạy lại sẽ dùng cùng phiên bản.
2. **Phần 6:** Nạp seed SQL vào **database Kaggle riêng**; chỉnh `SEED_SQL_PATH` theo đường dẫn thực tế được tìm thấy dưới `/kaggle/input/`. **Chỉ import một lần** vào database mới.
3. **Phần 7–8:** Tạo Locust GET rồi đo **1, 5, 10, 20 users × 60 giây/mức**.
4. **Phần 9:** Lưu thống kê GET và manifest môi trường. Kết quả cũ dùng snapshot CSV khác console cuối lượt ở cả GET/POST; nguyên nhân và mốc chuẩn chưa xác minh. Khi đo lại cần thống nhất mốc thống kê, lưu phiên bản psutil và mẫu CPU/RSS gốc; RAM RSS/1024² là MiB, CPU lấy trực tiếp `Process.cpu_percent()` chưa chia số CPU logic.
5. **Phần 10:** Đăng ký USER test, xác minh OTP bằng Mailpit, tạo **fixture Booking mới**. Dùng **kịch bản POST cuối** (`booking_clean_locust.py` hoặc `scripts/post_booking_locust.py`), với 1.000 Trip × 4 ghế; chạy **20 users × 60 giây**. **Bỏ qua lượt POST thử 200 Trip/800 ghế nếu chỉ muốn đo baseline chính thức**, vì lượt đó sẽ tạo HTTP 409 khi hết ghế.
6. **Phần 10.5:** Kiểm tra tính nhất quán số ghế (`Trips with incorrect seat balance: 0`).
7. **Phần biểu đồ và xuất báo cáo (nếu có trong notebook đã cập nhật):** Tạo PNG, CSV, ZIP cuối và tải từ Kaggle **Output**.

> **Không bấm Run All tùy tiện:** các cell seed Trip và POST Booking **thay đổi dữ liệu**. Nếu đã chạy một lượt, tạo fixture mới/khôi phục database thử nghiệm sạch trước khi đo lại. Không bao giờ trỏ Kaggle notebook vào PostgreSQL development hoặc production.

**Không đưa mật khẩu, JWT, OTP, `.env`, file dữ liệu người dùng thật hoặc JAR chứa cấu hình nhạy cảm lên GitHub công khai.**
