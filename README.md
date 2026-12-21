# Desktop Pet (Android)

Ứng dụng Android chạy nền hiển thị thú cưng pixel art (`B2_pixel`, 19 clip / 293 frame) nổi trên mọi ứng dụng.

## Tính năng chính
- Tự đứng, đi, ăn (bộ đếm 1–4 chuỗi, chỉ ăn trên sàn), leo tường/trần và nhảy từ tường/trần xuống sàn (tỉ lệ đích sàn:khác ≈ 7:3).
- Đọc cảm biến trọng lực (có hysteresis 1.3× / 400 ms, tính `Display.rotation`), đổi trọng lực giữ nguyên cạnh đang bám.
- Lắc mạnh (gia tốc tuyến tính ≥ 14 m/s², cooldown 1.2 s) để văng pet bằng `lo_lung`, nảy cạnh (0.3) và tiếp đất bằng `tiep_dat_nhat`.
- Chạm giữ/kéo để nhấc pet (`nhat_len` → `lo_lung`), thả rơi tự do; chạm ngắn 2 lần (double tap ≤ 300 ms) để mở khung lời thoại (task manager).
- Khung lời thoại có đuôi nhọn chỉ về phía pet: lưới shortcut 4 cột (thêm app/mục hệ thống, nhấn giữ để xoá), công tắc Hiện/Ẩn pet, thanh trượt tốc độ 5 nhóm (0.5×–2.0×), nút mở cài đặt app.
- Trình chỉnh sửa script hành vi JSON kèm kiểm tra đường dẫn lỗi / dòng & cột, nhập gói sprite `.zip` qua SAF (chặn zip-slip), màn Test sprite (`walkFacing`/`climbWall`), kích thước pet 60–200 dp, HUD FPS/RAM và tự dừng hẳn khi tắt màn hình / khoá máy.

## Build APK bằng GitHub Actions
1. Tạo repository mới trên GitHub và đẩy toàn bộ mã nguồn lên nhánh `main`.
2. Vào tab **Actions** → chọn workflow **Build APK** (hoặc bấm **Run workflow**).
3. Khi build xanh, tải file APK debug ở mục **Artifacts** → `desktop-pet-debug-apk`.

## Cấp quyền trên điện thoại
1. Mở app **Desktop Pet** → cấp **Hiển thị trên ứng dụng khác** (`SYSTEM_ALERT_WINDOW`).
2. Trên Android 13+, cấp quyền **Thông báo** (`POST_NOTIFICATIONS`) để hiển thị nút Ẩn/Hiện pet trên thanh thông báo.
3. Bật công tắc **Bật pet trên màn hình**.

## Định dạng gói pet (`.zip`)
Gói gồm đủ 19 thư mục clip (`stand`, `stand_climb`, `xoay_nguoi`, `walk`, `xoay_lai`, `start_climb`, `climb`, `push`, `fall`, `dap_dat_climb`, `start_eat`, `eatting`, `done_eatting`, `nhat_len`, `lo_lung`, `tiep_dat_nhat`, `start_thinking`, `thinking`, `end_thinking`). Mỗi thư mục chứa `<clip>_NN.png` liên tục từ `00`, cùng kích thước. Có thể kèm `manifest.json` tuỳ chọn:

```json
{ "name": "B2 pixel", "walkFacing": "left", "climbWall": "right", "fps": { "walk": 12 } }
```
