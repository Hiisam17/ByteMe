# ByteMe — Hệ thống đặt món cho nhà hàng

ByteMe là phần máy chủ cho một nhà hàng phục vụ ăn tại chỗ và giao hàng. Hệ thống quản lý thực đơn, giỏ hàng, đơn hàng và tồn kho.

## Bài toán và luồng đặt món

1. **Khách hàng** xem thực đơn, đăng nhập, thêm món vào giỏ và chọn ăn tại chỗ hoặc giao hàng.
2. **Khi khách đặt đơn**, hệ thống kiểm tra số lượng còn lại, trừ tồn kho, lưu tên và đơn giá từng món tại thời điểm mua, rồi làm rỗng giỏ. Các thay đổi này được lưu trong cùng một giao dịch.
3. **Nhân viên** xác nhận đơn và cập nhật tiến độ chế biến, giao hàng hoặc hoàn thành. Khách có thể xem đơn của mình và hủy khi đơn còn chờ xác nhận. Khi đơn được hủy hợp lệ, hệ thống hoàn lại tồn kho.
4. **Quản lý nhà hàng** thêm món, cập nhật giá và tồn kho hoặc ngừng bán món.

## Công nghệ và kiến trúc

ByteMe dùng kiến trúc nguyên khối phân tầng. Yêu cầu đi từ API qua Service rồi đến Repository để đọc và ghi MySQL. Kiểm thử ArchUnit kiểm tra các ranh giới giữa ba tầng. [Kiểm thử kiến trúc](src/test/java/org/example/ArchitectureTest.java)

- **Java 21 và Spring Boot 3.5** xây dựng API REST. **Spring Data JPA và MySQL 8.4** quản lý dữ liệu.
- **Spring Security** kiểm tra quyền theo vai trò. Mật khẩu được băm bằng BCrypt và người dùng nhận token JWT khi đăng nhập.
- **Docker Compose** dùng để chạy ứng dụng và cơ sở dữ liệu. **Swagger UI** hỗ trợ dùng thử API, **Testcontainers** chạy kiểm thử với MySQL và **k6** tạo tải.

## Phase 1 — Kiểm tải và xác định vấn đề

**p95** và **p99** là các mốc thời gian mà lần lượt 95% và 99% yêu cầu đã nhận phản hồi.

| Kịch bản | Cách tạo tải | Kết quả Phase 1 |
| --- | --- | --- |
| **Tăng tải hỗn hợp** | Trong 3 phút, tăng dần tới 500 người dùng ảo rồi giảm về 0. Mỗi người lặp lại xem món, tìm món, xem giỏ và đăng nhập. | p95 **7,93 giây**, với 0% lỗi HTTP. Người dùng phải chờ lâu dù yêu cầu vẫn thành công. |
| **Giữ tải theo từng bậc** | Dùng cùng luồng trên. Giữ mỗi mức 5, 10, 20, 50, 100 và 200 người dùng ảo trong 2 phút. | Từ bậc 10 lên bậc 20, p95 tăng từ **269,29 lên 583,34 ms**, còn hệ thống xử lý khoảng **114–116 yêu cầu thành công/giây**. |
| **Đặt và hủy đơn đồng thời** | 20 người dùng ảo trong 2 phút. Mỗi lượt thêm món, đặt đơn rồi hủy nếu đặt thành công. So hai trường hợp, mỗi khách một món riêng và mọi khách dùng chung một món. | Kho khớp khi khách dùng món riêng. Khi đặt cùng một món, kho **thiếu 458 suất** sau khi đã tính các đơn chưa hủy. |
| **Xem danh sách đơn** | 50 người dùng ảo với quyền nhân viên xem trang đầu trong 2 phút, luân phiên lấy 20 và 100 đơn. Dữ liệu có 1.000 đơn, trong đó 500 đơn khớp bộ lọc. | Trang 100 đơn dùng **102 truy vấn đọc**, p95 **245,14 ms**. Hệ thống truy vấn chi tiết món riêng cho từng đơn. |

Trong lượt đo riêng API đăng nhập trên Windows ở Phase 1, BCrypt xuất hiện trong **24.913/24.998 mẫu thực thi Java có luồng đăng nhập (99,66%)** ghi bằng JFR. [Chi tiết phép đo đăng nhập](https://github.com/Hiisam17/ByteMe/blob/09f96bd337dea477c41302acf3e2ddc340281d01/docs/BENCHMARK_REPORT.md#2-vấn-đề-và-hướng-cải-tiến)

## Phase 2 — Thay đổi đã thực hiện

| Vấn đề | Cải tiến |
| --- | --- |
| Khi nhiều khách cùng đặt một món, các giao dịch có thể tính từ cùng số tồn cũ. | **Khóa bản ghi trong MySQL** trước khi đọc để cập nhật giỏ, đơn hoặc kho. Các giao dịch tranh cùng một món lần lượt đọc và cập nhật số tồn. |
| API xem danh sách đơn gọi MySQL thêm một lần cho chi tiết của mỗi đơn. | **Nạp dữ liệu theo lô (Batch Fetching)** cho `GET /api/orders`. Hệ thống lấy trang đơn, lấy toàn bộ dòng món của trang bằng một truy vấn, rồi đếm tổng số đơn. |
| Quy tắc chuyển trạng thái đơn nằm cùng mã xử lý cập nhật và hoàn kho. | **Dùng State dạng bảng** để gom quy tắc theo vai trò, loại đơn và trạng thái. |
| Các lượt xem và tìm món lặp lại đọc cùng thông tin thực đơn. | **Cache-Aside** lưu thông tin món trong bộ nhớ với thời hạn một phút. Khi cache có dữ liệu, hệ thống vẫn đọc tồn kho mới từ MySQL theo lô. Thêm, sửa hoặc ngừng bán món sẽ xóa cache của tiến trình sau khi giao dịch hoàn tất thành công. |

### Kết quả kiểm tải Phase 2

Bảng dùng bản Kaggle `19a6291` cho tải hỗn hợp và đặt/hủy đơn, bản Batch Fetching cho danh sách đơn, và bản Cache-Aside cho hai dòng cuối. Số yêu cầu tính trong cửa sổ đo sau bước đăng nhập chuẩn bị và làm nóng. Bài giữ tải lấy 75 giây ổn định ở mỗi bậc.

p95 và p99 tính trên tổng yêu cầu ở cột lỗi HTTP. Riêng hai bài đặt và hủy, mẫu độ trễ chỉ gồm **13.379 lượt đặt thành công** khi đặt món riêng và **6.195 lượt** khi đặt cùng món.

| Kịch bản | Người dùng ảo | p95 | p99 | Lỗi HTTP / tổng | Số đo bổ sung |
| --- | ---: | ---: | ---: | ---: | --- |
| Tăng tải hỗn hợp trong 3 phút | Đỉnh 500 | 7,96 giây | 9,50 giây | 0 / 19.956 | 110,76 yêu cầu thành công/giây |
| Giữ tải theo bậc | 5 | 123,41 ms | 139,54 ms | 0 / 6.596 | 87,95 yêu cầu thành công/giây |
| Giữ tải theo bậc | 10 | 265,52 ms | 307,31 ms | 0 / 8.655 | 115,40 yêu cầu thành công/giây |
| Giữ tải theo bậc | 20 | 581,18 ms | 624,11 ms | 0 / 8.709 | 116,12 yêu cầu thành công/giây |
| Giữ tải theo bậc | 50 | 1.539,23 ms | 1.601,56 ms | 0 / 8.723 | 116,31 yêu cầu thành công/giây |
| Giữ tải theo bậc | 100 | 3.101,78 ms | 3.230,78 ms | 0 / 8.665 | 115,53 yêu cầu thành công/giây |
| Giữ tải theo bậc | 200 | 6.098,12 ms | 6.397,50 ms | 0 / 8.648 | 115,31 yêu cầu thành công/giây |
| Đặt và hủy đơn, mỗi khách một món riêng | 20 | 42,75 ms | 56,24 ms | 0 / 40.137 | 109,62 lượt đặt thành công/giây |
| Đặt và hủy đơn, mọi khách cùng một món | 20 | 164,19 ms | 185,40 ms | 0 / 18.585 | 50,70 lượt đặt thành công/giây |
| Xem danh sách đơn, trang 20 đơn | 50 | 17,57 ms | 21,80 ms | 0 / 26.140 | 3 truy vấn đọc/trang |
| Xem danh sách đơn, trang 100 đơn | 50 | 19,75 ms | 24,48 ms | 0 / 26.140 | 3 truy vấn đọc/trang |
| Bài gốc, có Cache-Aside | 50 | 940,84 ms | 1.259,69 ms | 0 / 16.586 | 221,15 yêu cầu thành công/giây |
| Bài theo phiên, có Cache-Aside | 50 | 14,32 ms | 99,11 ms | 0 / 90.013 | 1.200,17 yêu cầu thành công/giây |

Trong bài giữ tải trên Kaggle, từ bậc 10 đến 200, hệ thống xử lý khoảng **115–116 yêu cầu thành công/giây** dù thời gian phản hồi tăng. Ở bậc 20, p95 đăng nhập khoảng **621 ms**, so với **24–31 ms** ở ba API xem món, tìm món và xem giỏ. Java dùng khoảng **3,8 trên 4 vCPU** trong đoạn tải ổn định của bậc này.

## Kết quả trước và sau cải tiến

**Đối chứng trên Kaggle.** Số trong ngoặc ở các dòng p95 tải hỗn hợp là số yêu cầu dùng để tính p95. Các chỉ số theo giây dùng thời lượng thực ghi bởi k6.

| Chỉ số | Phase 1 `510f641` | Phase 2 `19a6291` |
| --- | ---: | ---: |
| Tăng tải hỗn hợp đến đỉnh 500 người dùng ảo, p95 cả lượt | 7,93 giây (19.924) | 7,96 giây (19.956) |
| Giữ tải ở bậc 20 người dùng ảo, p95 | 583,34 ms (8.680) | 581,18 ms (8.709) |
| Giữ tải ở bậc 50 người dùng ảo, p95 | 1.548,03 ms (8.609) | 1.539,23 ms (8.723) |
| Đặt món riêng, đặt thành công / tổng lượt đặt | 13.481 / 13.481 | 13.379 / 13.379 |
| Đặt món riêng, lượt đặt thành công mỗi giây | 110,40 | 109,62 |
| Đặt cùng một món, tồn kho thực tế / kỳ vọng cuối bài | 3.903 / 4.361 suất | 5.000 / 5.000 suất |
| Đặt cùng một món, phản hồi xung đột / tổng HTTP | 6.458 / 29.103 (22,19%) | 0 / 18.585 (0%) |
| Đặt cùng một món, đặt thành công / tổng lượt đặt | 3.894 / 9.695 (40,17%) | 6.195 / 6.195 (100%) |
| Đặt cùng một món, lượt đặt thành công mỗi giây | 31,89 | **50,70** |
| Đặt cùng một món, p95 của lượt đặt thành công | 84,70 ms | 164,19 ms |

- **Tồn kho khi đặt cùng món.** Cả hai lượt bắt đầu với 5.000 suất. Phase 1 còn 639 suất thuộc các đơn chưa hủy, nên kho phải còn 4.361 suất. Thực tế còn 3.903, thiếu **458 suất**. Phase 2 còn đúng **5.000 suất** sau khi hủy hết các đơn trong lượt đo.
- **Số lượt đặt và thời gian chờ.** Phase 2 xử lý thêm **59% lượt đặt thành công mỗi giây**. p95 của các lượt đặt thành công tăng từ **84,70 lên 164,19 ms** khi tranh chấp khóa. Tính cả luồng, số yêu cầu HTTP thành công mỗi giây giảm từ **185,44 xuống 152,10**. Con số Phase 1 bao gồm **5.801 yêu cầu dọn giỏ** sau khi đặt thất bại.
- **Tải hỗn hợp.** p95 gần như giữ nguyên giữa hai phase ở bậc 20 và 50. Kịch bản gọi xem món, tìm món, xem giỏ và đăng nhập. Hiệu năng xem danh sách đơn được đo riêng bằng bài dưới đây.

[Số liệu đối chứng Kaggle](https://github.com/Hiisam17/ByteMe/blob/09f96bd337dea477c41302acf3e2ddc340281d01/docs/BENCHMARK_REPORT.md#5-đối-chứng-t10-trên-kaggle-cpu) · [Kịch bản và cách chạy](kaggle/script/README.md)

**Batch Fetching trên máy cục bộ.** Số truy vấn được đếm trên từng yêu cầu riêng bằng MySQL Performance Schema. p95 lấy từ lượt k6 với 50 người dùng ảo, theo số yêu cầu của từng cỡ trang. Cả 18 phản hồi đối chiếu khớp về nội dung, thứ tự, bộ lọc và phân trang.

| Số đơn mỗi trang | Truy vấn đọc, trước → sau | p95, trước → sau | Mẫu p95, trước → sau |
| ---: | ---: | ---: | ---: |
| 20 | 22 → 3 | 72,54 → 17,57 ms | 13.479 → 26.140 |
| 100 | 102 → 3 | 245,14 → 19,75 ms | 13.483 → 26.140 |

p95 của trang 100 đơn giảm khoảng **92%**. [Số liệu và cách đo Batch Fetching](https://github.com/Hiisam17/ByteMe/blob/09f96bd337dea477c41302acf3e2ddc340281d01/docs/BENCHMARK_REPORT.md#4-kết-quả-b1-sau-batch-fetching)

**Cache-Aside trên máy cục bộ.** Cả hai kịch bản chạy ở **50 người dùng ảo trên 4 lõi**. Bài gốc gọi đăng nhập mỗi vòng xem món, tìm món và xem giỏ. Bài theo phiên đăng nhập một lần rồi dùng lại JWT trong 15 vòng. Số trong ngoặc là mẫu p95 của riêng từng API. p95 và p99 toàn bài dùng tổng ở dòng lỗi HTTP.

| Kịch bản và chỉ số | `19a6291` | `09f96bd` kèm Cache-Aside |
| --- | ---: | ---: |
| Bài gốc, p95 xem món | 23,93 ms (4.293) | 23,12 ms (4.147) |
| Bài gốc, p95 tìm món | 14,71 ms (4.294) | 11,87 ms (4.147) |
| Bài gốc, p95 toàn bài | 876,50 ms | 940,84 ms |
| Bài gốc, p99 toàn bài | 1.062,13 ms | 1.259,69 ms |
| Bài gốc, lỗi HTTP / tổng | 0 / 17.172 | 0 / 16.586 |
| Bài theo phiên, p95 xem món | 9,27 ms (29.719) | 11,21 ms (29.352) |
| Bài theo phiên, p95 tìm món | 9,24 ms (29.723) | 10,97 ms (29.348) |
| Bài theo phiên, p95 toàn bài | 11,41 ms | 14,32 ms |
| Bài theo phiên, p99 toàn bài | 102,00 ms | 99,11 ms |
| Bài theo phiên, lỗi HTTP / tổng | 0 / 91.151 | 0 / 90.013 |

- **Cache-Aside.** Trong bài gốc, p95 tìm món giảm **2,84 ms (19%)** và p95 xem món giảm **0,81 ms (3%)**. Trong bài theo phiên, p95 của hai API thực đơn đều tăng. p95 toàn bài tăng ở cả hai lượt có cache.
- **Tần suất đăng nhập.** Trên cùng bản `19a6291`, bài theo phiên giảm tỷ trọng đăng nhập từ **25% xuống 2,2%**, và số lượt đăng nhập thành công từ **57,23 xuống 26,45 lượt/giây**. p95 toàn bài giảm từ **876,50 xuống 11,41 ms** khi đổi kịch bản trên bản này.

[Số liệu và cấu hình từng lượt](kaggle/results/phase2-menu-cache/local-comparison.json) · [Cách chạy bài theo phiên](kaggle/script/README.md#đo-tải-theo-phiên-mua-hàng)

## Chạy thử và đọc thêm

Sau khi khởi chạy, mở [Swagger UI](http://localhost:8080/swagger-ui/index.html) để dùng thử API.

<details>
<summary>Khởi chạy bằng Docker Compose</summary>

Cần Docker Compose và Python 3. Chạy lệnh từ thư mục gốc của repo.

**Windows PowerShell**

~~~powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install cryptography==50.0.2
.\.venv\Scripts\python.exe scripts/generate-keys.py
.\.venv\Scripts\python.exe scripts/prepare-docker-keys.py
~~~

**Linux hoặc macOS**

~~~sh
python3 -m venv .venv
.venv/bin/python -m pip install cryptography==50.0.2
.venv/bin/python scripts/generate-keys.py
.venv/bin/python scripts/prepare-docker-keys.py
~~~

Khởi chạy hệ thống và nạp dữ liệu mẫu một lần vào cơ sở dữ liệu mới.

~~~sh
docker compose up --build -d
docker compose exec mysql sh -c 'mysql -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE" < /opt/byteme/seed.sql'
~~~

Tài khoản mẫu gồm khách hàng `an.customer@byteme.example`, nhân viên `huong.employee@byteme.example` và quản lý `admin@byteme.example`. Mật khẩu chung là `ByteMeDemo!2026`.

</details>

[Sơ đồ kiến trúc và luồng giao dịch](docs/architecture-single-restaurant.md) · [Đặc tả API](src/main/resources/static/openapi.yaml) · [Thiết kế cơ sở dữ liệu](docs/database-design.md) · [Phương pháp kiểm tải và đánh giá](docs/phase2/BASELINE_AND_EVALUATION.md)
