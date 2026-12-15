# Kiểm thử tải ByteMe trên Kaggle CPU

Notebook T03 dựng ByteMe và MySQL trong cùng phiên Kaggle CPU. k6 gọi `localhost` trực tiếp. [Mở notebook](byteme_kaggle_benchmark.ipynb), [Manifest T01](../../docs/phase2/T01_BASELINE_MANIFEST.json).

## Chuẩn bị

1. Tạo dataset riêng tư tên `byteme-t01-510f641` từ ba tệp trong mục `local_kaggle_input` của manifest T01. Đưa cả `application.jar`, `schema.sql` và `seed.sql` vào thư mục gốc của dataset.
2. Tạo notebook riêng tư, nhập `byteme_kaggle_benchmark.ipynb` và gắn dataset bằng **Add Input**. Chọn **Accelerator None** và **Internet On**.
3. Chạy toàn bộ notebook. Khi metadata mount có tên khác, điền đường dẫn chính xác trong `DATASET_PATH`. Notebook dừng nếu sai dataset, sai checksum hoặc thấy thiết bị tăng tốc.

Các tệp T01 có checksum cố định. Notebook ghim Temurin 21.0.9+10, MySQL Community 8.4.13 và k6 1.8.0. Lượt chạy lưu phiên bản thực tế, SHA-256 binary, model CPU, quota CPU/RAM, hệ điều hành, cấu hình MySQL và ứng dụng. Java/MySQL/k6 chạy dưới dạng tiến trình Linux. Notebook có thể cài thư viện MySQL còn thiếu bằng apt. [Temurin](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.9%2B10), [MySQL](https://dev.mysql.com/doc/refman/8.4/en/binary-installation.html), [k6](https://github.com/grafana/k6/releases/tag/v1.8.0).

### Khôi phục bộ tệp T01 từ repo

Bộ gốc đã đo nằm trong dataset Kaggle riêng tư `khanhtoanle/byteme-t01-510f641` phiên bản 1. Thành viên được cấp quyền có thể lấy ba tệp từ dataset. Để dựng lại trên Windows với JDK 22.0.2 biên dịch đích Java 21, xuất đúng commit qua Git archive và giữ nguyên byte của SQL. Các checksum nguồn trong manifest áp dụng cho tệp giải nén từ archive.

```powershell
New-Item -ItemType Directory -Path target -Force | Out-Null
git archive --format=zip --output=target/t01-source.zip 510f6415b6af535ceec77213f0b0c7d5082123f7
Expand-Archive -LiteralPath target/t01-source.zip -DestinationPath target/t01-source
Push-Location target/t01-source
.\mvnw.cmd -B -ntp package -DskipTests '-Dproject.build.outputTimestamp=2026-11-06T16:38:44Z'
Pop-Location
```

Lấy `application.jar` từ `target/t01-source/target/`, hai SQL từ `target/t01-source/src/main/resources/db/` và so đủ ba SHA-256 trong manifest trước khi nạp. Đợt review 07/12/2026 đã dựng lại JAR với SHA-256 khớp bản trên Kaggle. Lệnh trên dùng để đóng gói, còn kết quả 90/90 bài test của T01 nằm trong manifest. [Dataset T01 riêng tư](https://www.kaggle.com/datasets/khanhtoanle/byteme-t01-510f641), [Manifest T01](../../docs/phase2/T01_BASELINE_MANIFEST.json).

## Thiết lập phép đo

| Profile | Lưu lượng và dữ liệu |
| --- | --- |
| `A` | Dataset T01 nguyên gốc, tỉ lệ dự kiến 1:1:1:1 cho list/search/cart/login, nghỉ 0,1 giây mỗi vòng. Ramp 30 giây lên 50, 60 giây lên 200, 60 giây lên 500 và 30 giây về 0. Giữ ngưỡng p95 < 500 ms, p99 < 1.200 ms và lỗi HTTP < 1%. |
| `A-steps` | Cùng dữ liệu và bốn API của A. Tăng theo sáu mức 5 → 10 → 20 → 50 → 100 → 200 VUs. Mỗi bậc có 5 giây chuyển tải và 120 giây giữ tải. |
| `B2-isolated` | 20 VUs cố định trong 120 giây. Mỗi VU có một tài khoản và một món fixture riêng. Mỗi vòng thêm một dòng giỏ, checkout và hủy đơn PENDING nếu đặt thành công. Nghỉ 0,1 giây. |
| `B2-shared` | Cùng luồng, thời lượng và số VUs của B2-isolated, với một món fixture dùng chung. Tồn đầu mỗi món là 5.000. |

Mỗi lần chạy profile khởi tạo DB mới. Trình tự là kiểm health, smoke một vòng, warm-up 60 giây với 20 VUs, chờ 15 giây và bắt đầu đo. Fixture B2 của smoke, warm-up và lượt đo có ID riêng và được tạo từ cùng một seed. B2 có thể ghi thêm request dọn dòng giỏ sau checkout thất bại. Mỗi request dọn giỏ có nhãn riêng. Snapshot cuối kiểm tồn cộng lượng đã đặt chưa hủy, đơn PENDING và số dòng giỏ còn lại của fixture đo.

B1 dành cho công việc phân tích một tối ưu truy vấn có mục tiêu và chưa thuộc notebook T03. Lượt mặc định giữ A, B2-isolated và B2-shared. A-steps chọn riêng khi đo ngưỡng chịu tải.

### Chạy đối chứng T10 khi có ứng viên

1. Build ứng viên từ commit đã chốt, chuẩn bị JAR/schema/seed và ghi SHA-256 của cả ba tệp. Giữ schema và seed của baseline khi cải tiến không cần thay đổi DDL. Nếu có migration đã duyệt, ghi rõ khác biệt và chứng minh dữ liệu đầu vào của workload tương đương.
2. Gắn dataset baseline và dataset ứng viên vào cùng notebook tương tác trên Kaggle CPU. Giữ một phiên máy và cùng mã k6. Với mỗi lượt, chọn `RUN_MODE`, điền `APPLICATION_COMMIT`, `DATASET_SLUG`, `DATASET_PATH` nếu cần và `EXPECTED_HASHES` cho đúng bộ tệp. Cấu hình mặc định trỏ tới T01. Lượt ứng viên dùng `RUN_MODE = "candidate"`.
3. Chạy lần lượt hai bản với cùng profile, lịch VU, warm-up và cách thu số liệu. Kiểm fingerprint CPU/runtime, phiên bản notebook, SHA-256 của workload và seed, các biến MySQL và cấu hình JVM trước khi tính chênh lệch. Đối chiếu image Kaggle nếu manifest có ghi. Giữ thư mục output riêng cho mỗi lượt. Nếu Kaggle đổi máy, chạy lại cả cặp. Luân phiên thứ tự baseline và candidate, báo số cặp thực tế cùng độ dao động.

[Quy trình đánh giá và ngưỡng nghiệm thu](../../docs/phase2/BASELINE_AND_EVALUATION.md).

### Đo ngưỡng chịu tải theo bậc

Chọn `PROFILES = ("A-steps",)` ở ô cấu hình để chỉ chạy bài này. Sau lượt warm-up chung, giữ mỗi bậc trong 120 giây. Dùng 30 giây đầu để ổn định, nhận mẫu khi request bắt đầu trong 75 giây tiếp theo và dành 15 giây còn lại cho các request đang xử lý. Mỗi bậc được tính riêng, với cùng thứ tự API và 0,1 giây nghỉ như A. [Ngữ cảnh thời gian của k6](https://grafana.com/docs/k6/latest/javascript-api/k6-execution/).

Một bậc đạt khi p95 < 500 ms, p99 < 1.200 ms và lỗi HTTP < 1%. `measured/capacity.json` ghi số mẫu, request thành công/giây, độ trễ, tỷ lệ lỗi, VUs quan sát, mức đạt cao nhất và mức trượt đầu tiên trong danh sách. Các bậc chưa thử vẫn chưa có số liệu. Để so sánh sau cải tiến, dùng lại cấu hình và đo theo cặp với cùng dấu vân tay CPU/runtime.

### Đo tải theo phiên mua hàng

[Kịch bản tải theo phiên](mixed_session.js) gọi cùng bốn API như bài giữ tải gốc. Mỗi người dùng ảo đăng nhập đầu phiên, rồi dùng JWT nhận được để xem giỏ trong 15 vòng duyệt. Mỗi vòng xem danh sách món, tìm món, xem giỏ và nghỉ 0,1 giây. Lượt đo dùng ba tài khoản khách hàng đang hoạt động trong dữ liệu mẫu và chia luân phiên cho người dùng ảo. Mỗi người dùng ảo giữ JWT của phiên mình.

Sau khi nạp dữ liệu mẫu, giới hạn tiến trình Java ở cùng 4 lõi CPU giữa các lượt. Đặt `DEMO_PASSWORD` theo seed và chạy từ thư mục gốc. Lượt đo mặc định tăng lên 50 người dùng ảo trong 5 giây, giữ tải trong 120 giây và lấy mẫu từ 75 giây ổn định như bài gốc.

```powershell
New-Item -ItemType Directory -Path target/mixed-session -Force | Out-Null
k6 run -e PHASE=smoke -e SUMMARY_PATH=target/mixed-session/smoke.json kaggle/script/mixed_session.js
if ($LASTEXITCODE -ne 0) { throw 'Smoke test thất bại' }
k6 run -e PHASE=warmup -e SUMMARY_PATH=target/mixed-session/warmup.json kaggle/script/mixed_session.js
if ($LASTEXITCODE -ne 0) { throw 'Warm-up thất bại' }
Start-Sleep -Seconds 15
k6 run -e SUMMARY_PATH=target/mixed-session/summary.json `
    --out csv=target/mixed-session/measured.csv kaggle/script/mixed_session.js
```

Tổng hợp các yêu cầu gắn nhãn `capacity_vus=50` trong CSV. Lượt đăng nhập đầu mỗi phiên được tính vào độ trễ và tỷ lệ lỗi nếu bắt đầu trong cửa sổ đo. Lượt đăng nhập kiểm tra dữ liệu trước khi chạy có tên `setup_login`. So sánh bản Phase 2 gốc (`19a6291`) và bản có Cache-Aside trong từng kịch bản với cùng cấu hình máy, dữ liệu, nhịp nghỉ và hạn mức đăng nhập dành cho môi trường kiểm tải.

## Kết quả cần lưu

Tải thư mục `byteme-t03-…` từ **Output** của đúng phiên bản notebook. V1 chứa A và hai profile B2. V2 chứa A-steps. Chủ notebook hoặc thành viên được cấp quyền có thể lấy CSV, log và summary bằng Kaggle CLI.

```powershell
kaggle kernels output khanhtoanle/byteme-t03-cpu-baseline/1 -p target/phase2/kaggle-v1
kaggle kernels output khanhtoanle/byteme-t03-cpu-baseline/2 -p target/phase2/kaggle-v2
```

JSON trong Git lưu kết quả, tham chiếu phiên bản và checksum artifact đo. Nếu cần khôi phục mã đã chạy, dùng `kaggle kernels pull` với cùng mã phiên bản như trên. SHA-256 của notebook trong JSON là dấu vân tay tại thời điểm nộp lượt đo. Nội dung thô được lưu ở Kaggle và trong bản tải cục bộ. [Kết quả A và B2](../results/phase2-baseline/baseline.json), [Kết quả A-steps](../results/phase2-baseline/capacity-steps.json).

- `manifest.json` ghi commit, checksum dataset, môi trường, fingerprint và thông số workload.
- `run-index.json` ghi các profile đo đã hoàn tất. Mỗi thư mục profile có log ứng dụng, cấu hình và thống kê MySQL trước/sau.
- Các thư mục `smoke/`, `warmup/`, `measured/` có `metrics.json`, summary gốc của k6, CSV thô nén sau lượt đo và mẫu CPU/RSS theo tiến trình mỗi giây. Workload A lưu thêm biểu đồ trong `measured/`.
- Đọc `workload_http` cho request workload. `setup_http` ghi đăng nhập chuẩn bị. `all_http` gồm cả hai. RPS dùng thời lượng thực do k6 ghi nhận. Request thành công dùng mã HTTP kỳ vọng của từng route. Các ngưỡng lịch sử dùng metric gốc của k6 và được báo riêng.
- Nếu vượt ngưỡng A, notebook vẫn lưu lượt đo và ngưỡng không đạt. Thiếu route, sai setup, tiến trình dừng ngoài kịch bản hoặc lỗi công cụ sẽ làm lượt đo bị đánh dấu lỗi và dừng. Các lỗi HTTP theo kịch bản B2 đi vào báo cáo của lượt đo.

Các bản SQL trong `kaggle/dataset/` tiếp tục là bản nguồn tham chiếu. Bộ JAR và SQL dùng trong T03 đến từ artifact đã kiểm của T01. [Số liệu lịch sử Phase 1](../results/phase1-baseline/README.md).
