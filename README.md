# Ghép Video (Android)

App Android ghép nhiều video đã cắt thành 1 video hoàn chỉnh.

- Kotlin + Jetpack Compose + Media3 Transformer (xuất H.264/AAC, .mp4)
- Chọn nhiều video bằng Photo Picker (không cần xin quyền)
- Sắp xếp thứ tự (lên/xuống), xoá clip, xem thumbnail + thời lượng
- Chọn khung xuất: Ngang/Dọc, 720p/1080p (clip khác tỉ lệ sẽ có viền đen)
- Kết quả lưu vào `Movies/GhepVideo`, có nút Xem / Chia sẻ

## Cách chạy

1. Mở thư mục này bằng **Android Studio** (Koala trở lên), chờ Gradle sync.
   (Android Studio tự tải Gradle 8.9 theo `gradle-wrapper.properties`.)
2. Cắm điện thoại (bật USB debugging) hoặc dùng emulator, bấm **Run**.
3. Build APK: `Build > Build Bundle(s) / APK(s) > Build APK(s)`.

## Yêu cầu

- Android 10 (API 29) trở lên
- Cần mạng ở lần sync đầu để tải thư viện

## Lưu ý

- Giữ app mở trong lúc ghép (chưa chạy nền bằng foreground service).
- Nếu có clip không có âm thanh lẫn clip có âm thanh, một số máy có thể báo lỗi.
