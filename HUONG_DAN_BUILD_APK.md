# FaceMatch Offline — Gói dự án Android APK (CPU & RAM Offline)

Gói dự án này tích hợp sẵn:
- **2 model InsightFace**: `buffalo_l` (326 MB — Tiêu chuẩn mạnh) và `antelopev2` (407 MB — Chính xác ưu tiên)
- **Tải 1 lần, lưu vĩnh viễn**: lưu vào `context.filesDir/models/`, sử dụng hoàn toàn offline sau khi tải
- **10 ô tham chiếu trên + 5 ô kiểm tra dưới**: so sánh từng cặp bằng cosine similarity
- **Chỉ dùng CPU & RAM**: dùng `com.microsoft.onnxruntime:onnxruntime-android` CPU Execution Provider (không gọi GPU/NNAPI)
- **Chạy nền**: `MatchForegroundService` (đã bật) + `WakeLock` (đã bật)

## Cách xuất file `.apk` nhanh nhất (không cần cài Android Studio)
1. Giải nén file `.zip` này và đẩy lên một repository GitHub mới (có thể để Private).
2. Mở tab **Actions** trên GitHub → chọn workflow **Build Android APK** → bấm **Run workflow**.
3. Sau khoảng 3–4 phút, tải file `.apk` trong mục **Artifacts** về điện thoại Android để cài đặt.

## Cách build trực tiếp bằng Android Studio
1. Mở thư mục này bằng **Android Studio Hedgehog / Iguana / Jellyfish**.
2. Chờ Gradle đồng bộ (`JDK 17`).
3. Chọn menu **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. File cài đặt nằm tại: `app/build/outputs/apk/debug/app-debug.apk`.

## Lưu ý tối ưu khi chạy thực tế
- Trên máy RAM 4 GB, nên ưu tiên `buffalo_l` (326 MB) và số luồng CPU `2–4`.
- Với ảnh nhóm nhiều người, hãy tích hợp thêm bước **SCRFD landmark alignment 5 điểm** (Umeyama warp 112×112) trước khi đưa vào ResNet embedding để đạt độ chính xác tối đa.
- Trên máy Xiaomi / Oppo / Vivo / Samsung, bật quyền **Không hạn chế pin** để Foreground Service không bị hệ thống đóng khi khóa màn hình.
