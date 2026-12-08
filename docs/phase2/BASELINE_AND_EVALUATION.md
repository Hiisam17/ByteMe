# Baseline và phương pháp đánh giá Phase 2

## 1. Mốc so sánh

- **Lịch sử Phase 1.** Báo cáo ghi jar build từ `ed8be73`, Kaggle notebook `maal06/byteme` v3, dataset `maal06/byteme-server` v2, ngày 26/10/2026. Báo cáo và summary nằm trong Git, còn CSV thô và log server của lần chạy không có trong thư mục kết quả. Không tìm được `ed8be73` trong các ref đã clone. Chưa xác minh được nguồn jar/CSV từ các trang Kaggle đã nêu. [Báo cáo](../../kaggle/results/phase1-baseline/README.md), [Summary](../../kaggle/results/phase1-baseline/k6-summary.txt).
- **Baseline T01 trước cải tiến.** Commit `510f6415b6af535ceec77213f0b0c7d5082123f7` có JAR, schema và seed kèm SHA-256. T03 đã đo bốn profile của mốc này. T10 dùng lại đúng bộ baseline và chạy ghép cặp với ứng viên Phase 2. [Manifest T01](T01_BASELINE_MANIFEST.json), [Cách dựng lại và lấy artifact](../../kaggle/script/README.md#khôi-phục-bộ-tệp-t01-từ-repo).
- **Phase 2 ghép cặp.** Build từ commit ứng viên. Ghi commit, JAR, schema, seed, notebook/script và cấu hình. Chốt workload và điều kiện hợp lệ trước khi xem kết quả. Chỉ báo chênh lệch từ các lần chạy ghép cặp.

## 2. Cấu hình Kaggle CPU cố định

Cấu hình mục tiêu là **một Kaggle Notebook với Accelerator None, 4 vCPU và khoảng 30 GB RAM**, Internet ON để chuẩn bị phụ thuộc. Đây là thông số mục tiêu do tài liệu repo mô tả. Model CPU, quota và RAM thực, OS, các phiên bản patch dưới đây cần điền từ notebook khi cấp máy. Ưu tiên chạy cả hai bản trong cùng một phiên CPU, với các tiến trình chạy lần lượt. Nếu phiên hết hạn, cần dùng phiên mới cho cả cặp hoặc chứng minh fingerprint và điều kiện chạy khớp rồi ghi rõ hạn chế của so sánh liên phiên. [Hướng dẫn repo](../../kaggle/script/README.md), [Ảnh runtime CPU của Kaggle](https://github.com/kaggle/docker-python).

| Mục | Cấu hình mục tiêu | Manifest cần ghi |
| --- | --- | --- |
| CPU/RAM | CPU-only, 4 vCPU, khoảng 30 GB RAM theo hướng dẫn. Cùng các CPU khả dụng và quota cho mọi variant. | `lscpu`, `nproc`, model, logical CPU/affinity, cgroup `cpu.max` / `cpuset.cpus.effective` nếu có, `free -b`, `memory.max`. Ghi host/hypervisor và các giới hạn quan sát được. |
| OS và notebook | Một image Kaggle CPU, cùng filesystem/dataset mount và Python. | `/etc/os-release`, `uname -a`, Python, image/tag/digest nếu lộ, notebook version, thời gian bắt đầu và ID phiên nhìn thấy. |
| JVM/ứng dụng | JDK 21, Spring Boot 3.5.16 từ POM, `-Xms2g -Xmx6g`, Hikari max 50, Tomcat max 200, port 8080, JDBC UTC. Chạy jar trực tiếp như notebook. | Vendor/patch `java -version`, JVM flags, metadata build, app commit/config, HTTP compression/keep-alive, schema/seed. Quota login thử tải theo notebook (IP/email 1.000.000, cửa sổ 900 s) chỉ trong notebook riêng với fixture demo. |
| CSDL | Một MySQL 8.4 native trên cùng phiên, cùng storage path và cấu hình. Dùng distribution và patch cố định từ lần pilot. Notebook gốc cài `mysql-server` qua apt và báo cáo lịch sử chỉ ghi MySQL 8. | `SELECT VERSION()`, package/build, engine, `@@transaction_isolation`, `@@sql_mode`, time zone, charset/collation, max connections, buffer pool, lock wait timeout, Performance Schema. Lưu cấu hình đã loại thông tin nhạy cảm. |
| k6 | Một binary chạy trên Kaggle CPU cùng backend và DB, binary/version chọn ở pilot và tái sử dụng. | `k6 version`, checksum binary, script, flags, summary và sampling mode. |
| Docker | Không dùng trên notebook cho phép đo chính, theo cách chạy jar/MySQL/k6 trực tiếp. Docker Compose và Testcontainers dùng cho kiểm tra Linux containers trên máy phát triển. | Ghi rõ native mode. Nếu môi trường buộc đổi cách chạy, chạy lại cả cặp trên cùng layout. |
| Network | k6 → `http://localhost:8080`, MySQL cùng máy. Không có tunnel trong workload chính. | Base URL, proxy env/loopback, phần mềm nền. Nếu buộc dùng tunnel cho một phép đo riêng, giữ cùng route/proxy và lưu probe, mất kết nối/reconnect rồi đánh dấu hoặc loại cả cặp chịu ảnh hưởng. |
| Dataset A | `schema.sql` + `seed.sql` từ mốc HEAD. Hai bản SQL đang theo dõi trong `kaggle/dataset` trùng nội dung resources ở commit này. | SHA-256 của từng file và row counts. Seed có 8 users, 6 categories, 18 foods, 5 carts, 6 cart_items, 8 orders, 16 order_items. Ghi số ACTIVE, số trúng keyword và cart size của principal đo. |
| Dataset B | Bộ dữ liệu riêng với seed cố định, giữ cùng dung lượng và phân bố giữa hai phiên bản. | Script generator, seed số, checksum SQL, row counts, tỷ lệ ACTIVE, phân bố danh mục, keyword, kích thước cart/order. Chốt trước khi chạy. |

Nếu máy phân bổ khác mục tiêu hoặc không chạy được MySQL 8.4 bản đã chọn, ghi điều kiện thực tế và chốt lại một cấu hình cho **cả cặp** trước khi đo chính thức. CPU model giống nhau vẫn có thể có nhiễu từ host chia sẻ. Với thay đổi schema có chủ đích, khai báo khác biệt DDL và kiểm dữ liệu nội dung tương đương. [POM](../../pom.xml#L5), [Cấu hình ứng dụng](../../src/main/resources/application.yml), [Kiểm thử số dòng seed](../../src/test/java/org/example/DatabaseDesignTests.java#L34).

## 3. Quy trình chuẩn bị, baseline và đo ghép cặp

1. Freeze hai commit và checksum, đường dẫn chính xác của dataset input, phiên bản packages, MySQL config, k6 và manifest máy. Notebook gốc chọn `application.jar` đầu tiên tìm thấy và dùng package apt chưa ghim. Trong lần đo đã kiểm soát cần chỉ định đúng dataset, kiểm exit code cài/nạp và dừng nếu fingerprint hoặc count lệch.
2. Chuẩn bị override chỉ phục vụ phép đo theo mục 2. Khởi động cùng cách, dùng schema mới và seed đúng một lần cho mỗi lượt. Làm mới dữ liệu cả với workload đọc để giữ cùng điều kiện. Khởi động lại MySQL và JVM cùng trình tự. Ghi nhận buffer pool, tình trạng cache của host và thời gian khởi động. Kiểm `/actuator/health` 200 và phản hồi smoke cho từng route có trong workload.
3. Warm-up giống nhau, đề xuất **60 giây, 20 VUs**, dùng chính luồng của phép đo tương ứng. Ghi warm-up riêng. Sau 15 giây ổn định, bắt đầu lượt đo. Với workload ghi dùng fixture warm-up riêng và reset/drain tập dữ liệu đo theo cùng quy trình. Nếu pilot cho thấy JIT hoặc cache chưa ổn định, chốt warm-up mới cho cả hai variant trước lượt thu chính thức.
4. Với mỗi workload, chạy ít nhất ba cặp A/B (baseline/candidate). Đảo thứ tự B/A ở cặp thứ hai, giữ cùng duration, VU/schedule, dataset, sampling và transport. Lưu log, raw k6, fingerprint mỗi lượt và metrics theo endpoint. Báo median theo lượt, min–max, chênh lệch ghép từng cặp và dấu hiệu outlier. Báo số lượt thực nếu không đủ ba.
5. Giữ output CSV với workload gốc để tương thích artifact, đồng thời lưu summary trend đầy đủ và tag route để phân tích. Ghi request tổng, phần setup và phần đo riêng. Dùng session chỉ chạy workload của nhóm. Khi profile JFR chi tiết hoặc bật Hibernate SQL logging, dùng lượt chẩn đoán riêng, hoặc bật cùng cấu hình ở cả hai phía nếu mục tiêu là so sánh profile.
6. Lượt không hợp lệ khi sai dataset/fingerprint, hỏng setup, script dừng ngoài kịch bản, hoặc transport có sự cố đã xác minh. Ghi lại và chạy lại theo cặp. P95/p99 vượt ngưỡng, business conflict và HTTP lỗi dưới tải vẫn là kết quả cần báo. Phân loại từng trường hợp và ghi khối lượng công việc đã hoàn thành.

## 4. Workload và số liệu cần thu

### A — Tái lập workload gốc

- k6 ramping VUs **30 s lên 50 → 60 s lên 200 → 60 s lên 500 → 30 s về 0**. Các mốc là đích của từng đoạn ramp, không phải ba plateau. Closed workload, RPS là kết quả thu được.
- Mỗi vòng lặp gọi tuần tự `GET /api/foods`, `GET /api/foods/search?q=phở`, `GET /api/cart` bằng token setup, và `POST /api/auth/token`, sau đó nghỉ **0,1 s**. Tỷ lệ dự kiến 1:1:1:1 ở vòng hoàn chỉnh. Dùng hai tài khoản fixture như notebook, và ghi cả tỷ lệ cộng dồn thực tế. Ghi start VUs/graceful ramp/stop và hành vi theo binary đã chốt.
- Notebook gốc lấy token setup nếu HTTP 200, rồi bỏ qua giỏ khi token không có. Xem lượt chỉ hợp lệ khi setup lấy được token và cả bốn route có mặt trong log. Thêm kiểm điều kiện và tag phục vụ đo, giữ nguyên thứ tự, endpoint, tài khoản, query, threshold và think time.
- Ngưỡng tham chiếu gốc là p95 <500 ms, p99 <1.200 ms, `http_req_failed <1%`. Công bố cả đạt hay không. RPS tổng gồm request setup theo cách k6 ghi nhận. Closed workload có thể gửi ít request hơn khi server chậm, nên phải đọc cùng successful RPS và latency.

[Notebook hiện hành và kịch bản A](../../kaggle/script/byteme_kaggle_benchmark.ipynb), [Tổng kết k6 lịch sử](../../kaggle/results/phase1-baseline/k6-summary.txt).

### A-steps — Ngưỡng tải ở mức ổn định

Giữ bốn API, dữ liệu và think time của A. Tăng lần lượt **5 → 10 → 20 → 50 → 100 → 200 VUs**. Mỗi bậc chuyển tải 5 giây rồi giữ 120 giây. Gắn nhãn theo thời điểm bắt đầu request và tính số liệu từ cửa sổ 75 giây sau 30 giây ổn định, với 15 giây giữ tải sau cửa sổ. Kiểm số VU quan sát đúng mức và có đủ bốn route ở từng bậc.

Một bậc đạt khi p95 < 500 ms, p99 < 1.200 ms và tỷ lệ lỗi HTTP < 1%. Báo mức cao nhất đã thử và đạt, mức trượt đầu tiên, phân vị, tỷ lệ lỗi và successful RPS từng bậc. Giữ riêng phép đo này khi đối chiếu với ramp A. [Notebook](../../kaggle/script/byteme_kaggle_benchmark.ipynb).

### B — Phép đo bổ sung, so sánh riêng

| Nhánh | Mục tiêu và cấu hình đề xuất |
| --- | --- |
| B1 đọc và chẩn đoán | Chạy từng profile riêng với 50 VUs cố định, 120 s, think time 0,1 s. Profile món gồm 25% list không danh mục, 25% list có danh mục, 25% search từ phổ biến và 25% search từ ít gặp. Đặt thứ tự vòng lặp cố định để lặp lại phân bố. Profile đơn dùng 50% list page 0 size 20 và 50% list page 0 size 100 của EMPLOYEE, filter cố định có kết quả. Profile login chạy riêng với fixture để định vị BCrypt hoặc monitor. Chạy trước trên seed gốc và thêm một tier synthetic với 10.000 món (6 danh mục, 80% ACTIVE, từ khóa seed xác định), 1.000 đơn (50% active queue, 2–5 dòng mỗi đơn). Chốt chuỗi tiếng Việt, collation, selectivity và số dòng ở manifest. |
| B2 ghi và tranh chấp | 20 VUs cố định, 120 s, một user fixture mỗi VU, token setup, think time 0,1 s. Một vòng gồm thêm một dòng vào giỏ, checkout, hủy PENDING khi checkout thành công. B2-isolated dùng một món riêng cho mỗi VU. B2-shared dùng một món chung cho cả 20 VUs. Hai profile lưu riêng, seed tồn đủ, toàn bộ dữ liệu tạm trong notebook riêng. Ghi cả thao tác bù, đơn/giỏ còn lại và bất biến kho cuối lượt. Tách business conflict dự kiến với 5xx, lock timeout và deadlock. R1–R12 mới là phép kiểm tính đúng có điều phối transaction. |

T03 đã chốt A, hai profile B2 và A-steps. B1 được chốt riêng nếu nhóm chọn triển khai tối ưu P2-05. Nếu tối ưu phân trang opt-in cho catalog, dùng thêm kịch bản so với thao tác đọc trọn cùng tập qua mọi trang, hoặc cùng mục tiêu người dùng đã định trước. Kết quả một trang 20 dòng và toàn bộ 10.000 dòng có payload khác nhau. Workload A giữ vai trò kiểm hồi quy cho các route gốc. B2 và A-steps giữ các mục tiêu đo riêng ở trên.

### Số liệu

| Nhóm | Cách thu và đọc |
| --- | --- |
| Requests, thành công, thất bại | Ghi `http_reqs`, `http_req_failed`, số check 200/201 theo route và kết quả nghiệp vụ thực. Tách setup, HTTP status, timeout và status dự kiến trong phép ghi. Định nghĩa thành công nghiệp vụ theo route trước lượt. |
| Throughput | RPS tổng, và successful throughput = số request đạt điều kiện thành công / số giây đo. Cùng tiêu chí thời gian ở hai bản, và tách expected business conflict. |
| Latency | Ghi avg, p50, p90, p95, p99 theo route và workload, cả tất cả request và tập thành công. Không lấy trung bình giữa các percentile endpoint. Lưu `http_req_waiting/blocked/connecting` để giải thích khi cần. |
| CPU/RAM/threads | CPU và RSS/heap của Java, mysqld, k6 với cùng sampling interval (đề xuất 1 s), cgroup nếu có, Java GC/threads, Tomcat busy threads. Ghi rõ khi counters không truy cập được. |
| DB/query/pool | Query digest, số lần và thời gian, rows examined, `EXPLAIN ANALYZE` trên fixture, MySQL lock waits/timeouts/deadlock, Hikari active/idle/pending và acquisition. Thu bằng Performance Schema, metrics cục bộ hoặc JMX/JFR nếu có. Ghi thời điểm, sampling và overhead. |

[K6 — built-in metrics](https://grafana.com/docs/k6/latest/using-k6/metrics/reference/), [K6 — thresholds](https://grafana.com/docs/k6/latest/using-k6/thresholds/).

## 5. Kết quả đã có và bảng so sánh ghép cặp

### Artifact lịch sử

| Metric | Phase 1 lịch sử | Căn cứ và cách đọc |
| --- | ---: | --- |
| Tổng requests | 18.029 | Summary k6. |
| Requests thành công theo k6 | 18.029 suy ra | 0/18.029 HTTP failed theo phân loại k6. Có 18.028 checks 200 đạt trên 18.028; request setup của script giải thích hợp lý chênh một mẫu. |
| Requests lỗi / Failure rate | 0 / 0,00% | Summary k6. |
| Throughput | 99,477244 req/s | Summary k6. README báo đỉnh 162 req/s. |
| Successful throughput | ≈99,48 req/s theo định nghĩa HTTP của summary | Tính từ 0 lỗi k6. Nếu chỉ đếm check 200, summary ghi 99,471727 checks/s. |
| Avg / p50 / p90 | 2,20 s / 1,15 s / 7,33 s | Summary. README làm tròn gần khác ở p50. |
| p95 / p99 | 8,55 s / 10,02 s | p95 từ summary (README 8,56 s). p99 ở threshold. Cả hai vượt ngưỡng lịch sử. |
| CPU/RAM/DB/pool | — | Artifact không cung cấp. |

[Summary gốc](../../kaggle/results/phase1-baseline/k6-summary.txt), [README kết quả](../../kaggle/results/phase1-baseline/README.md), [Biểu đồ lịch sử](../../kaggle/results/phase1-baseline/load_test_report.png).

### Chẩn đoán SQL cục bộ

Chạy lại `OrderIntegrationTest.customerScopeEmployeeFiltersAndBothServingFlowsUseRealMysql` trên MySQL **8.4.13** và Hibernate **6.6.53.Final** với log SQL. Test đạt. Chuỗi SQL của mỗi lần gọi `OrderService.list` gồm một SELECT phân trang header, một SELECT trên `order_items` cho mỗi order ID và một SELECT count.

| Lời gọi trong test | Đơn trả về | SELECT header | SELECT dòng đơn | SELECT count | Tổng |
| --- | ---: | ---: | ---: | ---: | ---: |
| CUSTOMER, page 0 size 20 | 3 | 1 | 3 | 1 | 5 |
| EMPLOYEE, queue mặc định, page 0 size 20 | 5 | 1 | 5 | 1 | 7 |
| CUSTOMER, page 0 size 1 | 1 | 1 | 1 | 1 | 3 |

Các câu kiểm tra riêng do test gọi qua JdbcTemplate nằm ngoài số đếm trên. Đây là bằng chứng query shape N+1. Nếu nhóm chọn tối ưu endpoint này, T11 cần B1 trên Kaggle CPU để đo tác động p95/p99.

```powershell
.\mvnw.cmd -B '-Dtest=OrderIntegrationTest#customerScopeEmployeeFiltersAndBothServingFlowsUseRealMysql' '-Dlogging.level.org.hibernate.SQL=DEBUG' test
```

Đếm các câu Hibernate SQL theo từng lần gọi, từ SELECT header tới SELECT count và bỏ qua truy vấn setup/test khác. [OrderIntegrationTest](../../src/test/java/org/example/OrderIntegrationTest.java#L131), [OrderRepository](../../src/main/java/org/example/repository/OrderRepository.java#L23), [OrderDto](../../src/main/java/org/example/dto/OrderDto.java#L18).

### Baseline T03 trên Kaggle CPU

Notebook v1 hoàn tất ngày 07/12/2026, với một lượt cho mỗi profile từ commit `510f641`. Runtime dùng 4 CPU theo affinity, RAM hiển thị 31,3 GiB, giới hạn RAM cgroup 30,0 GiB, Temurin 21.0.9+10, MySQL 8.4.13 và k6 1.8.0. Ba checksum của input khớp manifest T01. Số request và độ trễ bên dưới thuộc workload, tính riêng lượt đăng nhập chuẩn bị.

| Profile | Requests | Thành công/giây | Lỗi | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| A | 16.132 | 88,27 | 0,00% | 10.172,19 | 12.424,09 |
| B2-isolated | 33.837 | 275,41 | 0,00% | 56,29 | 72,19 |
| B2-shared | 18.984 | 118,56 | 23,20% | 314,10 | 437,34 |

- Ngưỡng gốc k6 của A ghi nhận `p(99)<1200` chưa đạt, `p(95)<500` chưa đạt, `rate<0.01` đạt.
- B2-isolated giữ đúng tồn kho. Cuối lượt còn 0 đơn PENDING và 0 dòng giỏ của fixture đo. B2-shared có 4.405 lỗi HTTP 409 `CONCURRENT_UPDATE`, trong đó 3.969 lỗi ở checkout. Cuối lượt còn 421 đơn PENDING. Tồn thực tế của món dùng chung là 4.361, thấp hơn 218 đơn vị so với tồn kỳ vọng 4.579 khi đã tính các đơn chưa hủy.
- Mỗi profile có n = 1. Khi có bản Phase 2, chạy lại hai bản với cùng workload và dấu vân tay môi trường đã xác minh.

[Dữ liệu baseline và dấu vân tay môi trường](../../kaggle/results/phase2-baseline/baseline.json), [Cách tải artifact Kaggle phiên bản 1](../../kaggle/script/README.md#kết-quả-cần-lưu).

### Ngưỡng chịu tải theo bậc trên Kaggle CPU

Notebook v2 hoàn tất ngày 07/12/2026 trên Kaggle CPU với 4 CPU theo affinity và giới hạn RAM cgroup 30,0 GiB. Kịch bản A-steps dùng commit `510f641`, dataset T01 và bốn API của workload A. Mỗi bậc chuyển tải trong 5 giây và giữ 120 giây. Tính request bắt đầu trong cửa sổ 75 giây sau 30 giây ổn định. Sau cửa sổ đo, giữ tải thêm 15 giây.

| VUs | Requests | Thành công/giây | p95 (ms) | p99 (ms) | Lỗi | Kết quả |
| ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 5 | 7.619 | 101,59 | 92,71 | 98,78 | 0,00% | Đạt |
| 10 | 11.249 | 149,99 | 176,56 | 211,39 | 0,00% | Đạt |
| 20 | 11.432 | 152,43 | 425,43 | 456,84 | 0,00% | Đạt |
| 50 | 11.444 | 152,59 | 1.141,96 | 1.189,05 | 0,00% | Trượt |
| 100 | 11.572 | 154,29 | 2.310,80 | 2.448,37 | 0,00% | Trượt |
| 200 | 11.625 | 155,00 | 4.662,37 | 5.566,02 | 0,00% | Trượt |

Mức cao nhất đã thử và đạt đủ ba chỉ tiêu là **20 VUs**. Mức trượt đầu tiên là **50 VUs**. Chưa kiểm tra tải từ 21 đến 49 VUs. Tiêu chí cho một bậc là p95 < 500 ms, p99 < 1.200 ms và lỗi HTTP < 1%.

Lượt này có một mẫu cho mỗi bậc trên CPU AMD EPYC 7B12. Lượt ramp T03 v1 dùng CPU Intel(R) Xeon(R) CPU @ 2.20GHz, nên hai lượt có dấu vân tay môi trường khác nhau. Khi có bản Phase 2, chạy ghép cặp hai bản theo đúng lịch tải, dataset và cùng dấu vân tay CPU/runtime rồi báo mức đạt cao nhất cùng độ dao động giữa các lượt.

[Kết quả từng bậc và cấu hình](../../kaggle/results/phase2-baseline/capacity-steps.json), [Cách tải artifact Kaggle phiên bản 2](../../kaggle/script/README.md#kết-quả-cần-lưu).

### Mẫu kết quả Phase 1 HEAD và Phase 2

Dùng bảng này cho từng profile và cặp chạy có môi trường đã xác minh. T03 ở trên ghi các lượt tham chiếu của baseline T01. Với A-steps, bảng đối chứng cần thêm mức VU, trạng thái đạt từng bậc và mức đạt cao nhất của mỗi phiên bản.

| Metric | Phase 1 HEAD | Phase 2 | Chênh lệch | Diễn giải |
| --- | ---: | ---: | ---: | --- |
| Total requests | | | | |
| Successful requests | | | | |
| Failed requests | | | | |
| Failure rate (%) | | | | Tách failure do vận chuyển, 5xx và conflict nghiệp vụ. |
| Throughput (req/s) | | | | |
| Successful throughput (req/s) | | | | |
| Avg (ms) | | | | |
| p50 (ms) | | | | |
| p90 (ms) | | | | |
| p95 (ms) | | | | |
| p99 (ms) | | | | |
| CPU (%, Java/MySQL/k6) | | | | |
| RAM (MiB RSS/cgroup), heap/GC | | | | |
| SQL query time, lock wait và số DB connections/pool | | | | |

## 6. Kịch bản tin cậy trên MySQL 8.4

Đã chạy `mvnw.cmd -B test` vào 29/11/2026 trên Windows với JDK 22.0.2 (`javac --release 21`) và Docker Desktop Linux engine 29.7.2. **90/90 bài đạt**, gồm 5 ArchUnit, 8 AuthIntegration, 10 DatabaseDesign và 14 OrderIntegration. Lần chạy đầu chưa có Docker engine. Sau khi khởi động Docker Desktop, chạy lại suite đầy đủ thành công. Ngày 06/12/2026, T01 chạy lại đủ **90/90** bài từ archive của đúng commit và ghi log, JAR, SQL cùng SHA-256. Đây là mốc hành vi và kiến trúc. [Biên bản T01](T01_BASELINE_MANIFEST.json).

Khi bổ sung regression test, dùng schema/seed sạch trên MySQL 8.4, ghi `@@transaction_isolation`, hai service call qua Spring proxy trong hai transaction/connection thật, fixture riêng theo test và latch/barrier có timeout. Dùng điểm đồng bộ kiểm thử trước/trong lúc chờ khóa để chứng minh có giao nhau. Tránh barrier đòi cả hai vượt qua cùng một khóa khi bản sửa phải chặn một bên. Quan sát ở transaction thứ ba sau commit, lặp ít nhất 30 lần với mỗi thứ tự có nghĩa. Ghi SQL/exception/commit outcome và kiểm bất biến cả order/order_items, giỏ, tồn, metadata. Các race R1–R7, R11–R12 là bài bổ sung, chưa chạy tại thời điểm đánh giá này.

| ID | Fixture và thao tác kiểm thử | Kỳ vọng nghiệm thu | Baseline đã quan sát / còn phải đo |
| --- | --- | --- | --- |
| R1 | Hai khách khác nhau, mỗi giỏ đòi 1, món còn 1. Hai giao dịch checkout cùng khoảng thời gian. | Một đơn thành công, giao dịch còn lại thấy thiếu kho và giỏ thua nguyên vẹn. Tổng số lượng đặt mới = 1, tồn cuối = 0. Kiểm thứ tự thắng đảo chiều. | Read–modify–write xác nhận trong mã. Ca tranh chấp chưa chạy. |
| R2 | Một khách có một giỏ đã có món, kho đủ cho nhiều đơn. Hai checkout độc lập. | Một giỏ chỉ được tiêu thụ một lần. Một đơn, một delta, giỏ rỗng. Lần còn lại nhận EMPTY_CART sau khi giao dịch trước commit trong lịch thông thường. | `missingOrEmptyCartsDoNotCreateOrders` đạt tuần tự. Ca tranh chấp chưa chạy. |
| R3 | Giỏ có hai món. Món sau thiếu tồn, món trước đủ. | 409 INSUFFICIENT_STOCK, không tạo order hoặc items. Tồn của tất cả món và giỏ giữ như trước. | `unavailableOrMissingFoodRollsBackEarlierReservations` đạt với món thiếu/không bán. Bổ sung kiểm đúng hành vi thiếu số lượng trên MySQL. Unit test `reserveStockChecksAndDecrements` đạt. |
| R4 | Một đơn PENDING, đồng thời hai lần hủy bằng chủ sở hữu, rồi lặp biến thể khách và nhân viên. | Chỉ một transition thành công. Một `cancelledAt`, hoàn đúng lượng từng món, giao dịch thua xử lý trạng thái hiện hành. Kiểm cả món INACTIVE. | `customerCanOnlyCancelPendingAndStockIsRestoredOnceInItemOrder` và `cancellationRestoresStockOfFoodThatStoppedSelling` đạt tuần tự. Ca tranh chấp chưa chạy. |
| R5 | Hai giao dịch hủy và xác nhận trên cùng PENDING. Điều phối cả hai thứ tự tuyến tính. | Hủy trước thì xác nhận thất bại. Xác nhận trước thì khách hủy thất bại, nhân viên có thể hủy tiếp nếu đúng cạnh hợp lệ. Metadata và tồn cuối khớp lịch đã commit. | Ma trận service tuần tự đạt. Ca tranh chấp chưa chạy. |
| R6 | Sau khi tạo fixture có giỏ, checkout chạy cùng một add/update/remove. Lặp từng loại thao tác. | Kết quả tương đương một thứ tự chạy tuần tự, không mất line ngoài các thay đổi đã commit. Kiểm số lượng và nội dung snapshot. | `cartCrudFeedsDeliveryCheckoutAndProtectsOtherOwners` đạt tuần tự. Ca tranh chấp chưa chạy. |
| R7 | Admin sửa giá/mô tả, rồi thử bản có tồn tuyệt đối và bản ngừng bán. Chạy đồng thời với checkout/hoàn kho trên cùng Food. | Nếu Admin không gởi tồn, delta kho được bảo toàn. Nếu gởi tồn, kết quả tương ứng thứ tự lấy khóa. Nếu ngừng bán thắng, checkout bị từ chối; nếu checkout thắng, snapshot giữ dữ liệu lúc đặt. Hủy vẫn hoàn kho. | `updateWithoutStockOrStatusKeepsCurrentValues` đạt với mock đơn luồng. Ca tranh chấp chưa chạy. |
| R8 | Ma trận role × type × trạng thái nguồn × đích. Gồm PENDING đích, COMPLETED/CANCELLED là terminal, DINE_IN/DELIVERY và sai owner. | Hợp đồng 400/403/409 và status hợp lệ giữ nguyên. Transition từ chối giữ nguyên kho và metadata. | `everyStatusTransitionMatchesServingTypeAndConfirmationMetadata` và `businessFailuresHaveExplicitJsonStatus` đạt. Cần mở rộng bao phủ policy và cạnh cạnh tranh. |
| R9 | Gây lỗi kiểm thử sau khi ghi header, ở bước xóa giỏ hoặc sau khi hủy trước commit. | Rollback đơn, chi tiết, tồn, cart, status và timestamp. | `cartClearFailureRollsBackHeaderItemsStockAndCart`, `cartWriteAndCheckoutRollBackTogether`, `employeeCancellationKeepsConfirmationAndRollsBackIfSavingFails` đạt. |
| R10 | Giữ khóa hàng bằng giao dịch test và dùng timeout ngắn trên connection test, song song một service call hợp lệ. | Lỗi khóa có hợp đồng 409 CONCURRENT_UPDATE nếu được ánh xạ, giao dịch rollback hoàn toàn. Đo lock wait và kiểm connection không rò. | `lockConflictsAre409RetryableInsteadOf500` đạt với exception giả lập. Chưa đo lock timeout thực của đường ghi Phase 2. |
| R11 | Hai giỏ chứa cùng hai món nhưng thứ tự dòng đảo nhau. Kho đủ cho hai giỏ. | Cả hai hoàn tất trong lịch không lỗi DB bên ngoài; snapshot vẫn đúng thứ tự từng giỏ. Tất cả đường mutation khóa hai Food theo cùng thứ tự. | Chưa chạy. Ghi deadlock/timeout nếu xuất hiện và cuối cùng tồn đúng với những transaction đã commit. |
| R12 | Hai lần thêm món đầu vào cùng một giỏ chưa tồn tại, rồi lặp tăng cùng một dòng đã có. | Một cart/user, một dòng/food, tổng số lượng bằng tổng lần add thành công. Cả hai request hợp lệ có thể tuần tự hóa. Giữ hành vi lỗi validation. | UNIQUE đã được `cartLinesAndReferencesStayConsistent` kiểm. Ca tranh chấp menu/cart chưa chạy. |

[OrderIntegrationTest](../../src/test/java/org/example/OrderIntegrationTest.java), [OrderServiceTest](../../src/test/java/org/example/OrderServiceTest.java), [OrderWebTest](../../src/test/java/org/example/OrderWebTest.java), [FoodServiceTest](../../src/test/java/org/example/FoodServiceTest.java), [DatabaseDesignTests](../../src/test/java/org/example/DatabaseDesignTests.java).

## 7. Kịch bản dễ sửa và chi phí thay đổi

| ID | Cùng một thay đổi thử cho hai thiết kế | Phase 1 dự kiến từ lần đọc code | Thành công Phase 2 |
| --- | --- | --- | --- |
| M1 | Trên hai nhánh thử, cho phép EMPLOYEE hủy DELIVERY ở SHIPPING với cơ chế hoàn kho hiện có. Giữ luật của DINE_IN và CUSTOMER. Đây là kịch bản đo. | Sửa nhánh SHIPPING của `OrderService.canMove`, cập nhật ma trận `OrderServiceTest` cần dựng mocks cho constructor/service, thêm test metadata/rollback nếu thiếu, sửa đặc tả transition. | Luật đổi tại `OrderTransitionPolicy` và test thuần tương ứng. Không đổi orchestration, transaction, repository, SQL hoặc controller. Vẫn chạy integration và cập nhật đặc tả. Ghi diff thực, thời gian, coupling vào mock, phạm vi test và tính khó khi bảo đảm không ảnh hưởng luật khác. |
| M2 | Thử trên giấy thêm TAKEAWAY với validation riêng và thêm nhánh hoàn thành. | Dự kiến động tới `OrderType`, `applyOrderTypeRules`, transition, hợp đồng OpenAPI, test và fixture. | Scope vẫn đi qua hợp đồng API và mô hình lưu trữ khi mở enum. Policy chỉ cô lập phần vòng đời. Chỉ đánh giá Strategy khi loại phục vụ mới là nhu cầu thật. |

M1 dùng cùng một yêu cầu, cùng người hoặc hoán đổi người thực hiện, cùng test chấp nhận. Đánh giá số thành phần chạm tới, số quy tắc nằm gần thay đổi, số mock cần thiết, số test cũ phải sửa và có cần MySQL để kiểm một cạnh transition hay không. Giữ diff thử ở nhánh đánh giá.

## 8. Ma trận cải tiến và tiêu chí thành công

| Cải tiến | Thuộc tính | Baseline | Thay đổi đề xuất | Metric sau cải tiến | Tiêu chí |
| --- | --- | --- | --- | --- | --- |
| Đồng bộ giỏ/kho (P2-01) | Nhất quán, tin cậy | Race có bằng chứng tĩnh. R1–R3/R6–R7/R9–R12 theo mục 6. | Guard User, lock Food theo PK, Admin theo cùng quy ước. | Số vi phạm invariant, rollback, lock wait, 409/5xx. | 0 vi phạm bất biến trong ≥30 lượt/ca, rollback đúng, lỗi khóa theo hợp đồng. |
| Đồng bộ vòng đời (P2-02) | Nhất quán, tin cậy | `findById`, không lock/version. Ma trận tuần tự đạt. | Lock Order trước guard và hoàn kho, giữ biên transaction. | Transition được chấp nhận, delta tồn, metadata, rollback. | 0 lần hoàn kho lặp hoặc transition dựa trên trạng thái cũ ở R4/R5/R8–R10. |
| Policy vòng đời (P2-03) | Dễ sửa, khả năng kiểm thử | Ma trận hiện chạy qua mock service. | Bảng transition thuần và rule ArchUnit vào policy. | Cases ma trận, coupling kiểm thử, M1 diff và phạm vi chạy test. | Tương đương hành vi hiện tại, luật mới M1 không sửa transaction/DB, full suite xanh. |
| Baseline có thể lặp (P2-04) | Khả năng đánh giá, hiệu năng | T03 ghi một lượt cho mỗi profile A, B2-isolated, B2-shared và A-steps, có fingerprint và CSV thô theo lượt. | Chạy lại trong các cặp baseline/candidate cùng điều kiện, giữ manifest và raw outputs. | Số cặp hợp lệ, completeness, variation. | Ít nhất 3 cặp nếu có thể, cùng fingerprint, báo n và độ biến thiên, có căn cứ chọn hoặc bỏ tối ưu. |
| Một tối ưu có căn cứ (P2-05, tùy chọn) | Hiệu năng | Số đo theo route và SQL từ pilot Kaggle hoặc số query xác nhận ở mục 5. | Chọn một thay đổi giữ đúng ngữ nghĩa của API. | p95/p99, successful RPS, failure rate, query count hoặc rows examined. | Ứng viên giảm ≥20% p95 route mục tiêu trên profile tương đương. p99 và successful RPS không xấu hơn quá 10%. Lỗi hệ thống không tăng quá 0,5 điểm phần trăm. Nếu chọn list đơn N+1, tối đa 3 SELECT nghiệp vụ trên page có dữ liệu. |

Các ngưỡng tương đối là tiêu chí đề xuất của nhóm. Với P2-01 đến P2-03, workload A và B2 là guardrail. Nếu median p95/p99 cao hơn quá 10%, successful RPS giảm quá 10% hoặc lỗi hệ thống tăng quá 0,5 điểm phần trăm, xem từng cặp, lock wait và variation để quyết định điều chỉnh. Báo ngưỡng lịch sử p95/p99 ngay cả khi guardrail tương đối đạt. Với A-steps, đối chiếu mức VU đạt cao nhất và tính tương đương của từng bậc. Các phép đo toàn lượt và theo endpoint đều giữ số mẫu.

## 9. Giới hạn và đe dọa độ tin cậy

- Baseline lịch sử thiếu CPU model, package patch, raw CSV, commit có thể checkout và dấu vân tay JVM/DB/k6. Số liệu cũ hữu ích để mô tả hiện tượng và chọn phép đo, chưa đủ cho phép tính phần trăm cải tiến.
- Workload A có login BCrypt trong mỗi vòng lặp và không có checkout/cancel hay list đơn. Tập 18 món nhỏ. Độ trễ gộp có thể bị một route chi phối. Workload B phân lập tải để tìm nguyên nhân, và dataset synthetic lớn là phép thử độ nhạy. Không dùng B để suy rộng cho production nếu chưa có phân bố thực.
- JVM JIT, warm cache, chi phí log/CSV, CPU k6 cạnh tranh với app/DB, biến thiên CPU của host chia sẻ, số lượt và warm-up đều ảnh hưởng kết quả. Thu CPU theo process, giữ quy trình I/O/log giống nhau và báo variation. Điều kiện về tunnel áp dụng khi thật sự sử dụng.
- Local MySQL/Testcontainers xác nhận tính năng và query shape. Thời gian chạy test trên Windows không dùng làm baseline latency Kaggle. Lượt Kaggle T03 có dữ liệu thô và dấu vân tay môi trường. Đợt Kaggle lịch sử dùng commit khác và thiếu các tệp thô phục vụ đối chiếu.
