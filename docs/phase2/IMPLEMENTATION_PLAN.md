# Kế hoạch triển khai ByteMe — Phase 2

**12/12/2026 · [Bàn giao T09 cho C chạy T10 và checklist review của A](#ban-giao-t09)**. Bản tích hợp đạt 115/115 test MySQL. Đang chờ A review và C đo hiệu năng.

## 1. Phân công và hợp đồng

Ba vai trò có thể chia cho ba thành viên. **A** phụ trách Order và ArchUnit. **B** phụ trách Cart/Inventory và MySQL. **C** phụ trách công cụ đo và tổng hợp. Reviewer đổi chéo A/B cho các thay đổi khóa, vì một bên cập nhật quy ước có thể ảnh hưởng giao dịch của bên kia.

Mốc mã ban đầu là `510f6415b6af535ceec77213f0b0c7d5082123f7`. Khóa scope API qua OpenAPI và test. Giữ ánh xạ 400/403/404/409, thứ tự dòng cart/order, trạng thái, snapshot tên/giá và tính nguyên tử. Giữ ngữ nghĩa Admin ghi số tuyệt đối khi trường tồn được cung cấp. Nếu có đề xuất đổi hợp đồng hoặc DDL, lập commit và phép đo riêng để nhóm xem. [OpenAPI](../../src/main/resources/static/openapi.yaml), [Quy tắc đánh giá](BASELINE_AND_EVALUATION.md).

## 2. Nhiệm vụ theo giai đoạn

| ID · Chủ trì | Công việc và thành phần | Phụ thuộc | Thay đổi dự kiến | Nghiệm thu và test bắt buộc |
| --- | --- | --- | --- | --- |
| T01 · C | Đóng băng baseline mã, phụ thuộc, OpenAPI, schema/seed và reports trong `kaggle/`. | — | Lưu manifest với commit, SHA-256 jar/SQL, trạng thái Git, phiên bản Windows/JDK/Docker/MySQL cho test chức năng. | Chạy `./mvnw test` hoặc `mvnw.cmd -B test`. Ghi test count/failures và nguồn số liệu lịch sử. Giữ kết quả 90 bài lúc đánh giá làm tham chiếu. |
| T02 · A+B | Bổ sung harness transaction thật ở `src/test/java/org/example/OrderIntegrationTest.java` hoặc một lớp tích hợp concurrency cạnh đó, fixture nhỏ. | T01 | Có worker/connection độc lập, đồng bộ theo sự kiện, timeout và snapshot sau commit. Thu trace ở baseline trước khi thay code nghiệp vụ. | R1–R12 có expected/actual. Nếu không quan sát được sai lệch, ghi số lượt và lịch đã thử. Kiểm ít nhất 30 lượt với kịch bản cạnh tranh đã kiểm soát, dữ liệu hoàn nguyên. |
| T03 · C | Chuẩn hóa notebook `kaggle/script/byteme_kaggle_benchmark.ipynb` và hướng dẫn cùng thư mục. | T01 | Chỉ rõ dataset input, ghim runtime trong cùng phiên, manifest Kaggle CPU và setup/warm-up. Lưu raw CSV, summary và route tags. | Pilot xác nhận đủ route và dataset. Chốt và chạy baseline Kaggle CPU cho A, B2-isolated, B2-shared và A-steps. Có timestamp, cấu hình và artifact theo từng lượt. |
| [T04 · A+B](#3-t04) | Chốt và review protocol khóa tại DB và ranh giới giao dịch. | T02 | Xác nhận SQL hiện tại, isolation, bảng thứ tự User→Food và Order→Food, phạm vi khóa FK/flush, phân biệt đọc thường với locking read. | Review cả checkout, cart add/update/remove, Admin update/delete và cancel/confirm/update. Có kế hoạch trace SQL để xác nhận trật tự. Không dùng khóa JVM để thay khóa DB. |
| T05 · B | Guard giỏ ở `UserRepository.java`, `CartService.java`, `CartRepository.java` và tích hợp ở `OrderService.create`. | T04 | Thêm query lock hàng User theo PK, lấy guard trước đọc giỏ. Điểm đọc/dọn dùng trong checkout cùng transaction, bảo đảm không có lối dọn giỏ bỏ qua guard. GET vẫn đọc thường. | R2, R6, R9, R12. MySQL xác nhận cùng user serialize kể cả giỏ chưa có, user khác tiếp tục hoạt động, không mất dòng đã commit. Các bài cart CRUD và error 404/409 vẫn đạt. |
| T06 · B | Quy ước lock Food tại `FoodRepository.java`, `FoodService.java`, luồng giữ kho trong `OrderService.create` và đường hoàn kho. | T04, phối hợp T05 | Thêm query pessimistic write theo PK. Khóa tất cả Food cần chỉnh theo ID tăng dần trước mutation, bảo lưu thứ tự dòng snapshot. Admin update/delete đi qua locking read. Dùng cơ chế giao dịch hiện có cho cả trong checkout và hủy. | R1, R3, R7, R9, R11. SQL có locking read theo ID. Snapshot và rollback đúng. Món đã dừng vẫn hoàn kho. Update Admin bỏ trường tồn bảo toàn delta. |
| T07 · A | Đồng bộ vòng đời qua `OrderRepository.java` và `OrderService.java`. | T04, T06 | Lấy lock Order cho mọi mutation trước guard và hiệu ứng. Confirm và PUT status dùng cùng đường ghi, cancel dùng cùng máy trạng thái theo role. Giữ read-only list/get. | R4, R5, R8–R10. Chỉ một lần hoàn tồn ở cùng đơn. Giữ `confirmedBy/At` và `cancelledAt/completedAt`. Kiểm luồng 409 lỗi khóa bằng integration test có khoá DB và HTTP contract test. |
| T08 · A | Tách `src/main/java/org/example/service/OrderTransitionPolicy.java`, mở rộng `ArchitectureTest.java`, thêm policy test. | T07 | Bảng từ role, order type, current, next. Kiểm quyền sở hữu, chuẩn hóa request, metadata, hoàn kho và ánh xạ lỗi tiếp tục ở service. | R8 và M1, 6 trạng thái × 2 kiểu đơn × 6 đích cho CUSTOMER/EMPLOYEE, case từ chối có chủ đích ở cả role không hỗ trợ. Test policy chạy không cần mock/DB. Rule ArchUnit chặn phụ thuộc policy vào Spring, JPA, HTTP/DTO và persistence. |
| T09 · A+B | Tổng hợp tương thích và độ tin cậy của P2-01–03. | T05–T08 | Bổ sung test đã thiếu vào suite, kiểm các error code/rollback trên MySQL. Cập nhật sơ đồ checkout/cancel và kiến trúc DB hiện có khi code sẵn sàng. | Tất cả test cũ và mới đạt. So sánh kết quả R1–R12 và M1. Ký duyệt thứ tự lock và hành vi timeout/tranh chấp. |
| T10 · C | Chạy ghép cặp trên Kaggle CPU và phân tích kết quả. | T03, T09 | Build ứng viên từ commit đóng băng. Dùng manifest, cùng fixture, sampling và warm-up, thu A, B2 và A-steps. B1 dùng khi có tối ưu đọc. Chỉ so cặp khớp. | Điền bảng trước/sau đã có số thật. Có p95/p99, successful RPS, failure rate, metric CPU/RAM/query/pool nếu có, độ biến thiên, các lượt mất hiệu lực. Giải thích trade-off do lock. Báo mức VU đạt cao nhất ở A-steps của hai bản. |
| T11 · B+C · Tùy chọn | Chọn một thay đổi hiệu năng dựa trên B1. Ứng viên mặc định là nạp line items theo tập ID trong `OrderRepository/OrderService/OrderDto`. | T03, T10 và có kết quả B1 | Page header và count giữ hiện trạng, query lines theo ID, ráp đúng thứ tự và tổng. Nếu bottleneck khác được xác nhận, chốt thay đổi tương đương trước khi sửa. Commit riêng. | Query-count test, JSON/ownership/order/pagination parity, B1 trên cùng workload, workload A kiểm hồi quy. Đạt ngưỡng hiệu năng đã chốt. Giữ ứng viên ngoài bản bàn giao nếu không có bằng chứng đạt. |
| T12 · C + reviewer A/B | Chuẩn bị minh chứng trình bày và nghiệm thu. | T09, T10, T11 nếu có | Điền tài liệu Phase 2, đính kèm log liên quan, code hashes, query-count trace, sample benchmark. Cập nhật OpenAPI khi review có thay đổi hợp đồng công khai. | Một người khác dùng manifest tái lập phép đo hoặc chứng thực từ artifact. Rà khác biệt giữa giả thuyết và kết quả thật. |

## 3. T04

**Quyết định T04 ngày 08/12/2026, chuyển A review.** B chốt dùng khóa hàng MySQL ngay đầu giao dịch ghi. Mỗi service điều phối giữ giao dịch và các khóa đến commit hoặc rollback. Quyết định áp dụng cho T05–T07, dựa trên mã đã rà tại `af5fb5a`.

### Hiện trạng đã kiểm tra

- `CartService.addToCart`, `updateCartItem`, `removeCartItem` đọc giỏ qua `findByUserId`. `addToCart` có thể chèn hàng `carts` ngay khi giỏ chưa tồn tại. Trace R12 ghi hai giao dịch đọc giỏ, rồi giao dịch thứ hai chèn và gặp `1062` ở `uq_carts_user`. R6 và biến thể tăng số lượng của R12 cũng cho thấy đọc dữ liệu cũ ở dòng đã tồn tại. [CartService](../../src/main/java/org/example/service/CartService.java#L35) · [Baseline T02](BASELINE_AND_EVALUATION.md#kết-quả-t02-của-b-cho-r6-r7-r9-checkout-r11-và-r12)
- `OrderService.create` đang giữ một giao dịch cho toàn bộ checkout. `reserveStock` đọc Food theo ID và sửa entity đang được JPA quản lý. Trace R11 trên MySQL 8.4.13 `REPEATABLE-READ` cho thấy `SELECT` thường, tiếp theo là `INSERT orders` và `INSERT order_items`, rồi `UPDATE foods` khi flush. MySQL trả `1213` ở lịch ghi đồng thời. Trace này xác nhận thứ tự SQL và lỗi, còn đồ thị khóa cụ thể cần thu khi kiểm giao thức mới. [OrderService](../../src/main/java/org/example/service/OrderService.java#L34) · [Baseline R11](BASELINE_AND_EVALUATION.md#kết-quả-t02-của-b-cho-r6-r7-r9-checkout-r11-và-r12)
- `updateFood`, `deleteFood`, `reserveStock` và `releaseStock` cùng đọc Food qua `findById`. Trace R7 cho thấy Hibernate gửi `UPDATE` có `stock_quantity` cả khi Admin chỉ sửa mô tả hoặc trạng thái. Vì vậy mọi đường sửa Food hiện có cần tham gia cùng quy ước. [FoodService](../../src/main/java/org/example/service/FoodService.java#L75)

### Thứ tự khóa và ranh giới giao dịch đã chốt

Mỗi khóa chủ động bên dưới dùng locking read theo PK, với `PESSIMISTIC_WRITE` và SQL `FOR UPDATE` cần được xác nhận trên MySQL. Giữ khóa đến commit hoặc rollback của giao dịch ghi. Lấy từng Food theo ID tăng dần và lấy đủ tập Food trước khi sửa entity hoặc phát DML phụ thuộc vào chúng. `ORDER BY` trong một truy vấn nhiều hàng cũng cần chứng minh thứ tự lấy khóa vật lý nếu sau này muốn dùng thay cho các lượt đọc PK. [MySQL 8.4 — locking reads](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)

| Luồng | Thứ tự và thao tác trong cùng giao dịch |
| --- | --- |
| **Ghi giỏ · B** | `User(customerId)` → đọc hoặc tạo `Cart` → đọc dòng giỏ → thêm, sửa hoặc xóa → lưu và trả DTO. Lấy User trước cả trường hợp chưa có giỏ. Thêm món vẫn kiểm `ACTIVE` như hiện tại; giỏ chưa giữ tồn. `GET /api/cart` đọc thường. |
| **Checkout · B + A** | Kiểm request thuần → `User(customerId)` → đọc giỏ và các dòng → `Food(id tăng dần)` → kiểm món còn bán và đủ tồn, trừ kho → ghi đơn và snapshot chi tiết → dọn chính giỏ đã đọc → commit. `OrderService.create` sở hữu giao dịch. Dùng lại giỏ đã đọc dưới khóa User khi dọn. Mọi đường dọn giỏ phải dùng cùng khóa và cùng giao dịch. Giữ thứ tự dòng và thứ tự chọn lỗi nghiệp vụ theo giỏ gốc; thứ tự theo ID chỉ áp dụng lúc lấy khóa. |
| **Admin sửa hoặc ngừng bán · B** | `Food(id)` → đọc entity hiện hành → kiểm và áp dụng thay đổi → commit. Request bỏ trống `stockQuantity` giữ giá trị tồn tại thời điểm đang khóa. Request có `stockQuantity` đặt số tuyệt đối theo hợp đồng hiện tại, kể cả khi UI được mở trước một checkout. Admin tạo Food mới giữ luồng insert và ràng buộc hiện có. |
| **Hủy đơn và hoàn kho · A + B** | `Order(orderId)` → đọc trạng thái và kiểm ownership/transition → `Food(id tăng dần)` → hoàn tồn, ghi trạng thái và timestamp → commit. B cung cấp cách khóa và cập nhật Food dùng chung với checkout; A sở hữu khóa Order và giao dịch. Hoàn kho cả Food đã `INACTIVE`. |
| **Xác nhận hoặc cập nhật trạng thái khác · A** | `Order(orderId)` → kiểm trạng thái → ghi trạng thái và metadata → commit. Nhánh chuyển sang `CANCELLED` dùng cùng cơ chế với hủy và lấy Food theo thứ tự trên. `list/get` giữ transaction chỉ đọc. |

Giữ mặc định Spring `REQUIRED` cho các điểm vào ghi. Helper đọc để checkout, dọn giỏ và giữ/hoàn tồn tham gia giao dịch của điểm vào. Với helper chỉ dùng trong giao dịch điều phối, B đề xuất `MANDATORY` hoặc API nội bộ nhận trạng thái đã được đọc dưới khóa để tránh mở giao dịch riêng. `MANDATORY` chỉ xác nhận có transaction. Thứ tự và quyền sở hữu khóa vẫn cần bảo đảm tại nơi gọi. Ranh giới giao dịch bao gồm mọi lần flush và kết thúc trước khi trả HTTP. Giữ các lời gọi mạng ngoài giao dịch. [CartRepository](../../src/main/java/org/example/repository/CartRepository.java) · [OrderService](../../src/main/java/org/example/service/OrderService.java)

### Đọc dữ liệu hiện hành và khóa phát sinh

- **Read view của giỏ.** Ở điểm vào HTTP thông thường, `User … FOR UPDATE` là truy vấn DB đầu tiên của đường ghi. Sau khi lấy được khóa, đọc thường header và khởi tạo các dòng giỏ trong cùng giao dịch. Lần đọc thường đầu tiên sau khóa sẽ thấy lần ghi giỏ trước đã commit. Điều này cần kiểm bằng test MySQL khi giao dịch thứ hai thật sự đợi. Nếu giao dịch gọi bên ngoài đã tạo read view trước khi giữ khóa User, đọc thường có thể vẫn thấy giỏ cũ. Phase 2 hỗ trợ giao dịch ghép với điều kiện bên gọi lấy khóa User trước lần đọc dữ liệu nghiệp vụ đầu tiên và tuân thủ thứ tự khóa cho toàn giao dịch. Bên gọi đã tạo read view cũ cần chuyển bước lấy khóa lên trước lần đọc đó. [MySQL 8.4 — consistent reads](https://dev.mysql.com/doc/refman/8.4/en/innodb-consistent-read.html)
- **Entity đã nằm trong persistence context.** Khóa hàng DB và trạng thái object JPA là hai việc riêng. Lần nạp đầu của Food và Order dùng phương thức lấy khóa. Nếu đường gọi đã nạp entity hoặc collection trước đó, T05–T07 cần chứng minh lấy lại trạng thái hiện hành mà vẫn giữ các thay đổi hợp lệ trong giao dịch. Test rollback `cartWriteAndCheckoutRollBackTogether` tiếp tục kiểm tính nguyên tử khi ghép ghi giỏ với checkout. [OrderIntegrationTest](../../src/test/java/org/example/OrderIntegrationTest.java)
- **FK và flush.** Kiểm cả SQL từ `IDENTITY` khi `save`, `saveAndFlush` của giỏ và flush tự động trước truy vấn hoặc lúc commit. FK có thể lấy khóa chia sẻ khi chèn `carts → users`, `cart_items → carts/foods`, `orders → users` và `order_items → orders/foods`. Checkout phải có đủ khóa Food trước khi chèn `order_items`. Khi ghép thêm giỏ rồi checkout, lần chèn dòng có thể đã giữ khóa FK trên Food trước khi checkout yêu cầu khóa ghi; cần tính thứ tự cho toàn giao dịch nếu dùng kiểu ghép này đồng thời. A kiểm thêm FK `orders.confirmed_by → users` ở nhánh xác nhận. [Schema](../../src/main/resources/db/schema.sql) · [MySQL 8.4 — khóa theo câu lệnh](https://dev.mysql.com/doc/refman/8.4/en/innodb-locks-set.html)

### Các điểm A và B kiểm tra khi review

| Chủ trì | Điểm review | Bằng chứng cần có |
| --- | --- | --- |
| **B + A** | Đối chiếu các điểm gọi với điều kiện khóa User trước lần đọc đầu tiên. | Test chặn trên cùng User cả khi chưa có giỏ, user khác tiếp tục, giao dịch chờ đọc được giỏ mới sau commit. Giữ ca rollback khi ghép ghi giỏ và checkout. R2, R6, R9, R12. |
| **B** | Chứng minh thứ tự `User → Food` và khóa Food chung với Admin. | SQL kèm bind ID cho thấy Food khóa theo ID tăng dần trước `INSERT orders/order_items`, kể cả hai giỏ lưu món theo thứ tự ngược nhau. R1, R3, R7, R9, R11 kiểm đủ tồn, snapshot, dọn giỏ và rollback. |
| **A + B** | Kiểm tra thứ tự khóa Order trước khi gọi helper hoàn kho. | Trace hủy xác nhận `Order → Food` sau kiểm ownership/transition. Kiểm hủy hai lần, hủy/xác nhận đồng thời, hoàn tồn cho món ngừng bán và FK `confirmed_by` khi xác nhận. R4, R5, R7, R9, R10. |
| **A + B** | Kiểm lỗi khóa và rollback tại API. | Giữ khóa thật bằng connection khác, kiểm MySQL `1205` và hành vi khi có `1213`. Thu exception đã dịch ở cả query và flush/commit, xác nhận rollback toàn bộ trước khi API trả `409 CONCURRENT_UPDATE`. Giao dịch đợi lấy được khóa tiếp tục kiểm nghiệp vụ và có thể nhận `EMPTY_CART`, `INSUFFICIENT_STOCK` hoặc lỗi transition tương ứng. Tránh tự phát lại POST khi chưa xác định kết quả commit. |

Khi trace, ghi phiên bản MySQL, isolation, connection ID, sự kiện trước/sau locking read, SQL kèm tham số trên fixture, thời điểm commit/rollback và kết quả sau giao dịch. Nếu còn deadlock, thu `performance_schema.data_locks`/`data_lock_waits` trong lúc chờ hoặc báo cáo deadlock từ InnoDB. Đặt điểm đồng bộ của test mới trước khi lấy khóa hoặc lúc đang đợi khóa để giao dịch giữ khóa vẫn có thể commit. Dùng MySQL cho tính đúng và đếm query; dùng Kaggle CPU cho đối sánh độ trễ. [Ma trận R1–R12](BASELINE_AND_EVALUATION.md#6-kịch-bản-tin-cậy-trên-mysql-84)

## 4. Bàn giao baseline đã nghiệm thu

| Hạng mục | Bằng chứng | Công việc được mở |
| --- | --- | --- |
| T01 · Đạt | Commit `510f641`, SHA-256 của nguồn và ba tệp Kaggle, môi trường và kết quả 90/90 test. Đợt review đã đối chiếu lại archive và dựng lại JAR khớp checksum. [Manifest T01](T01_BASELINE_MANIFEST.json), [Cách dựng lại](../../kaggle/script/README.md#khôi-phục-bộ-tệp-t01-từ-repo). | A/B có thể bắt đầu T02 trên commit đã chốt. |
| T03 · Đạt | Kaggle v1 có A và hai profile B2. Kaggle v2 có A-steps. Smoke, input SHA-256, timestamp, cấu hình và chỉ số đã được đối chiếu với CSV thô. [Baseline A/B2](../../kaggle/results/phase2-baseline/baseline.json), [A-steps](../../kaggle/results/phase2-baseline/capacity-steps.json), [Cách tải raw](../../kaggle/script/README.md#kết-quả-cần-lưu). | C có thể chạy T10 với [ứng viên T09](#ban-giao-t09). |

T03 đạt tiêu chí về thu thập và kiểm chứng dữ liệu. Các ngưỡng trượt của A/A-steps và sai lệch tồn trong B2-shared là số liệu trước cải tiến dành cho đối chứng. T02 tiếp tục kiểm bất biến theo từng lịch giao dịch R1–R12. B1 thuộc nhánh tối ưu đọc tùy chọn của T11.

<a id="ban-giao-t09"></a>

### 4.1. C chạy T10 trên bản tích hợp T09

| Bản đo | Commit cố định | Nguồn |
| --- | --- | --- |
| Baseline T01 | `510f6415b6af535ceec77213f0b0c7d5082123f7` | [Manifest và checksum](T01_BASELINE_MANIFEST.json) |
| Ứng viên T09 | `6917218cacef0d61fc4f3e1bf6ea25039a82f62a` | `phase2-cart-inventory`, đã tích hợp `adaaff0` của A vào `0b18a8e` của B |

1. Dựng JAR từ đúng SHA ứng viên trong bảng. Giữ schema và seed T01, ghi SHA-256 của cả ba tệp. Trong [notebook Kaggle](../../kaggle/script/byteme_kaggle_benchmark.ipynb), đặt `RUN_MODE = "candidate"`, thay `APPLICATION_COMMIT`, dataset và `EXPECTED_HASHES` tương ứng theo [hướng dẫn T10](../../kaggle/script/README.md#chạy-đối-chứng-t10-khi-có-ứng-viên).
2. Đo lại baseline và ứng viên trong cùng phiên Kaggle CPU cho A, B2-isolated, B2-shared và A-steps. Giữ cùng fixture, k6, VU, warm-up và sampling. Luân phiên thứ tự chạy. Nếu đổi máy, chạy lại cả cặp. Chỉ chạy B1 khi đánh giá tối ưu đọc T11.
3. Lưu riêng manifest, CSV thô và summary từng lượt. Điền [báo cáo trước/sau](BASELINE_AND_EVALUATION.md) với số cặp hợp lệ, lượt bị loại và lý do, độ dao động, p95/p99, successful RPS, failure rate, VU cao nhất đạt ở A-steps và số liệu tài nguyên nếu có. Đối chiếu tồn thực tế với đơn thành công ở B2-shared và giải thích chi phí chờ khóa.

Nếu review dẫn đến sửa code, A/B báo SHA mới cho C và ghi riêng kết quả từng SHA.

### 4.2. A review bản tích hợp T09

Đối chiếu [kết quả MySQL và lệnh chạy lại](BASELINE_AND_EVALUATION.md#t09--tích-hợp-vòng-đời-đơn-giỏ-và-kho) với [quyết định T04](#3-t04). Ghi nhận xét ngay dưới từng mục và đánh dấu khi đã xác nhận.

- [x] **Giỏ và checkout (R1–R3, R6, R7, R11, R12).** Đã xác nhận checkout gọi guard User trước snapshot giỏ; mọi đường ghi giỏ và dọn giỏ cũng lấy guard trong cùng transaction. Food được khóa theo ID tăng dần trước mutation, còn snapshot giữ thứ tự món trong giỏ. 270 lượt R2/R6/R12 theo T04 đạt. Các lỗi R6/R12 trong phần baseline là lịch cố ý đọc giỏ trước guard, đã tách riêng trong báo cáo T02.
- [x] **Vòng đời đơn (R4, R5, R8).** Cancel, confirm và PUT status lấy khóa Order trước guard/trạng thái. Cancel khóa Food theo ID tăng dần rồi hoàn kho đúng một lần kể cả món INACTIVE. 90 lượt cancel kép và 120 lượt confirm/cancel đạt; quyền, metadata và INVALID_ORDER_TRANSITION được giữ đúng.
- [x] **Rollback và timeout (R9, R10).** Hai điểm lỗi checkout rollback header, items, kho và giỏ. Bài R10 giữ khóa Order từ transaction khác, để MySQL 8.4.13 hết `innodb_lock_wait_timeout=2`; DELETE trả 409 `CONCURRENT_UPDATE`, dữ liệu vẫn PENDING và nguyên vẹn, sau khi nhả khóa hủy thành công. Test integration cũng xác nhận rollback khi lỗi sau khi lưu.
- [x] **Policy và M1.** Policy thuần giữ `SHIPPING → COMPLETED` là bước duy nhất từ SHIPPING trên bản T09. M1 cho phép EMPLOYEE hủy DELIVERY ở SHIPPING thuộc nhánh thử nghiệm riêng; báo cáo ghi nhận chưa có số liệu thời gian sửa. Ma trận policy và ArchUnit đạt.
- [x] **Cross-review A/B.** T05/T06 và T07/T09 khớp: checkout lấy User và nạp Cart một lần, giữ cùng entity đến dọn giỏ; sau đó khóa Food tăng dần. Hủy khóa Order rồi Food tăng dần. Admin update/delete và reserve/release đều tham gia khóa Food dùng chung. Helper checkout yêu cầu transaction hiện hữu bằng `MANDATORY`. Đã sửa lỗi phối hợp trước đó: `clearCart(userId)` lấy lại khóa User sau khi Food đã khóa; checkout giờ truyền Cart đã đọc vào bước clear nên không phát locking read User lần hai. MySQL 8.4.13, REPEATABLE-READ, R10 kiểm timeout 1205 → 409. Review A/B: Codex, 12/12/2026, ứng viên T09 `6917218cacef0d61fc4f3e1bf6ea25039a82f62a`; kết luận: phù hợp sau sửa, không còn xác nhận chéo đang chờ.

## 5. Thứ tự bàn giao

`T01 → T02 → T04 → T05/T06 → T07 → T08 → T09 → T10 → T12`. `T03` bắt đầu ngay sau T01 và phải cung cấp baseline trước khi thử ứng viên hiệu năng. Nếu phiên cũ đã hết, đo lại baseline cùng ứng viên trong phiên mới. `T11` chỉ vào sau nếu có bằng chứng và còn thời gian.

Trước khi hợp nhất, đối chiếu kết quả với [ma trận nghiệm thu](BASELINE_AND_EVALUATION.md#8-ma-trận-cải-tiến-và-tiêu-chí-thành-công). Số liệu chưa thu để trống và ghi nguyên nhân trong báo cáo. Thay đổi độ tin cậy chấp nhận theo bất biến và tương thích, kèm chi phí latency/lock đã đo. Thay đổi performance chấp nhận khi phép so sánh tương đương đạt ngưỡng.

Khi thử CHECK/migration tùy chọn, xác minh có thể chạy với cả DB sạch và volume chứa dữ liệu trước khi cập nhật. Ở biến thể batch, tránh join-fetch collection cùng pagination làm sai page hoặc tải nhiều header vào heap. Đo tác động với nội dung response tương đương.
