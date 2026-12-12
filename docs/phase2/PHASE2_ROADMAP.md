# Roadmap kiến trúc ByteMe — Phase 2

## 1. Phạm vi đã chọn

Giữ monolith phân tầng và API hiện tại. Ưu tiên đảm bảo trạng thái đơn, tồn và giỏ có kết quả tương đương một thứ tự giao dịch hợp lệ. Tách quy tắc vòng đời vào một policy nhỏ. Lấy baseline trước thay đổi và đo lại trên cùng Kaggle CPU. Mở tối đa một tối ưu đọc khi có căn cứ thực nghiệm.

| Ưu tiên | Vấn đề | Giải pháp được chọn | Kiến trúc hoặc pattern | Thuộc tính | Độ phức tạp |
| --- | --- | --- | --- | --- | --- |
| Bắt buộc · P2-01 | Hai checkout hoặc cập nhật giỏ/kho có thể dùng dữ liệu đã cũ | Guard User cho mọi ghi giỏ và checkout. Khóa Food theo PK trước thao tác giữ/hoàn, và dùng cùng cơ chế với Admin | Layered giữ transaction, pessimistic locking | Nhất quán, tin cậy | Cao, khoảng 3–4 ngày-người |
| Bắt buộc · P2-02 | Hai transition có thể cùng vượt guard và hoàn kho | Khóa Order trước đọc trạng thái, rồi lock Food theo ID khi hủy. Dùng cùng entry point cho confirm/update/cancel | Transactional service, pessimistic locking | Nhất quán, tin cậy | Trung bình, khoảng 1–2 ngày-người |
| Bắt buộc · P2-03 | Quy tắc vòng đời trộn với orchestration, side effects và API | Tách một bảng chuyển trạng thái thuần, giữ hiệu ứng trong transaction. Bảo vệ bằng ArchUnit | Máy trạng thái hữu hạn dạng bảng | Dễ sửa, dễ kiểm thử | Thấp, khoảng 1–2 ngày-người |
| Bắt buộc · P2-04 | Báo cáo cũ thiếu cấu hình đối chứng, chưa khoanh vùng nguyên nhân | Đo cặp baseline và candidate trên cùng Kaggle CPU. Giữ workload gốc và đo bổ sung lock/query khi cần | Đo ghép cặp, profiling theo endpoint, SQL và runtime | Khả năng đánh giá, hiệu năng | Trung bình, khoảng 3–4 ngày-người, phụ thuộc cấp phiên Kaggle |
| Nếu đủ thời gian · P2-05 | Chi phí tải dòng đơn đã thấy trong SQL; tác động latency chưa có số đo | Ưu tiên thử nạp dòng theo tập order ID nếu B1 xác nhận tác động của N+1. Nếu profiler chỉ ra catalog mới là nơi đáng sửa, chọn một thay đổi catalog tương đương và đo riêng | Batch fetch sau phân trang hoặc truy vấn có bằng chứng | Hiệu năng | Trung bình, khoảng 2–3 ngày-người sau pilot |

Dự kiến phần bắt buộc khoảng **10–14 ngày-người**, gồm 2 ngày-người cho regression harness và tổng hợp. Các hạng mục đo và thử nghiệm có thể song song với nhau trên cùng mốc mã, còn P2-02 cần phụ thuộc cơ chế Food ở P2-01. [Phân tích và bằng chứng](ARCHITECTURE_ASSESSMENT.md), [Danh sách task](IMPLEMENTATION_PLAN.md).

## 2. Lý do và điều kiện chọn

- **P2-01** bảo vệ hai tài nguyên cùng thay đổi trong checkout. Có rủi ro nghiệp vụ dù tất cả API tuần tự vẫn đúng. Guard theo User xử lý cả người chưa có giỏ. Khóa Food bảo toàn snapshot tên/giá, kiểm ACTIVE và tồn từ cùng trạng thái. Thực hiện khóa trước đọc cần quyết định. Dùng rollback hiện có như điểm tựa.
- **P2-02** khóa ở cấp Order trước khi kiểm trạng thái, xác nhận hoặc hoàn kho. Sửa chỉ riêng `releaseStock` sẽ vẫn cho phép hai giao dịch vượt guard vòng đời. R4/R5 cho biết dịch vụ thực sự bảo vệ cả metadata lẫn tồn.
- **P2-03** tận dụng bước chỉnh vòng đời để đưa ma trận hợp lệ ra khỏi mã điều phối. Mức đầu tư là một lớp thuần và test, kịch bản M1 đo được phần tác động của một thay đổi nghiệp vụ.
- **P2-04** cần thiết vì báo cáo lịch sử có p95/p99 cao nhưng thiếu số liệu theo route và fingerprint. T01 xác nhận 90/90 test cục bộ. T03 đã ghi các lượt tham chiếu trên Kaggle CPU từ commit T01. T10 chạy đối chứng với ứng viên trên cùng môi trường.
- **P2-05** chọn nhiều nhất một ứng viên khi cùng lúc có số đo query, profiler và workload nhắm đúng endpoint. Nếu p95/p99 không cải thiện hoặc độ biến thiên che khuất chênh lệch, bỏ ứng viên và giữ hồ sơ thử nghiệm.

[Kiểm thử R1–R12, M1 và tiêu chí hiệu năng](BASELINE_AND_EVALUATION.md).

## 3. Các giai đoạn triển khai

| Giai đoạn | Mục tiêu, phạm vi và quyết định | Việc làm, kiểm thử và phép đo | Kết quả và rủi ro |
| --- | --- | --- | --- |
| S0 · Khóa baseline | Freeze HEAD, OpenAPI và fixture. Phần benchmark dùng `kaggle/script`, SQL nguồn, chính sách đo ở tài liệu. | Chạy suite MySQL/ArchUnit, bổ sung lịch kiểm thử concurrent tại baseline, ghi thứ tự/commit. Chuẩn bị Kaggle CPU manifest và chạy baseline A, B2 và A-steps. B1 dùng khi chuẩn bị tối ưu đọc. | Baseline chức năng và kết quả ghép cặp có điều kiện tái lập. Phải xử lý thiếu quyền notebook hoặc package thay đổi. |
| S1 · Giỏ, tồn và Admin | Bổ sung lock PK tại `UserRepository`, `FoodRepository`, dùng từ `CartService`, `FoodService` và `OrderService.create`. Giữ thứ tự dòng trả về, DTO và hợp đồng. | Chốt FK/flush/locking read, sửa từng đường ghi, chạy R1–R3/R6–R7/R9–R12 và suite. B2 quan sát lock overhead trong khi làm candidate. | Giỏ giống một thứ tự tuần tự, trừ đúng tồn, rollback. Nguy cơ deadlock, chờ lock, Admin ghi tồn tuyệt đối từ UI cũ. |
| S2 · Vòng đời đơn | Lock trong `OrderRepository`; `OrderService.cancel/confirm/updateStatus` dùng chung quy ước. Tách `OrderTransitionPolicy` sau khi hành vi có test khóa. | R4/R5/R8–R10, test ma trận, M1, ArchUnit, xác minh error code/no-write các đường từ chối. Chạy B2 và so với baseline cuối giai đoạn. | Một transition thắng theo thứ tự hợp lệ, hoàn kho một lần. Nguy cơ đổi precedence của validation/ownership hoặc hình dạng snapshot. |
| S3 · Đánh giá và chốt | Chạy lại A, B2 và A-steps trên cấu hình đã chốt, chạy lại cả baseline nếu cần ghép cặp trong phiên mới. B1 chỉ khi cần phân tích route cụ thể. Nếu P2-05 vượt điều kiện, thử commit riêng. | So sánh độ trễ, successful RPS, lỗi, SQL/CPU/memory/lock wait, giữ raw. Chạy lại 90 bài baseline và regression mới. Tổng hợp M1, cập nhật docs và OpenAPI nếu contract thay đổi có chủ đích. | Có bằng chứng cải tiến tin cậy và modifiability. Hiệu năng công bố theo từng profile và điều kiện. Nhiễu/cạn quota có thể buộc đo cả cặp ở phiên mới. |

Thực hiện S0 trước sửa ứng viên để giữ chứng cứ gốc. Chạy phần S0 về Kaggle và MySQL song song nếu có người và tài nguyên. Có thể chuẩn bị ma trận thuần khi S1 đang làm, và tích hợp policy sau khi lock Order được kiểm. Giữ mỗi thay đổi có một commit dễ review, và mọi thay đổi hiệu năng tùy chọn là phép đo riêng khỏi tập sửa reliability.

## 4. Ngoài phạm vi đợt này

| Hạng mục | Lý do | Điều kiện xem lại |
| --- | --- | --- |
| Viết lại sang Hexagonal toàn hệ thống, đổi package theo nghiệp vụ hoặc microservices | Auth đã có adapter. Điểm nghẽn chính là quy tắc transaction, trong khi chuyển toàn bộ package hoặc dịch vụ làm tăng chi phí và phạm vi regression. | Nhiều đội hoặc adapter cần đổi độc lập, ranh giới module đặt ra rõ và có test. |
| Thêm Redis/cache, async event, CQRS hoặc outbox cho giữ/hoàn kho | Chưa có bằng chứng lợi ích. Dữ liệu tồn và trạng thái cần thống nhất khi trả response. Cache cần bài toán invalidation. | Profile chỉ ra dữ liệu đọc ổn định/tốn chi phí, hoặc có consumer sự kiện/nhu cầu tích hợp. |
| FULLTEXT, đổi search substring thành token, phân trang bắt buộc trên API cũ | Khác ngữ nghĩa search và hợp đồng mảng, đặc biệt với tiếng Việt. | Có yêu cầu sản phẩm và bộ kiểm tra search đại diện, hoặc dùng phân trang opt-in sau đo. |
| Idempotency key cho checkout hoặc version/ETag cho Admin | Giải quyết retry nghiệp vụ và ghi số liệu từ UI cũ. Chúng có hợp đồng/persistence riêng. | Có dữ liệu về retry sau mất phản hồi hoặc Admin thường xuyên cập nhật từ snapshot cũ. |
| Tối ưu BCrypt/limiter, đổi DB pool hoặc hệ thống bảo mật diện rộng | Chưa xác nhận nút thắt. Việc này có thể tác động đến đặc tính bảo mật và workload hợp lệ. | JFR, Hikari hoặc hệ thống nhiều instance cho thấy một vấn đề cụ thể, có test và tiêu chí riêng. |
| Thêm DDL diện rộng hoặc bật SERIALIZABLE toàn ứng dụng | Khóa chọn lọc có thể xử lý phạm vi đã chứng minh với ít thay đổi. | Bổ sung migration có kiểm kê dữ liệu nếu chốt một chỉ mục hoặc ràng buộc cụ thể. |

## 5. Kết quả kỳ vọng và điều kiện bàn giao

1. **Độ tin cậy.** R1–R12 xác minh bất biến kho/đơn/giỏ và lỗi tương thích với trước. Rollback và snapshots đạt. Ghi mọi deadlock, wait, timeout và hành vi retry trên bản ứng viên.
2. **Dễ sửa.** Ma trận policy chạy độc lập và ArchUnit chặn ghép phụ thuộc. Thay đổi cạnh trong M1 đo bằng diff, thời gian, coupling vào mock và mức ảnh hưởng tới transaction.
3. **Hiệu năng.** Baseline HEAD và Phase 2 có cùng thông số CPU đã kiểm chứng, workload và dữ liệu. Báo p95/p99, successful throughput, failure rate, variation và phần thiếu. A-steps ghi thêm mức VU đạt cao nhất. Nếu chỉ hoàn thành phần reliability, kết luận hiệu năng là kết quả guardrail của cùng tải.
4. **Tương thích.** Giữ endpoint, shape JSON, quy tắc trạng thái/owner/roles, cơ chế checkout/cancel và trả lỗi nghiệp vụ hiện tại. `409 CONCURRENT_UPDATE` theo handler sẵn có cần kiểm trong điều kiện lỗi khóa thật. Các kịch bản thử thay đổi luật (M1) nằm ngoài hành vi bàn giao.
