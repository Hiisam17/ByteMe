# ByteMe — Hệ thống đặt món cho nhà hàng

ByteMe là phần máy chủ cho một nhà hàng phục vụ ăn tại chỗ và giao hàng. Hệ thống quản lý thực đơn, giỏ hàng, đơn hàng và tồn kho.

## Bài toán và luồng đặt món

1. **Khách hàng** xem thực đơn, đăng nhập, thêm món vào giỏ và chọn ăn tại chỗ hoặc giao hàng.
2. **Khi khách đặt đơn**, hệ thống kiểm tra số lượng còn lại, trừ tồn kho, lưu tên và đơn giá từng món tại thời điểm mua, rồi làm rỗng giỏ. Các thay đổi này được lưu trong cùng một giao dịch.
3. **Nhân viên** xác nhận đơn và cập nhật tiến độ chế biến, giao hàng hoặc hoàn thành. Khách có thể xem đơn của mình và hủy khi đơn còn chờ xác nhận. Khi đơn được hủy hợp lệ, hệ thống hoàn lại tồn kho.
4. **Quản lý nhà hàng** thêm món, cập nhật giá và tồn kho hoặc ngừng bán món.

## Công nghệ và kiến trúc

ByteMe dùng kiến trúc nguyên khối phân tầng. Tầng API nhận yêu cầu, tầng nghiệp vụ áp dụng quy tắc đặt món, còn tầng truy cập dữ liệu đọc và ghi MySQL. Cả ba tầng chạy trong cùng một ứng dụng.

- **Java 21 và Spring Boot 3.5** xây dựng API REST. **Spring Data JPA và MySQL 8.4** quản lý dữ liệu.
- **Spring Security** kiểm tra quyền theo vai trò. Mật khẩu được băm bằng BCrypt và người dùng nhận token JWT khi đăng nhập.
- **Docker Compose** dùng để chạy ứng dụng và cơ sở dữ liệu. **Swagger UI** hỗ trợ dùng thử API, **Testcontainers** chạy kiểm thử với MySQL và **k6** tạo tải.

## Phase 1 — Kiểm tải và xác định vấn đề

Nhóm chạy tải hỗn hợp và tải đặt đơn trên Kaggle CPU. Bài xem danh sách đơn chạy riêng trên máy cục bộ với bộ dữ liệu 1.000 đơn. Số liệu Phase 1 dưới đây là phần trước cải tiến của các cặp đo dùng để so sánh với Phase 2.

**p95** và **p99** là các mốc thời gian mà lần lượt 95% và 99% yêu cầu đã nhận phản hồi.

| Kịch bản | Cách tạo tải | Kết quả Phase 1 |
| --- | --- | --- |
| **Tăng tải hỗn hợp** | Trong 3 phút, tăng dần tới 500 người dùng ảo rồi giảm về 0. Mỗi người lặp lại xem món, tìm món, xem giỏ và đăng nhập. | p95 **7,93 giây**, với 0% lỗi HTTP. Người dùng phải chờ lâu dù yêu cầu vẫn thành công. |
| **Giữ tải theo từng bậc** | Dùng cùng luồng trên. Giữ mỗi mức 5, 10, 20, 50, 100 và 200 người dùng ảo trong 2 phút. | Từ bậc 10 lên bậc 20, p95 tăng từ **269,29 lên 583,34 ms**, còn hệ thống xử lý khoảng **114–116 yêu cầu thành công/giây**. |
| **Đặt và hủy đơn đồng thời** | 20 người dùng ảo trong 2 phút. Mỗi lượt thêm món, đặt đơn rồi hủy nếu đặt thành công. So hai trường hợp, mỗi khách một món riêng và mọi khách dùng chung một món. | Kho khớp khi khách dùng món riêng. Khi đặt cùng một món, kho **thiếu 458 suất** sau khi đã tính các đơn chưa hủy. |
| **Xem danh sách đơn** | 50 người dùng ảo với quyền nhân viên xem trang đầu trong 2 phút, luân phiên lấy 20 và 100 đơn. | Trang 100 đơn dùng **102 truy vấn đọc**, p95 **245,14 ms**. Hệ thống truy vấn chi tiết món riêng cho từng đơn. |

Khi đo riêng luồng đăng nhập ở Phase 1, bước kiểm mật khẩu bằng BCrypt xuất hiện trong **99,66% mẫu thực thi Java** có xử lý đăng nhập. Đây là phần chiếm phần lớn CPU trong luồng đăng nhập và được theo dõi khi đo lại tải hỗn hợp.

## Phase 2 — Thay đổi đã thực hiện

| Vấn đề | Cải tiến |
| --- | --- |
| Khi nhiều khách cùng đặt một món, các giao dịch có thể tính từ cùng số tồn cũ. | **Khóa bản ghi trong MySQL** trước khi đọc để cập nhật giỏ, đơn hoặc kho. Các giao dịch tranh cùng một món lần lượt đọc và cập nhật số tồn. |
| API xem danh sách đơn gọi MySQL thêm một lần cho chi tiết của mỗi đơn. | **Nạp dữ liệu theo lô (Batch Fetching)** cho `GET /api/orders`. Hệ thống lấy trang đơn, lấy toàn bộ dòng món của trang bằng một truy vấn, rồi đếm tổng số đơn. |
| Quy tắc chuyển trạng thái đơn nằm cùng mã xử lý cập nhật và hoàn kho. | **Dùng State dạng bảng** để gom quy tắc chuyển trạng thái vào một bảng có thể kiểm thử riêng. |
| Các lượt xem và tìm món lặp lại đọc cùng thông tin thực đơn. | **Cache-Aside** lưu thông tin món trong bộ nhớ với thời hạn một phút. Khi cache có dữ liệu, hệ thống vẫn đọc tồn kho mới từ MySQL theo lô. Thêm, sửa hoặc ngừng bán món sẽ xóa cache của tiến trình sau khi giao dịch hoàn tất thành công. |

### Kết quả kiểm tải Phase 2

Bảng gồm các kịch bản đo lại từ Phase 1 và hai lượt đo thêm với Cache-Aside. Bài giữ tải lấy số liệu trong 75 giây ổn định ở mỗi bậc. Ở hai bài đặt và hủy đơn, p95 và p99 tính trên các lượt đặt thành công, còn tỷ lệ lỗi tính trên toàn bộ yêu cầu của bài.

| Kịch bản | Người dùng ảo | p95 | p99 | Lỗi HTTP | Kết quả chính |
| --- | ---: | ---: | ---: | ---: | --- |
| Tăng tải hỗn hợp trong 3 phút | Đỉnh 500 | 7,96 giây | 9,50 giây | 0% | 110,76 yêu cầu thành công/giây |
| Giữ tải theo bậc | 5 | 123,41 ms | 139,54 ms | 0% | 87,95 yêu cầu thành công/giây |
| Giữ tải theo bậc | 10 | 265,52 ms | 307,31 ms | 0% | 115,40 yêu cầu thành công/giây |
| Giữ tải theo bậc | 20 | 581,18 ms | 624,11 ms | 0% | 116,12 yêu cầu thành công/giây |
| Giữ tải theo bậc | 50 | 1.539,23 ms | 1.601,56 ms | 0% | 116,31 yêu cầu thành công/giây |
| Giữ tải theo bậc | 100 | 3.101,78 ms | 3.230,78 ms | 0% | 115,53 yêu cầu thành công/giây |
| Giữ tải theo bậc | 200 | 6.098,12 ms | 6.397,50 ms | 0% | 115,31 yêu cầu thành công/giây |
| Đặt và hủy đơn, mỗi khách một món riêng | 20 | 42,75 ms | 56,24 ms | 0% | 109,62 lượt đặt thành công/giây. Tồn kho khớp. |
| Đặt và hủy đơn, mọi khách cùng một món | 20 | 164,19 ms | 185,40 ms | 0% | 50,70 lượt đặt thành công/giây. Tồn kho khớp. |
| Xem danh sách đơn, trang 20 đơn | 50 | 17,57 ms | 21,80 ms | 0% | 3 truy vấn đọc/trang |
| Xem danh sách đơn, trang 100 đơn | 50 | 19,75 ms | 24,48 ms | 0% | 3 truy vấn đọc/trang |
| Giữ tải hỗn hợp theo bài gốc, có cache (cục bộ) | 50 | 940,84 ms | 1.259,69 ms | 0% | 221,15 yêu cầu thành công/giây |
| Giữ tải theo phiên mua hàng, có cache (cục bộ) | 50 | 14,32 ms | 99,11 ms | 0% | 1.200,17 yêu cầu thành công/giây |

Trong bài giữ tải trên Kaggle, từ bậc 10 đến bậc 200, hệ thống vẫn xử lý khoảng 115–116 yêu cầu thành công mỗi giây, trong khi thời gian phản hồi tăng theo mức tải.

Hai dòng cuối dùng cùng dữ liệu trên Windows với Intel Core i7-12700H, **4 lõi dành cho Java**, Java 22 và MySQL 8.4.13. Bài gốc đăng nhập trong mỗi vòng xem món, tìm món và xem giỏ. Bài theo phiên dùng JWT vừa nhận cho 15 vòng trước khi đăng nhập lại. Các lượt đăng nhập trong cửa sổ đo đều được tính.

## Kết quả trước và sau cải tiến

Mỗi kịch bản có một cặp đo trước và sau trên cùng môi trường. Bốn kịch bản tải hỗn hợp và đặt đơn chạy trong cùng một phiên Kaggle CPU. Bài xem danh sách đơn dùng cùng máy cục bộ và cùng bộ dữ liệu cho hai bản.

| Chỉ số | Phase 1 | Phase 2 |
| --- | ---: | ---: |
| Tăng tải hỗn hợp đến đỉnh 500 người dùng ảo, p95 trong cả lượt đo | 7,93 giây | 7,96 giây |
| Giữ tải ở bậc 20 người dùng ảo, p95 | 583,34 ms | 581,18 ms |
| Giữ tải ở bậc 50 người dùng ảo, p95 | 1.548,03 ms | 1.539,23 ms |
| Đặt món riêng, lượt đặt thành công mỗi giây | 110,40 | 109,62 |
| Đặt cùng một món, sai lệch tồn kho | Thiếu 458 suất | **0 suất** |
| Đặt cùng một món, số phản hồi xung đột | 6.458 | **0** |
| Đặt cùng một món, lượt đặt thành công mỗi giây | 31,89 | **50,70** |
| Đặt cùng một món, p95 của lượt đặt thành công | 84,70 ms | 164,19 ms |
| Xem trang 100 đơn, số truy vấn đọc | 102 | **3** |
| Xem trang 100 đơn, p95 | 245,14 ms | **19,75 ms** |

- **Xem danh sách đơn.** Trang 20 và 100 đơn đều dùng 3 truy vấn đọc (`SELECT`). p95 trang 100 đơn giảm khoảng **92%**.
- **Đặt cùng một món** giữ đúng tồn kho và xử lý thêm **59% lượt đặt thành công mỗi giây**. Các giao dịch tranh cùng một món có thể phải chờ khóa tồn. p95 của những lượt đặt thành công tăng từ 84,70 lên 164,19 ms. Tổng số yêu cầu HTTP thành công mỗi giây của cả luồng giảm **18%**. Chỉ số đó tính cả những yêu cầu dọn giỏ được gửi thêm ở Phase 1 sau khi đặt thất bại.
- **Tải hỗn hợp.** p95 toàn bài gần như giữ nguyên giữa hai phase ở các bậc 20 và 50 người dùng ảo.

[Kịch bản và cách chạy kiểm thử tải](kaggle/script/README.md) · [Lượt đo đối chứng trên Kaggle](https://www.kaggle.com/code/khanhtoanle/byteme-t10-19a6291-paired) · [Số liệu đo chi tiết và điều kiện đối chứng](https://github.com/Hiisam17/ByteMe/blob/09f96bd337dea477c41302acf3e2ddc340281d01/docs/BENCHMARK_REPORT.md)

Ở **bậc 50 trên 4 lõi**, nhóm đối chiếu bản Phase 2 gốc với bản có Cache-Aside. Mỗi cấu hình có một lượt đo.

| Kịch bản và chỉ số | Phase 2 gốc | Phase 2 có Cache-Aside |
| --- | ---: | ---: |
| Bài gốc, p95 xem món | 23,93 ms | 23,12 ms |
| Bài gốc, p95 tìm món | 14,71 ms | 11,87 ms |
| Bài gốc, p95 toàn bài | 876,50 ms | 940,84 ms |
| Bài gốc, p99 toàn bài | 1.062,13 ms | 1.259,69 ms |
| Bài gốc, lỗi HTTP | 0% | 0% |
| Bài theo phiên, p95 xem món | 9,27 ms | 11,21 ms |
| Bài theo phiên, p95 tìm món | 9,24 ms | 10,97 ms |
| Bài theo phiên, p95 toàn bài | 11,41 ms | 14,32 ms |
| Bài theo phiên, p99 toàn bài | 102,00 ms | 99,11 ms |
| Bài theo phiên, lỗi HTTP | 0% | 0% |

- **Tác động của Cache-Aside.** Trong bài gốc, p95 tìm món giảm **19%** (2,84 ms) và p95 xem món giảm **3%** (0,81 ms). Trong bài theo phiên, p95 của cả hai API thực đơn đều tăng. p95 toàn bài tăng ở cả hai lượt có cache.
- **Tác động của việc dùng lại JWT.** Đăng nhập chiếm khoảng **2,2%** yêu cầu ở bài theo phiên so với **25%** ở bài gốc. Ngay trên bản Phase 2 gốc, p95 toàn bài theo phiên là **11,41 ms**. Riêng đăng nhập có p95 khoảng **196–200 ms** trong hai lượt theo phiên.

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
