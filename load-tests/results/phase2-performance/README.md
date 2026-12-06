# Pha 2 · Đo hiệu năng và thử tải tăng

**Tái lập số liệu từ nhánh `nn-cutii` tại commit `9cb5fa4`.** Các số liệu và thay đổi POST dưới đây thuộc bản đó. Nhánh `main` tích hợp báo cáo và tối ưu đọc chuyến, đồng thời dùng luồng giữ ghế PENDING riêng.

**Ngày đo 05/12/2026 (UTC+7).** Sau tối ưu, p95 đặt vé trên Kaggle là **22 ms**, giảm từ **34 ms** ở bản Pha 2 trước tối ưu. Mốc nhóm 1 là **25 ms**. Bài tải tăng riêng trên máy test đạt **116,75 req/s** ở **60 người dùng ảo**, với **0 lỗi và 0/72 chuyến lệch ghế**. [Báo cáo nhóm 1](../busbooking_baseline/phase1_load_testing_report.md) · [Notebook Pha 2 trước tối ưu, riêng tư](https://www.kaggle.com/code/namhai2211/notebookb459498ec2) · [Phiên Kaggle đối chứng, riêng tư](https://www.kaggle.com/code/namhai2211/bus-booking-benchmark-pha-2-cpu/output?scriptVersionId=378559201)

## Đo lại theo cấu hình Kaggle của nhóm 1

| Thiết lập | Giá trị |
|---|---|
| Môi trường | Kaggle CPU, Xeon 2,20 GHz, 4 CPU logic, RAM 31,35 GiB. Java, PostgreSQL, Mailpit và Locust cùng phiên, API gọi qua loopback |
| Công cụ | Corretto 21.0.13, PostgreSQL 16.15, Mailpit 1.32.0, Locust 2.47.0, psutil 5.9.5. Python 3.13.18 trong lượt mới, 3.13.15 trong manifest nhóm 1 |
| JVM | `-Xms256m -Xmx1024m -Duser.timezone=UTC`, Spring profile `dev` |
| GET | 1, 5, 10, 20 người dùng ảo, 60 giây mỗi mức, tỉ lệ danh sách và chi tiết 3:1, chi tiết Trip 3, seed gốc 5 chuyến |
| POST | 20 người dùng ảo, 60 giây, một USER đã xác minh, một ghế mỗi yêu cầu, phân bổ tối đa 4 yêu cầu/chuyến trên 1.000 chuyến 4 ghế |
| Nhịp tải | Tăng `min(users, 5)` người/giây, nghỉ ngẫu nhiên 0,2–0,6 giây, ramp-up nằm trong cửa sổ đo |
| Chỉ số | Thống kê từ `*_stats.csv`, cùng mốc snapshot cho cả hai phía. CPU trung bình và RSS đỉnh (MiB) lấy mẫu tiến trình Java khoảng 1 giây/lần. CPU 100% tương ứng một lõi logic |

Kaggle trả 404 cho đường dẫn Dataset của JAR gốc trong tài khoản đang dùng. Phép đo đối chứng dùng JAR dựng lại từ `4183e27`, commit thêm notebook ngày nhóm 1 đo. Hash dựng lại khác hash `64da53747b23a455d370e9385d333f16a59dc49bb17944bda664f5e249e734ee` của JAR gốc. Lượt trước tối ưu (`a1c08f1`) tạo thẳng 1.000 chuyến POST từ ID 6. Lượt gốc và lượt tái lập đều tạo thêm 200 chuyến chuẩn bị, rồi mới tạo 1.000 chuyến POST từ ID 206. [Manifest nhóm 1](../busbooking_baseline/manifest.json) · [Notebook đối chiếu, riêng tư](https://www.kaggle.com/code/namhai2211/bus-booking-benchmark-pha-2-cpu)

### Đọc chuyến

| Người dùng ảo | Nhóm 1 lưu trữ RPS / p95 | Pha 2 trước tối ưu RPS / p95 | Pha 1 dựng lại RPS / p95 | Pha 2 tối ưu RPS / p95 |
|---:|---:|---:|---:|---:|
| 1 | 2,42 / 16 ms | 2,53 / 16 ms | 2,41 / 13 ms | 2,44 / 12 ms |
| 5 | 11,94 / 10 ms | 12,09 / 10 ms | 12,36 / 8 ms | 12,27 / 8 ms |
| 10 | 24,70 / 8 ms | 24,75 / 6 ms | 24,50 / 6 ms | 24,39 / 6 ms |
| 20 | 48,01 / 6 ms | 48,20 / 6 ms | 48,28 / 5 ms | 48,40 / 5 ms |

![So sánh GET theo số người dùng, p95, thông lượng, CPU và bộ nhớ](charts/compare-get.png)

Trong phiên đối chứng, Pha 2 đạt p95 bằng hoặc thấp hơn Pha 1 dựng lại ở cả bốn mức. Tại 20 người dùng ảo, p95 giữ **5 ms** và RPS tăng từ 48,28 lên 48,40. CPU Java trung bình tăng từ 15,08% lên 15,94% và RSS đỉnh từ 540,82 lên 543,10 MiB. So với mốc lưu trữ nhóm 1, p95 giảm từ 6 xuống 5 ms. [CSV Pha 1 dựng lại](data/kaggle-phase1-rebuilt/baseline_summary.csv) · [CSV Pha 2 tối ưu](data/kaggle-phase2/baseline_summary.csv)

### Đặt vé ở 20 người dùng ảo

| Lượt đo Kaggle | Requests | Req/s | TB (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU Java TB | RSS đỉnh (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Nhóm 1 lưu trữ | 2.789 | 47,21 | 16,09 | 25 | 40 | 0 | 83,02% | 643,30 |
| Pha 2 trước tối ưu | 2.754 | 46,64 | 17,91 | 34 | 59 | 0 | 99,06% | 622,50 |
| Pha 1 dựng lại, cùng phiên | 2.775 | 47,00 | 13,81 | 23 | 39 | 0 | 71,05% | 571,50 |
| Pha 2 tối ưu, cùng phiên | 2.779 | 47,06 | 13,00 | 22 | 38 | 0 | 81,27% | 622,31 |

![So sánh POST theo p95, p99, thông lượng, lỗi, CPU và bộ nhớ](charts/compare-booking.png)

So với Pha 2 trước tối ưu, p95 đặt vé giảm **35,3%**, p99 giảm **35,6%**, CPU Java giảm **17,79 điểm phần trăm** và thông lượng tăng từ 46,64 lên 47,06 req/s. So với mốc nhóm 1 lưu trữ, p95 giảm **12%** với thông lượng quanh 47 req/s. Trong cùng phiên, p95 giảm **23 → 22 ms**, trung bình giảm **13,81 → 13,00 ms**, còn CPU và RSS của Pha 2 tăng **10,22 điểm phần trăm** và **50,82 MiB** so với Pha 1 dựng lại. Pha 2 cũng ghi outbox xác nhận trong giao dịch và xử lý gửi email cùng lúc chạy tải. Mỗi mức có một lượt đo, nên chênh lệch 1 ms cùng phiên cần được đọc cùng CPU, bộ nhớ và độ dao động giữa phiên. [CSV Pha 2 trước tối ưu](data/kaggle-phase2-before/) · [CSV Pha 1 dựng lại](data/kaggle-phase1-rebuilt/booking_summary.csv) · [CSV Pha 2 tối ưu](data/kaggle-phase2/booking_summary.csv)

Cả hai bản trong phiên đối chứng có **0 lỗi Locust và 0/1.000 chuyến lệch ghế**. Số ghế đã xác nhận sau tải là 2.806 và 2.807. Các số này lấy từ DB sau khi Locust dừng, còn `Requests` lấy theo snapshot CSV. Thời gian p95 là mức mà 95% yêu cầu có độ trễ bằng hoặc thấp hơn. [Manifest tóm tắt](data/kaggle-session.json) · [CSV gốc, mẫu tài nguyên và ZIP đầy đủ](https://www.kaggle.com/code/namhai2211/bus-booking-benchmark-pha-2-cpu/output?scriptVersionId=378559201)

## Các thay đổi trong mã nguồn

- **Tìm và xem chuyến.** Hibernate truyền thẳng các cột cần cho phản hồi vào `Trip`, `RouteSummary` và `VehicleSummary`. API đọc giá và ghế trống trực tiếp từ cơ sở dữ liệu. [Truy vấn đọc chuyến](../../../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java)
- **Đặt vé.** PostgreSQL gộp khóa dòng chuyến, kiểm tra trạng thái và số ghế, trừ ghế và trả giá vào một câu SQL. Luồng cũ khóa chuyến, tải thêm quan hệ và gọi cập nhật ghế riêng. Việc lưu booking, khóa idempotency và ghi outbox hoàn tất trong cùng giao dịch. [Truy vấn giữ ghế](../../../src/main/java/com/example/busbooking/data/repository/SpringDataTripRepository.java) · [Dịch vụ đặt vé](../../../src/main/java/com/example/busbooking/business/service/BookingService.java)
- **Kiểm tra nhất quán.** Ca đặt đồng thời trên một chuyến còn hai ghế xác nhận đúng hai vé và số ghế cuối bằng 0. Các ca ghế cuối, rollback, hủy và đọc số ghế sau thay đổi cũng được kiểm tra. `mvnw.cmd -B -o test` đạt **290/290** trên PostgreSQL 16.16. [Kiểm thử đặt vé](../../../src/test/java/com/example/busbooking/integration/TripBookingIntegrationTest.java) · [Tóm tắt Maven](data/maven-tests.txt)

## Đo đối chứng trên máy Windows

Chạy tuần tự trên Windows 11, Intel i5-12450H với 12 CPU logic, Java 21.0.12, PostgreSQL 16.16 trong Docker, Mailpit 1.34.1 và Locust 2.47.0. Cùng hai script và fixture ở trên, mỗi build dùng một database trống. Pha 1 dựng từ `4183e27`, Pha 2 dùng mã đã tối ưu trên `a1c08f1`. [Manifest Pha 1](data/windows-phase1-rebuilt/manifest.json) · [Manifest Pha 2](data/windows-phase2/manifest.json)

| Workload | Người dùng ảo | RPS Pha 1 → Pha 2 | p95 (ms) Pha 1 → Pha 2 | p99 (ms) Pha 1 → Pha 2 |
|---|---:|---:|---:|---:|
| GET | 1 | 2,42 → 2,43 | 14 → 13 | 21 → 23 |
| GET | 5 | 12,10 → 12,14 | 11 → 11 | 17 → 17 |
| GET | 10 | 23,98 → 24,00 | 9 → 8 | 13 → 11 |
| GET | 20 | 47,53 → 47,82 | 8 → 8 | 14 → 11 |
| POST | 20 | 44,50 → 45,49 | 88 → 48 | 190 → 84 |

Với POST, p95 giảm **45,5%**, p99 giảm **55,8%** và RPS tăng **2,2%**. CPU Java trung bình từ 64,55% lên 64,71% và RSS đỉnh từ 556,62 xuống 552,29 MiB. Cả hai build có 0 lỗi ở tất cả mức và 0/1.000 chuyến lệch ghế. Độ trễ GET cải thiện ở một số mức, còn p99 ở 1 người dùng tăng 2 ms. Hai lượt chạy trên cùng máy giúp đối chiếu, mỗi cấu hình mới đo một lượt. [CSV và đối soát Pha 1](data/windows-phase1-rebuilt/) · [CSV và đối soát Pha 2](data/windows-phase2/)

## Thử tải tăng với nhiều hành vi

Bài đo dùng 20, 40 và 60 người dùng ảo, mỗi phiên dùng một tài khoản USER riêng. Fixture có 72 chuyến trên 3 tuyến trong 4 ngày, 36 ghế mỗi chuyến. Nhóm tải mô phỏng một đợt tập trung tìm chuyến và đặt vé của một hãng xe. Tìm theo tuyến và ngày, xem danh sách và chi tiết chiếm 23/30 trọng số tác vụ. Phần còn lại gồm đặt vé có `Idempotency-Key`, xem lịch sử và hủy một vé đã đặt. Nhịp nghỉ 0,3–0,7 giây. Mỗi mức có 20 giây warm-up sau khi đủ users và 60 giây đo.

| Người dùng ảo | Requests trong 60 giây | Req/s | p95 (ms) | p99 (ms) | Lỗi | HTTP 409 hết ghế | Chuyến lệch ghế |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 20 | 2.330 | 38,83 | 28,78 | 40,70 | 0 | 0 | 0/72 |
| 40 | 4.668 | 77,80 | 26,31 | 38,90 | 0 | 0 | 0/72 |
| 60 | 7.005 | 116,75 | 25,90 | 35,56 | 0 | 0 | 0/72 |

![Thông lượng, độ trễ và số lỗi ở 20, 40 và 60 người dùng ảo](charts/expanded-workload.png)

Thông lượng gần gấp ba giữa 20 và 60 người dùng ảo. Ở 60 người, p95 tìm theo tuyến/ngày là **10,05 ms**, đặt vé **32,60 ms**, xem lịch sử **18,22 ms** và hủy vé **51,19 ms**. Hủy vé có p95 cao nhất trong sáu hành vi. PostgreSQL đối soát đúng 72 chuyến ở mỗi mức. Lượt 60 người ghi 1.025 vé xác nhận còn hiệu lực và 291 vé đã hủy, tính cả warm-up. CPU Java trung bình quan sát từ 33,50% đến 39,29% của một lõi logic, RSS đỉnh lớn nhất 557,12 MiB. Chênh lệch độ trễ giữa các mức có thể chịu ảnh hưởng của thứ tự chạy và JVM warm-up. [CSV theo API](data/expanded-windows/summary.csv) · [Đối soát ghế](data/expanded-windows/seat-check.csv) · [Request và mẫu tài nguyên gốc](raw-windows.zip)

## Cách chạy lại và lấy số liệu

### Kaggle CPU

Từ gốc repository, tạo notebook độc lập có chứa mã nguồn hai bản và fixture. Import `target/busbooking-kaggle-phase2-standalone.ipynb` vào Kaggle, đặt **Accelerator = None**, **Internet = On**, rồi bấm **Save Version → Save & Run All**. Nếu nhóm 1 cấp quyền Dataset cũ, gắn đúng phiên bản Dataset chứa JAR gốc. Notebook kiểm tra SHA-256 và dùng nhãn `phase1-original` khi khớp. CSV, manifest và đối soát ghế nằm trong ZIP ở tab **Output**. Chỉnh `RUNS` trong notebook để đo lặp và đảo thứ tự hai bản ở lượt chẵn.

```powershell
python load-tests/notebook/package_kaggle_replay.py
```

[Notebook mẫu](../../notebook/busbooking-kaggle-phase2-replay.ipynb) · [ZIP của phiên đo đã hoàn tất, riêng tư](https://www.kaggle.com/code/namhai2211/bus-booking-benchmark-pha-2-cpu/output?scriptVersionId=378559201)

### Tải tăng trên máy test riêng

Build JAR bằng `./mvnw.cmd -DskipTests package`. Khởi động backend và Mailpit theo hướng dẫn của dự án với PostgreSQL **trống dành riêng cho benchmark**. Đặt `AUTH_RATE_LOGIN_LIMIT=120` trên backend thử tải để phát token cho 60 tài khoản trước cửa sổ đo. Runner tự nạp fixture, dùng địa chỉ API loopback và DSN của đúng database backend đang dùng. Thêm `--java-pid <PID>` để ghi CPU/RSS. Mỗi lượt cần thư mục output mới và database thử tải mới.

```powershell
python -m pip install locust==2.47.0 'psycopg[binary]' bcrypt psutil tzdata
$env:BUSBOOKING_BENCH_DSN = 'host=127.0.0.1 port=5432 dbname=busbooking_bench user=busbooking password=local_test_only'
python load-tests/scripts/expanded_benchmark.py --host http://127.0.0.1:8085 --output target/load-expanded-01 --users 20 40 60 --warmup 20 --duration 60 --spawn-rate 10
```

[Cấu hình backend và Mailpit](../../../docs/06-running-guide.md) · [Chi tiết script tải tăng](../../scripts/load_testing.md#tải-tăng-với-nhiều-hành-vi)

### Xuất lại biểu đồ PNG

Cài `matplotlib` rồi chạy `python load-tests/scripts/plot_phase2_performance.py --help`. Mỗi đối số `--replay 'Nhãn=thư_mục'` đọc hai tệp `baseline_summary.csv` và `booking_summary.csv`. `--expanded` đọc `summary.csv` của bài tải tăng. `--output` chỉ định thư mục chứa PNG. [Script vẽ biểu đồ](../../scripts/plot_phase2_performance.py)
