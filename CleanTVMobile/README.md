# CleanTV Mobile (Android)

Ứng dụng Android điều khiển TV **Panasonic TH-43DS630V**, nhúng **VTVgo** và phát lên TV qua mạng Wi-Fi (không cần máy tính trung gian).

## Tính năng chính
- **Tự động dò TV Panasonic** qua SSDP hoặc nhập IP thủ công (mặc định `192.168.1.207`).
- **Nhúng VTVgo (`WebView`)**: Tự động bắt luồng `.m3u8` / `.mp4` khi mở kênh và hiện nút **Phát kênh này lên TV** (chạy `HlsRelayServer` nội bộ trên cổng `8088` để chuyển tiếp sang định dạng `video/vnd.dlna.mpeg-tts` mà TV Panasonic 2016 đọc được).
- **Điều khiển Remote Panasonic (`NRC-3.00`)**: Nguồn, Home, Trở về, D-Pad, OK, Âm lượng, mở nhanh YouTube.
- **Mirroring (Miracast)**: Mở nhanh màn hình ghép nối *Wireless Display / Cast* của Android tới chế độ Mirroring trên TV.

## Cách build ra file `.apk`
1. **Bằng GitHub Actions (không cần cài Android Studio):**
   - Đẩy thư mục này lên GitHub, vào tab **Actions → Build CleanTV Mobile APK → Run workflow**, sau đó tải artifact `CleanTVMobile-debug-apk`.
2. **Bằng Android Studio:**
   - Mở thư mục `CleanTVMobile` trong Android Studio → **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
