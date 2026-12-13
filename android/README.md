# Lyft Auto Click — Android app (Phase 1 MVP)

App Android thay cho script Macrorify trong [`main.txt`](../main.txt). App dùng
AccessibilityService để đọc node tree của Lyft Driver, nên không cần chụp màn
hình hay OpenCV. Kiến trúc và selector lấy từ kết quả Phase 0, xem
[plan §8](../docs/android-app/2026-12-10-android-app-plan.md).

> Lyft cấm công cụ tự động và có thể khóa tài khoản. App không che giấu việc
> mình đang chạy. Popup "Reserve this ride?" ghi rõ: không hoàn thành ride đã
> đặt có thể ảnh hưởng tài khoản.

## Cấu trúc

```text
android/
├── engine/   Kotlin thuần (JVM), không phụ thuộc Android
│   ├── UiTree.kt      UiNode / UiWindow: bản sao node tree
│   ├── Snapshot.kt    SnapshotParser: windows -> trạng thái màn hình Lyft (selector Phase 0)
│   ├── Device.kt      Interface Device, Config (timeout), Outcome
│   └── Engine.kt      Flow port từ main.txt, chờ theo sự kiện
└── app/      Android
    ├── AutoClickService.kt  AccessibilityService: Start/Stop, chạy Engine
    ├── A11yDevice.kt        Device thật: getWindows(), ACTION_CLICK, dispatchGesture
    ├── Overlay.kt           Nút nổi kéo được (▶ Start / ■ Stop / ✔ / ⚠)
    ├── SessionLog.kt        Mỗi lần chạy một file log
    └── MainActivity.kt      Checklist cài đặt + xem log
```

## Build & test

Cần JDK 17+ (dùng JBR của Android Studio) và Android SDK 37.

```bash
cd android
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :engine:test            # 20 unit test: parser trên fixture Phase 0 + flow engine
./gradlew :app:assembleDebug      # APK: app/build/outputs/apk/debug/app-debug.apk
```

- `SnapshotParserTest` chạy parser trên node tree thật đã chụp ở Phase 0
  (`engine/src/test/resources/phase0/`). Fixture đã được làm sạch bằng
  `tools/phase0/sanitize.py`: chỉ giữ nhãn giao diện và giá, che địa chỉ và tên.
- `EngineTest` chạy flow với `FakeLyft`, một màn hình Lyft giả lập theo thời
  gian ảo. Test kiểm tra: ưu tiên ride trước Search, tap lại khi tap bị nuốt,
  ride mất thì Back rồi chạy tiếp, dialog lạ thì dừng, không thao tác khi
  Lyft không ở trên cùng, và phát hiện ride theo sự kiện chứ không chờ cố định.

## Cài lên điện thoại

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

1. Android 13 trở lên: vào **Thông tin ứng dụng → ⋮ → Allow restricted settings**.
   Bước này bắt buộc với APK cài ngoài Play Store.
2. **Cài đặt → Trợ năng → Installed apps → Lyft Auto Click → Bật**.
   Nếu đang bật Advanced Protection, Android sẽ chặn bước này.
3. Mở app Lyft Auto Click và cho phép thông báo.
4. Mở Lyft Driver → **Scheduled Rides**, bấm nút nổi **▶ Start**.

| Nút nổi | Ý nghĩa |
| --- | --- |
| ▶ Start | Đang nghỉ: không đọc và không chạm màn hình |
| ■ Stop | Đang chạy; bấm để dừng |
| ✔ Đã đặt | Popup xác nhận đã đóng và Lyft không báo ride mất. Kiểm tra lại trong Your rides |
| ⚠ Xem log | Gặp dialog Lyft chưa biết nên app dừng. Chữ của dialog nằm trong log và thông báo |
| ✖ Lỗi | Exception, chi tiết trong log |

Kéo nút nổi để đổi chỗ. Đừng đặt nút lên đường swipe (khoảng 30% chiều cao màn hình).

## Log

Mỗi lần chạy ghi một file, có thời gian từng pha (swipe, search, ride, popup):

```bash
adb pull /sdcard/Android/data/io.github.doankhietthanh.autoclick/files/logs ./captures/logs
adb logcat -s LyftAutoClick
```

App cũng hiển thị 300 dòng cuối của lần chạy gần nhất.

## Khác biệt so với main.txt

| | main.txt (Macrorify) | App |
| --- | --- | --- |
| Nhận diện | Template ảnh, score 0.85 | Node tree: `primary_button`, `lyft_text`/`ride_info`, chữ "Search this area", dialog "Reserve this ride?" |
| Chờ | Sleep/poll cố định | Sự kiện accessibility, poll dự phòng 50 ms |
| Kết quả search | Chờ mù 700 ms | Thấy ride card là bấm ngay; tối đa 1000 ms |
| Tap | Tap tọa độ | `ACTION_CLICK` trên node; nếu node đã mất thì không tap |
| Swipe | (500→750, 1000) px | 46%→69% chiều ngang, ở 30% chiều cao. Không trùng nút Search khi panel mở |
| Dialog lạ sau Confirm | Không xử lý | Dừng và ghi log (tránh đặt ride thứ hai) |
| Lyft không ở trên cùng | Vẫn tap | Tạm dừng, chạy tiếp khi Lyft quay lại |

## Chưa làm / cần kiểm tra trên máy thật

- Màn "This ride is no longer available" chưa có fixture; selector đang dò theo chữ `no longer available`.
- Tốc độ đọc node tree mỗi lần (Lyft có thể bắn nhiều sự kiện khi bản đồ chuyển động).
- `ACTION_CLICK` trên các node Compose của Lyft: test JVM không kiểm tra được.
- Màn hình cấu hình timeout (Phase 3); hiện chỉnh trong `Config` của `engine`.
