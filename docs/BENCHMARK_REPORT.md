# ByteMe — Kiểm thử tải trước và sau cải tiến

## 1. Phase 1 đã đo gì?

Bản trước cải tiến (`510f641`) được đo bằng k6 trên Kaggle với 4 vCPU. Mỗi kịch bản có một lượt đo ngày 07/12/2026. A và B2 chạy trên một máy, còn A-steps chạy trên máy khác. [Cấu hình và kết quả T03](phase2/BASELINE_AND_EVALUATION.md#baseline-t03-trên-kaggle-cpu)

### Bài A — Tăng tải liên tục

Trong 3 phút, k6 tăng dần tới 500 người dùng ảo rồi giảm về 0. Mỗi người lần lượt xem món, tìm món, xem giỏ và đăng nhập, sau đó lặp lại.

**Kết quả.** Lỗi HTTP bằng **0%**, nhưng p95 lên tới **10,17 giây** so với mục tiêu **0,50 giây**. p95 là thời gian mà 95% yêu cầu hoàn tất trong đó. [Kết quả bài A](phase2/BASELINE_AND_EVALUATION.md#baseline-t03-trên-kaggle-cpu)

### Bài A-steps — Giữ từng mức tải

Chạy lại bốn thao tác trên ở các mức 5, 10, 20, 50, 100 và 200 người dùng ảo. Giữ mỗi mức trong 2 phút.

| Người dùng ảo | Yêu cầu thành công/giây | p95 | Kết quả |
| ---: | ---: | ---: | --- |
| 20 | 152,43 | 425 ms | **Mức cao nhất đã thử và đạt** |
| 50 | 152,59 | 1.142 ms | **Mức đầu tiên đã thử và trượt** |

Từ 20 lên 50 người dùng, hệ thống xử lý gần như cùng số yêu cầu mỗi giây, còn p95 tăng gần ba lần. Ngưỡng của A và A-steps là p95 dưới 500 ms, p99 dưới 1.200 ms và lỗi HTTP dưới 1%. [Kết quả đầy đủ theo mức tải](phase2/BASELINE_AND_EVALUATION.md#ngưỡng-chịu-tải-theo-bậc-trên-kaggle-cpu)

### Bài B2 — Đặt và hủy đơn cùng lúc

Trong 2 phút, 20 khách liên tục thêm món vào giỏ, đặt đơn rồi hủy nếu đặt thành công. Hai lượt chỉ khác cách chọn món.

| Cách chọn món | Lượt đặt thành công/giây | Tồn kho cuối lượt |
| --- | ---: | --- |
| Mỗi khách một món riêng | 91,80 | Khớp |
| Cả 20 khách đặt cùng một món | 19,14 | **Thiếu 218 suất** |

Ở lượt dùng chung món, kho phải còn **4.579 suất** sau khi tính các đơn chưa hủy. Thực tế chỉ còn **4.361 suất**. Lượt này có **4.405 phản hồi `409`** do xung đột cập nhật, trong đó **3.969** xảy ra lúc đặt đơn. [Kết quả B2](phase2/BASELINE_AND_EVALUATION.md#baseline-t03-trên-kaggle-cpu)

## 2. Vấn đề và hướng cải tiến

| Vấn đề | Hướng cải tiến dự kiến |
| --- | --- |
| **Kiểm mật khẩu bằng BCrypt chi phối CPU ở luồng đăng nhập.** Trong bài A, Java dùng trung bình 3,78 trên 4 lõi và p95 đăng nhập là 12,21 giây. Khi tách riêng đăng nhập trên máy local, BCrypt xuất hiện trong **99,66% mẫu thực thi Java có luồng đăng nhập**. | **Theo dõi hồi quy đăng nhập.** Đo lại bài A với cùng tần suất đăng nhập và cấu hình xác thực. |
| **Trang 100 đơn chạy 102 câu `SELECT`.** Bài B1 xác nhận MySQL chạy 1 truy vấn lấy trang, 1 truy vấn đếm tổng và 1 truy vấn lấy dòng món cho từng đơn (N+1). | **Nạp chi tiết theo lô (Batch Fetching).** Sau khi lấy trang đơn, dùng một truy vấn lấy dòng món cho cả trang. [Kết quả B1 sau cải tiến](#4-kết-quả-b1-sau-batch-fetching). |
| **Hai khách cùng đặt được suất cuối trong ca R1.** Bài B2 dùng chung món còn ghi thêm **22.910 lượt chờ khóa hàng**, so với **0** ở bài mỗi khách một món riêng. | **Khóa hàng trong MySQL trước khi đọc để cập nhật.** Giữ các thao tác trong cùng giao dịch và lấy khóa theo thứ tự cố định. Chạy lại R1 để kiểm chỉ một đơn được tạo và B2 để đo ảnh hưởng khi có tải. |
| **Quy tắc đổi trạng thái nằm ở nhiều chỗ.** `OrderService` vừa quyết định đơn được chuyển sang trạng thái nào, vừa xử lý hoàn kho. | **Dùng State dạng bảng.** Đưa quy tắc chuyển trạng thái vào `OrderTransitionPolicy` để thử sửa một quy tắc và kiểm thử riêng phần quyết định. |

[Số đo CPU và API](../kaggle/results/phase2-baseline/baseline.json#L196) · [Đếm truy vấn SQL](phase2/BASELINE_AND_EVALUATION.md#chẩn-đoán-sql-cục-bộ) · [Quy ước khóa và thiết kế Phase 2](phase2/IMPLEMENTATION_PLAN.md#2-nhiệm-vụ-theo-giai-đoạn)

### Đo bổ sung trên bản Phase 1

Ngày 13/12/2026, chạy lại JAR `510f641` đã đối chiếu SHA-256 với T01. Máy đo dùng Windows 11, Core i7-12700H, Java 22.0.2, MySQL 8.4.13 trong Docker và k6 1.8.0. Mỗi lượt tải riêng làm nóng 60 giây ở 20 người dùng ảo, chờ 15 giây rồi đo 120 giây ở 50 người dùng ảo. Mỗi người dùng ảo nghỉ 0,1 giây giữa hai lượt gọi. [Mốc JAR T01](phase2/T01_BASELINE_MANIFEST.json)

**Đăng nhập riêng.** Với 50 người dùng ảo trong 120 giây, API `POST /api/auth/token` có **23.615 yêu cầu thành công**, khoảng **196,49 yêu cầu/giây**, p95 **213,95 ms** và p99 **257,91 ms**. JFR ghi **24.998 mẫu** ngăn xếp thực thi Java có luồng đăng nhập, gồm **24.913** mẫu BCrypt và **71** mẫu đi qua bước ký JWT. Tỷ lệ 99,66% tính trên số mẫu JFR.

**Danh sách đơn riêng (B1).** Tài khoản nhân viên gọi trang đầu, luân phiên yêu cầu 20 và 100 đơn. Seed gốc chỉ có 5 đơn thuộc hàng chờ, nên hai cỡ trang trả cùng số đơn. Bộ dữ liệu thử lớn có 1.000 đơn, trong đó 500 đơn thuộc hàng chờ. Hai lượt đều có **0 lỗi HTTP**.

| Dữ liệu | Đơn thực trả mỗi trang | `SELECT` mỗi lượt | p95 | p99 |
| --- | ---: | ---: | ---: | ---: |
| Seed gốc, cỡ trang 20 hoặc 100 | 5 | 7 | 21,76–21,81 ms | 26,17–26,42 ms |
| 1.000 đơn, cỡ trang 20 | 20 | 22 | 71,47 ms | 81,73 ms |
| 1.000 đơn, cỡ trang 100 | 100 | **102** | **260,92 ms** | 282,90 ms |

Số `SELECT` được đếm bằng MySQL Performance Schema với từng yêu cầu đơn lẻ, tách khỏi lượt đo độ trễ. Khi đối chứng Phase 2, so cùng cỡ trang trên cùng bộ dữ liệu.

**Hai khách đặt suất cuối (R1).** Cho hai giao dịch checkout thật cùng đọc tồn khi còn 1 suất, rồi điều phối thứ tự commit. Trong cả **30/30 lượt theo lịch này**, hai đơn đều được lưu, tổng lượng đặt là **2 suất** và kho còn **0**. Đây là một ca tái hiện có chủ đích. B2 ghi nhận sai lệch cuối lượt trong bài đặt và hủy liên tục. [Kịch bản R1](phase2/BASELINE_AND_EVALUATION.md#6-kịch-bản-tin-cậy-trên-mysql-84)

**Vòng đời đơn.** Bộ `OrderServiceTest` hiện tại đạt **10/10 bài**, gồm kiểm 60 tổ hợp chuyển trạng thái của nhân viên. Đây là mốc hành vi Phase 1. Ca M1 sẽ đo phạm vi sửa một quy tắc khi đã có `OrderTransitionPolicy` ở Phase 2. [Ca M1](phase2/BASELINE_AND_EVALUATION.md#7-kịch-bản-dễ-sửa-và-chi-phí-thay-đổi)

Tóm tắt k6, mẫu thực thi JFR, kết quả đếm SQL và log kiểm thử nằm trong `target/phase1-diagnostics/` trên máy đo.

## 3. Đối chiếu Phase 2 tại `3361c98`

**Commit `3361c98` đã sửa luồng đặt và hủy đơn bằng khóa hàng MySQL.** Bảng dưới ghi kết quả ở đúng commit đó. Mục 4 ghi kết quả đo sau khi bổ sung Batch Fetching. [Luồng checkout](../src/main/java/org/example/service/OrderService.java#L35)

| Bài kiểm tra | Phase 1 tham chiếu | Tiêu chí Phase 2 | Kết quả tại `3361c98` |
| --- | --- | --- | --- |
| **R1 · Hai khách đặt suất cuối** | 30/30 lượt tạo 2 đơn cho 1 suất. | Mỗi lượt chỉ tạo **1 đơn**, tồn cuối **0**. Lặp ít nhất 30 lượt. | **Đạt 60/60 lượt.** Khách đặt sau nhận `INSUFFICIENT_STOCK` và giữ nguyên giỏ. |
| **B2 · Nhiều khách đặt cùng món** | Thiếu **218 suất** ở T03 trên Kaggle. | **Sai lệch tồn bằng 0** sau khi tính đơn chưa hủy. Báo thêm p95 checkout, số đơn thành công/giây, lỗi `409` và chờ khóa. | **Đạt về tồn kho trong cặp cục bộ.** Chi tiết ở bảng dưới. |
| **B1 · Batch Fetching** | Trang 100 đơn dùng **102 `SELECT`**, p95 **260,92 ms**. | **Tối đa 3 `SELECT`** cho mỗi trang có dữ liệu. **p95 trang 100 giảm ít nhất 20%** so với lượt Phase 1 đo cùng cặp. Kiểm cùng nội dung, thứ tự và phân quyền. | **Chưa đạt.** Đếm lại vẫn có **22 `SELECT`** cho 20 đơn và **102 `SELECT`** cho 100 đơn. |

### Đo đối chứng B2 trên máy cục bộ

Hai bản chạy lần lượt trên cùng máy, mỗi bản dùng một MySQL 8.4.13 mới. B2 dùng 20 người dùng ảo, 60 giây làm nóng và 120 giây đo. Số so sánh lấy từ một cặp cục bộ, cùng seed và kịch bản.

| Chỉ số B2 món chung | Phase 1 `510f641` | Phase 2 `3361c98` |
| --- | ---: | ---: |
| Sai lệch tồn sau khi tính đơn chưa hủy | Thiếu 163 suất | **0** |
| Phản hồi `409` trên tổng yêu cầu tải | 4.237/17.665 | **0/10.476** |
| Đơn đặt thành công/giây | 16,15 | **28,44** |
| p95 của lượt đặt thành công | 199,75 ms | **324,28 ms** |
| Lượt chờ khóa hàng | 21.129 | 10.454 |

p95 của lượt đặt thành công tăng khoảng **62%**. Thông lượng HTTP thành công chung giảm từ **110,23 xuống 85,33 yêu cầu/giây**. B2 gửi thêm yêu cầu dọn giỏ khi đặt thất bại, nên tỷ lệ yêu cầu giữa các API thay đổi theo kết quả checkout. [Đối chứng T10 trên Kaggle](#5-đối-chứng-t10-trên-kaggle-cpu)

### Vòng đời đơn và tải chung

**State dạng bảng đã có trong mã.** `OrderTransitionPolicy` đã được gọi trong luồng hủy và chuyển trạng thái. Ma trận quy tắc và ArchUnit đều đạt. Ca M1 còn chờ số đo về phạm vi và thời gian sửa quy tắc. [Policy](../src/main/java/org/example/service/OrderTransitionPolicy.java#L12) · [Ma trận kiểm thử](../src/test/java/org/example/OrderTransitionPolicyTest.java#L12)

**Tải chung.** Mục 5 ghi cặp A và A-steps trên Kaggle giữa Phase 1 và `19a6291`. [Kết quả T10](#5-đối-chứng-t10-trên-kaggle-cpu)

Log Maven, phép đếm SQL B1 và số đo B2 cục bộ nằm trong `target/phase2-current-3361c98/` trên máy đo.

## 4. Kết quả B1 sau Batch Fetching

`GET /api/orders` phân trang đơn trước, nạp dòng món cho cả trang bằng một truy vấn và đếm tổng số đơn. Mã ráp các dòng món theo ID đơn, giữ thứ tự và tính tổng từ giá lưu lúc đặt. [Luồng đọc sau cải tiến](../src/main/java/org/example/service/OrderService.java#L79)

Đo theo cặp JAR Phase 1 `510f641` và bản `3361c98` có Batch Fetching trên cùng máy Windows, Java 22.0.2, MySQL 8.4.13 và k6 1.8.0. Mỗi bộ dữ liệu chạy một lượt mỗi bản. Làm nóng 60 giây với 20 người dùng ảo, chờ 15 giây, rồi đo 120 giây với 50 người dùng ảo. Tài khoản nhân viên luân phiên gọi trang đầu cỡ 20 và 100, nghỉ 0,1 giây giữa hai lần gọi.

| Dữ liệu | Cỡ trang | `SELECT` trước → sau | p95 trước → sau |
| --- | ---: | ---: | ---: |
| Seed gốc, trả 5 đơn | 20 | 7 → 3 | 19,52 → 13,94 ms |
| Seed gốc, trả 5 đơn | 100 | 7 → 3 | 19,63 → 13,98 ms |
| 1.000 đơn, trả đủ trang | 20 | 22 → 3 | 72,54 → 17,57 ms |
| 1.000 đơn, trả đủ trang | **100** | **102 → 3** | **245,14 → 19,75 ms** |

**Đạt cả hai tiêu chí B1.** Mọi trang có dữ liệu trong phép kiểm dùng **3 `SELECT`**, trang rỗng dùng 2. p95 của trang thực trả 100 đơn giảm **91,94%**, vượt mục tiêu 20%. Với bộ 1.000 đơn, p99 trang 100 giảm từ **326,64 xuống 24,48 ms**. Thông lượng chung của bài này tăng từ **223,95 lên 434,95 yêu cầu thành công/giây** và cả hai bản có 0 lỗi HTTP.

Phép đếm SQL dùng MySQL Performance Schema trên yêu cầu riêng lẻ. Cả 18 phản hồi đối chiếu đều khớp về nội dung, thứ tự, bộ lọc, phân trang và phạm vi đơn của khách. Maven đạt 116/116 bài, gồm bài kiểm số truy vấn trang có dữ liệu và trang rỗng. Số liệu và thông tin bản chạy nằm trong `target/b1-batch-fetch/paired/` trên máy đo. [Kiểm thử SQL và nội dung trang](../src/test/java/org/example/OrderIntegrationTest.java#L187)

## 5. Đối chứng T10 trên Kaggle CPU

Ngày 13/12/2026, đo Phase 1 `510f641` và Phase 2 `19a6291` trong **cùng một phiên Kaggle CPU**, Intel Xeon 2,20 GHz với 4 vCPU. Đủ **một cặp hợp lệ cho mỗi kịch bản**. Hai bản dùng cùng schema, seed, k6 và lịch tải. Số liệu loại yêu cầu đăng nhập ở bước chuẩn bị. [Notebook T10, phiên bản 1](https://www.kaggle.com/code/khanhtoanle/byteme-t10-19a6291-paired)

| Kịch bản | p95 trước → sau | p99 trước → sau | Yêu cầu thành công/giây | Lỗi HTTP |
| --- | ---: | ---: | ---: | ---: |
| **A** | 7,93 → 7,96 giây | 10,59 → 9,50 giây | 110,50 → 110,76 | 0% → 0% |
| **B2-isolated** | 38,10 → 40,13 ms | 47,66 → 51,81 ms | 331,20 → 328,86 | 0% → 0% |
| **B2-shared** | 147,17 → 148,40 ms | 214,49 → 172,98 ms | 185,44 → 152,10 | 22,19% → 0% |

**A-steps.** Cả hai bản đạt ở **5 và 10 người dùng ảo**, trượt từ bậc **20** trở lên. Ở bậc 20, p95 là **583,34 → 581,18 ms**, vượt ngưỡng 500 ms. Tất cả các bậc đều có 0% lỗi HTTP.

| Kịch bản | Sai lệch tồn | HTTP `409` | Đơn đặt thành công/giây | p95 đặt đơn thành công |
| --- | ---: | ---: | ---: | ---: |
| **B2-isolated** | 0 → 0 suất | 0 → 0 | 110,40 → 109,62 | 40,98 → 42,75 ms |
| **B2-shared** | **Thiếu 458 → 0 suất** | **6.458 → 0** | **31,89 → 50,70** | 84,70 → 164,19 ms |

**Kết luận để trình bày.** Phase 2 giữ đúng tồn khi nhiều khách cùng đặt một món và xử lý thêm **59% đơn thành công mỗi giây**. Đổi lại, p95 của lượt đặt thành công tăng khoảng **94%**. Thông lượng HTTP chung ở B2-shared giảm **18%**, vượt mốc rà soát 10%. Phase 1 có thêm 5.801 yêu cầu dọn giỏ sau khi đặt thất bại, nên cần đọc chỉ số này cùng số đơn thành công. Bài A vẫn trượt ngưỡng độ trễ và mức tải đạt của A-steps vẫn là **10 người dùng ảo**. Batch Fetching được đánh giá bằng B1 ở mục 4.

Manifest, tám lượt đo và dữ liệu thô nằm trong `target/t10-19a6291/output-v1/`. Bảng đủ sáu bậc A-steps và phép tính chênh lệch nằm trong `target/t10-19a6291/analysis/comparison.json` trên máy đo.
