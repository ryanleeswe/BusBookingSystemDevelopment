# Báo cáo đo hiệu năng PostgreSQL cho phân trang chuyến xe

**Ngày thực hiện:** 06-12-2026
**Nhánh:** mit29
**Phạm vi:** đo truy vấn nội dung trang và truy vấn count của GET /api/trips; so sánh plan trước/sau index; kiểm tra Flyway, API và test liên quan.

## 1. Kết quả cần xác minh

- Xác định PostgreSQL thực hiện truy vấn trang và count như thế nào khi tìm chuyến theo điểm đi/đến, có và không có ngày khởi hành.
- Đo Execution Time, số dòng và Buffers bằng EXPLAIN (ANALYZE, BUFFERS) trên cùng database và cùng dữ liệu trước/sau index.
- Chỉ thêm index nếu plan cho thấy lợi ích đủ rõ; không sửa migration đã có V14/V16.
- Xác minh kết quả API và các test liên quan đến phân trang.

## 2. Môi trường và dữ liệu

| Hạng mục | Giá trị |
|---|---|
| Database | PostgreSQL 16.16, chạy trong Docker Desktop trên Windows |
| Database dùng để đo | busbooking_test, cổng 127.0.0.1:55433 |
| Schema trước index trong benchmark nhánh mit29 | Flyway V16; chưa có index tăng tốc trips.route_id |
| Schema sau index trong benchmark nhánh mit29 | Flyway V17; có idx_trips_route_id. Khi tích hợp vào main, migration index được đánh số V21 vì main đã có V17–V20 |
| Dữ liệu | 100.000 chuyến, 900 tuyến, 100 xe, 10 nhà xe; sinh tổng hợp, không có dữ liệu cá nhân thật |
| Fixture | [pagination_benchmark_seed.sql](../load-tests/sql/pagination_benchmark_seed.sql) |

Database benchmark được tạo mới. Ứng dụng áp dụng migrations Flyway lên V16 trước khi nạp fixture; sau đó ứng dụng khởi động lại để Flyway áp dụng index V17 trên nhánh mit29. Các kết quả trước/sau dùng cùng database, cùng fixture, cùng bộ lọc và page size. Trong lịch sử main, V17–V20 đã được dùng cho booking, outbox, audit và auth rate limit; migration index tương ứng là V21.

## 3. Truy vấn và bind values thực tế

SQL được lấy từ Hibernate khi gọi API; các bind values được bật log và ghi nhận. Truy vấn nội dung trang fetch trips, routes, hai locations, vehicles, bus_operators, sắp xếp ổn định theo departure_time, id, rồi lấy tối đa 20 dòng. Câu lệnh do Hibernate sinh có dạng:

~~~sql
SELECT ...
FROM trips t
JOIN routes r ON r.id = t.route_id
JOIN locations origin ON origin.id = r.origin_id
JOIN locations destination ON destination.id = r.destination_id
JOIN vehicles v ON v.id = t.vehicle_id
JOIN bus_operators operator ON operator.id = v.operator_id
WHERE (:skipOrigin = true OR origin.id = :originId)
  AND (:skipDestination = true OR destination.id = :destinationId)
  AND (:skipDate = true OR (t.departure_time >= :start AND t.departure_time < :end))
ORDER BY t.departure_time, t.id
FETCH FIRST :size ROWS ONLY;
~~~

Truy vấn count thực tế do Hibernate sinh chỉ nối trips với routes, dùng cùng bộ lọc:

~~~sql
SELECT count(t.id)
FROM trips t
JOIN routes r ON r.id = t.route_id
WHERE (:skipOrigin = true OR r.origin_id = :originId)
  AND (:skipDestination = true OR r.destination_id = :destinationId)
  AND (:skipDate = true OR (t.departure_time >= :start AND t.departure_time < :end));
~~~

Workload chính dùng originId=181, destinationId=211, page=0, size=20. Thử nghiệm thứ hai dùng thêm departureDate=2026-03-27, tương ứng khoảng [2026-03-27 00:00:00, 2026-03-28 00:00:00). Trên fixture đo được, không lọc ngày khớp 112 chuyến; có lọc ngày khớp 2 chuyến.

## 4. EXPLAIN trước và sau index (V16/V17 trên nhánh mit29)

Thời gian là Execution Time của PostgreSQL, không bao gồm HTTP. shared hit là buffer đã có trong cache PostgreSQL; cả tám plan đều ghi shared read=0.

| Truy vấn | Trước index (V16): thời gian / shared hit | Sau index (V17 trên mit29): thời gian / shared hit | Dòng trips đọc theo plan |
|---|---:|---:|---|
| Nội dung trang, không lọc ngày | 12.661 ms / 1.252 | 0.530 ms / 21 | 100.000 dòng Seq Scan → 112 dòng Index Scan; trả trang 20 dòng |
| Count, không lọc ngày | 10.839 ms / 1.238 | 0.096 ms / 7 | 100.000 dòng Seq Scan → 112 dòng Index Scan; count là 112 |
| Nội dung trang, lọc ngày | 8.734 ms / 1.257 | 0.106 ms / 19 | 100.000 dòng Seq Scan → 112 dòng theo tuyến, loại 110 bởi ngày; trả 2 dòng |
| Count, lọc ngày | 7.371 ms / 1.241 | 0.029 ms / 7 | 100.000 dòng Seq Scan → 112 dòng theo tuyến, loại 110 bởi ngày; count là 2 |

### Trích plan trước index (V16 trên mit29)

~~~text
Seq Scan on trips
  actual rows=100000
  Buffers: shared hit=1235
Sort
  Sort Key: departure_time, id
  Sort Method: top-N heapsort
Execution Time: 12.661 ms       -- nội dung trang, không lọc ngày
Execution Time: 10.839 ms       -- count, không lọc ngày
~~~

Với workload có ngày, plan cũng quét toàn bảng; điều kiện thời gian loại 99.726 dòng trước khi join. Count riêng có Seq Scan on trips, actual rows=274 sau lọc ngày và Rows Removed by Filter=99726.

### Trích plan sau index (V17 trên mit29)

~~~text
Index Scan using idx_trips_route_id on trips
  Index Cond: (route_id = r.id)
  actual rows=112
  Buffers: shared hit=4
Sort
  Sort Key: departure_time, id
Execution Time: 0.530 ms         -- nội dung trang, không lọc ngày
Execution Time: 0.096 ms         -- count, không lọc ngày
~~~

Ở workload có ngày, index đơn tìm 112 chuyến theo tuyến rồi lọc thời gian, loại 110 và giữ 2. Sort vẫn xuất hiện do hình dạng join, nhưng chỉ sort 112 hoặc 2 dòng. So với V16, bốn phép đo sau V17 giảm thời gian thực thi lần lượt khoảng 95,8%, 99,1%, 98,8%, 99,6%. Đây là một lượt đo trên fixture sau khi cache đã nóng, không phải cam kết độ trễ production.

## 5. Lựa chọn index và migration

Unique index V14 `routes(origin_id, destination_id)` đã được planner dùng để tìm tuyến. Điểm tốn kém trước index nằm ở bước tìm chuyến: cả truy vấn trang lẫn truy vấn count đều Seq Scan toàn bảng `trips` (100.000 dòng). Vì vậy, ứng viên cần kiểm tra tiếp là index trên khóa nối `trips.route_id`.

| Phương án | Bằng chứng từ plan/workload | Quyết định |
|---|---|---|
| Index đơn `(route_id)` | Chuyển bước đọc `trips` từ Seq Scan 100.000 dòng sang Index Scan tìm 112 chuyến theo tuyến. Cải thiện rõ thời gian và buffer cho cả truy vấn trang lẫn count, có và không lọc ngày. | **Chọn**: lợi ích rõ với workload đo được và chỉ thêm một index hẹp. |
| Index ghép `(route_id, departure_time, id)` | Có thể đưa khoảng thời gian vào Index Cond và dùng Index Only Scan cho count có ngày. Tuy nhiên, ở thời gian dưới một mili giây, chênh lệch dao động giữa các lượt đo và không cho thấy lợi ích ổn định so với index đơn. | **Không chọn**: index rộng hơn nhưng chưa chứng minh được lợi ích bổ sung ổn định. |

Do đó, chọn ít index nhất có tác dụng rõ ràng là tạo duy nhất index đơn `trips(route_id)`:

~~~sql
CREATE INDEX idx_trips_route_id ON trips (route_id);
~~~

DDL ban đầu được đo trên nhánh mit29 trong V17. Khi nhập vào main, DDL được đặt trong migration mới [V21](../src/main/resources/db/migration/V21__index_trips_route_for_search.sql), vì V17–V20 đã được dùng. V14 và V16 không bị thay đổi. Log Flyway benchmark xác nhận đã validate 17 migration và áp dụng index; truy vấn pg_indexes xác nhận idx_trips_route_id tồn tại trên trips.

## 6. Kiểm thử và xác minh API

Sau khi áp dụng index (V17 trên mit29; V21 trên main):

- GET /api/trips?originId=181&destinationId=211&page=0&size=20 trả HTTP 200, X-Total-Elements: 112, X-Total-Pages: 6, trang đầu, 20 phần tử.
- Cùng yêu cầu với departureDate=2026-03-27 trả HTTP 200, X-Total-Elements: 2, X-Total-Pages: 1, trang đầu và trang cuối.
- Test command:

  ~~~powershell
  .\mvnw.cmd '-Dtest=TripServiceTest,AdminTripServiceTest,TripRepositoryAdapterTest' test
  ~~~

- Kết quả: 24 tests run, 0 failures, 0 errors, 0 skipped; BUILD SUCCESS.
- Kiểm tra mã nguồn: không có import Spring Page/Pageable trong business. Business trao đổi bằng PageQuery và PageResult; adapter dữ liệu chuyển từ Spring Page sang PageResult.

## 7. Giới hạn và cách tái tạo

Fixture là dữ liệu tổng hợp có phân bố đều, không mô phỏng đầy đủ độ lệch của production. Đợt đo này tập trung vào tìm kiếm theo điểm đi/đến, trang đầu và count; chưa đo trang sâu, trạng thái quản trị, các bộ lọc kết hợp khác hoặc tải nhiều client đồng thời. Thời gian sub-millisecond đặc biệt nhạy với cache và tải máy; nên dùng thêm dữ liệu/phân bố production trước khi coi đây là dự báo production.

Để tái tạo số đo lịch sử, tạo PostgreSQL test sạch theo application-test.properties, khởi động nhánh mit29 ở profile test với JVM timezone UTC đến V16, nạp fixture ở mục 2, chụp plan baseline, rồi áp dụng index và chạy lại cùng workload. Trên main hiện tại, migration index là V21; chạy Flyway đến V20 trước khi chụp baseline. Truy vấn SQL, bind values, plan, migration, fixture và kết quả tests trong báo cáo này là các bằng chứng của lượt đo ngày 06-12-2026.
