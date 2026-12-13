# Android app thay thế Macrorify — Đánh giá & phương án triển khai

Ngày: 2026-12-10 · Nguồn tham chiếu: [`main.txt`](../../main.txt), [`README.md`](../../README.md)

## 1. Hiện trạng (setup Macrorify)

Flow trong `main.txt` là một vòng lặp polling dựa trên **template matching ảnh**:

```text
recoverReserveScreen()  -> guard: đang kẹt ở detail/popup thì làm tiếp, ride chết thì Back
goRight() / goLeft()    -> swipe tọa độ cố định (500,1000)<->(750,1000), 120 ms
scanAfterSwipe()        -> settle 200 ms -> probe ride 50 ms -> search_this_area ≤1200 ms -> ride ≤700 ms
completeReservation()   -> btn_reserve -> chờ popup_reserve_title -> btn_reserve_confirm -> chờ popup biến mất -> check ride_unavailable
```

6 template: `search_this_area`, `new_available_rides`, `btn_reserve`, `btn_reserve_confirm`, `popup_reserve_title`, `ride_unavailable`.

### Điểm hạn chế đến từ nền tảng Macrorify

| Vấn đề | Hệ quả |
| --- | --- |
| Mỗi `find/click` chụp và match lại màn hình, chạy tuần tự | Kiểm tra 2–3 trạng thái liên tiếp tốn nhiều lần capture; độ trễ cộng dồn |
| Polling theo `timeout`/`sRate` thay vì sự kiện | Luôn trễ ít nhất 1 chu kỳ quét; phải "chờ mù" `swipeSettleDelay`, `backSettleDelay` |
| `click()` chỉ báo "đã gửi tap", không biết app có nhận | Phải thêm vòng xác nhận popup (đã làm, nhưng tốn 600–800 ms mỗi lượt) |
| Tọa độ swipe cố định theo pixel | Đổi máy/độ phân giải phải sửa script |
| Không có metrics | Không đo được thời gian từng pha để tối ưu; chỉ có `Sys.log` |
| Test chỉ là grep tĩnh (`tests/main-flow.test.zsh`) | Không test được hành vi thật của flow |
| Phụ thuộc app bên thứ ba (bản quyền, cập nhật, giới hạn API) | Không kiểm soát được |

## 2. Đánh giá: có nên tự làm app?

**Nên, nếu mục tiêu là tốc độ và độ tin cậy.** Android cung cấp đủ API để làm mọi việc Macrorify đang làm, và còn làm tốt hơn ở hai điểm then chốt:

1. **Đọc UI tree qua AccessibilityService** — nếu Lyft expose text/node (`"Search this area"`, `"Reserve"`, `"Reserve this ride?"`, `"This ride is no longer available"`, giá `$xx.xx`), app phát hiện trạng thái bằng **sự kiện** (`TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_WINDOW_STATE_CHANGED`) trong vài chục ms, không cần chụp màn hình, không phụ thuộc độ phân giải, không nhầm nút Reserve ở detail với nút trên popup (phân biệt bằng title text).
2. **Một frame — nhiều phép kiểm tra** — nếu phải dùng ảnh, chụp 1 frame bằng MediaProjection rồi match tất cả template trên ROI nhỏ, grayscale, thay vì mỗi template một lần capture.

**Chi phí / rủi ro cần chấp nhận:**

- **Điều khoản Lyft**: Lyft cấm công cụ tự động; tài khoản có thể bị khóa. Rủi ro này *không đổi* so với Macrorify, nhưng app tự viết không làm nó nhỏ đi. Phương án này không bao gồm việc che giấu app/AccessibilityService khỏi Lyft.
- **Bảo trì**: Lyft đổi UI là phải cập nhật selector/template (Macrorify cũng vậy).
- **Cài đặt**: phải sideload APK (Play Store không chấp nhận dùng Accessibility API cho mục đích này). Android 13+ cần bật "Allow restricted settings" cho app sideload trước khi bật Accessibility.
- **Thời gian**: ~3–4 tuần làm việc cho bản ổn định (chi tiết ở §6).

## 3. Lựa chọn kỹ thuật

| Phương án | Phát hiện UI | Thao tác | Ưu | Nhược |
| --- | --- | --- | --- | --- |
| **A. AccessibilityService thuần** | Node tree + event | `dispatchGesture`, `ACTION_CLICK` | Nhanh nhất, event-driven, không phụ thuộc pixel, không cần quyền chụp màn hình | Chỉ dùng được nếu Lyft expose node (map, icon `$` có thể không có) |
| **B. MediaProjection + OpenCV** (giống Macrorify) | Template matching | `dispatchGesture` (vẫn cần a11y) | Luôn hoạt động nếu nhìn thấy được | Android 14+ phải xác nhận quyền mỗi phiên; tốn CPU/pin; phụ thuộc độ phân giải; bị đen nếu Lyft bật `FLAG_SECURE` |
| **C. Hybrid A + B** ✅ | Node tree là chính, ảnh là fallback cho phần tử không có node | `dispatchGesture` + `ACTION_CLICK` | Lấy tốc độ của A, độ phủ của B | Phức tạp hơn một chút |
| D. ADB/root (`input tap`, `screencap`) | Ảnh | Shell | Không cần app | `screencap` 300–800 ms, quá chậm — loại |

> **Cập nhật sau Phase 0: chốt Phương án A** (xem §8).

**Đề xuất ban đầu: C (Hybrid)**, quyết định cuối cùng dựa trên kết quả spike Phase 0. Nếu node tree của Lyft đủ thông tin → chỉ cần A, bỏ OpenCV (APK nhỏ hơn ~30 MB, không cần quyền chụp màn hình).

## 4. Kiến trúc

```text
┌──────────────── app (Compose UI) ────────────────┐
│ Setup wizard quyền · Cấu hình tham số · Template │
│ manager (crop từ screenshot) · Log/metrics viewer│
└───────────────────────┬──────────────────────────┘
                        │ config (DataStore)
┌───────────────────────▼──────────────────────────┐
│ AutoClickService : AccessibilityService          │
│  ├─ Overlay nút Start/Stop (TYPE_ACCESSIBILITY_   │
│  │  OVERLAY, không cần SYSTEM_ALERT_WINDOW)       │
│  ├─ Engine (state machine, coroutine)            │
│  ├─ Detector  ── A11yDetector  (node/event)      │
│  │             └ VisionDetector (MediaProjection │
│  │               + OpenCV, chạy khi cần)         │
│  ├─ Executor  ── tap/swipe/back (gesture + node) │
│  └─ Telemetry ── log file + latency từng pha     │
└──────────────────────────────────────────────────┘
```

### Interface trung tâm (để engine test được trên JVM)

```kotlin
enum class Target { SEARCH_AREA, RIDE_CARD, BTN_RESERVE, CONFIRM_POPUP, BTN_CONFIRM, RIDE_UNAVAILABLE }

interface Detector {
    /** Trả về vị trí nếu thấy ngay bây giờ. */
    fun find(target: Target): Rect?
    /** Suspend tới khi thấy target hoặc hết timeout; event-driven nếu có thể. */
    suspend fun await(target: Target, timeoutMs: Long): Rect?
    suspend fun awaitGone(target: Target, timeoutMs: Long): Boolean
}

interface Executor {
    suspend fun tap(rect: Rect)            // ưu tiên ACTION_CLICK trên node, fallback gesture
    suspend fun swipe(dir: Direction)      // tọa độ tính theo % màn hình
    suspend fun back()
}
```

### Ánh xạ Macrorify → Android

| Macrorify | Android |
| --- | --- |
| `Region.find(img, FParam)` | `Detector.find/await(target, timeout)` |
| `Region.click(img, …)` | `await` + `Executor.tap` |
| `Region.wait(img)` (chờ biến mất) | `Detector.awaitGone` |
| `swipe([SwipePoint…])` | `dispatchGesture(GestureDescription(Path, 0, 120))`, chờ `onCompleted` thay vì delay cố định |
| `Sys.globalAction("back")` | `performGlobalAction(GLOBAL_ACTION_BACK)` |
| `Sys.log` / `Sys.toast` | Logger ghi file + màn hình log; notification khi thành công |
| `Region.deviceReg().bottom()` | ROI theo % màn hình (cấu hình được) |

### State machine (port 1:1 từ `main.txt`)

```text
RECOVER ──(đang ở detail/popup)──► RESERVE
   │ (ride chết) ─► BACK ─► RECOVER
   ▼
SWIPE(dir) ─► PROBE_RIDE(50ms) ──thấy──► OPEN_RIDE ─► RESERVE
   │ không thấy
   ▼
SEARCH_AREA(≤1200ms) ─► AWAIT_RIDE(≤700ms) ──thấy──► OPEN_RIDE
   │ không thấy                                       │
   └──────► SWIPE(đổi chiều) ◄─────── thất bại ───────┘
RESERVE: tap Reserve ─► await CONFIRM_POPUP (≤600ms, retry ≤4)
CONFIRM: tap Confirm ─► awaitGone CONFIRM_POPUP (≤800ms) ─► check UNAVAILABLE ─► DONE / RECOVER
```

Giữ nguyên các quy tắc đã chứng minh trên `main.txt`: không giữ state Search Area qua các swipe, ưu tiên ride trước Search Area, không bao giờ coi tap là thành công nếu chưa xác nhận bằng màn hình kế tiếp.

## 5. Tối ưu tốc độ so với Macrorify

| Pha | Macrorify | App tự viết |
| --- | --- | --- |
| Settle sau swipe | `wait(200)` cố định | Chờ `onCompleted` của gesture + event content-changed đầu tiên |
| Phát hiện ride sau API | Poll ≤700 ms | Event node xuất hiện → tap ngay (thường < 50 ms sau render) |
| Reserve → popup | Tap, poll popup 600 ms | `ACTION_CLICK` trên node (không bị "nuốt" khi đang fade-in nếu view đã enabled), event `WINDOW_STATE_CHANGED` báo popup |
| Kiểm tra nhiều trạng thái | Mỗi `find` 1 lần capture | 1 lần duyệt node tree / 1 frame cho mọi target |
| Tọa độ | Pixel cố định | % màn hình, tự scale |

Mọi pha đều ghi latency (`swipe→search`, `search→ride`, `ride→popup`, `popup→confirm→gone`) để tinh chỉnh bằng số liệu thật.

## 6. Lộ trình

### Phase 0 — Spike khả thi (1–2 ngày) ⚠️ quyết định kiến trúc

Trên thiết bị thật, chạy script và mở lần lượt từng màn hình khi được hỏi (map có "Search this area", danh sách có ride, detail, popup xác nhận, "no longer available"):

```bash
tools/phase0/capture.sh                  # cả 5 màn hình, Enter để chụp, 's' để bỏ qua
tools/phase0/capture.sh confirm_popup    # chụp lại riêng một màn hình
ADB_SERIAL=<serial> tools/phase0/capture.sh  # khi cắm nhiều máy
```

Mỗi màn hình lưu `ui.xml` (node tree), `screen.png`, `screen.raw`, `windows.txt` (cờ cửa sổ), `activity.txt`, `timing.txt` vào `captures/phase0/<timestamp>/` (đã git-ignore vì ảnh chứa địa chỉ, thu nhập). Cuối cùng script chạy [`tools/phase0/analyze.py`](../../tools/phase0/analyze.py) và ghi `report.md`: bảng target → selector, node có click được không, FLAG_SECURE / ảnh đen, và kết luận A hay C. Có thể chạy lại phân tích riêng: `python3 tools/phase0/analyze.py captures/phase0/<timestamp>`.

Script trả lời 4 câu hỏi:
1. Mỗi target có node với `text` / `content-desc` / `resource-id` ổn định không?
2. Node Reserve/Confirm có `clickable=true` để dùng `ACTION_CLICK` không?
3. `screencap` có bị đen (FLAG_SECURE) không? → quyết định B có khả thi.
4. Ride card nhận dạng thế nào (text giá `$`, resource-id của item)?

Đầu ra: bảng target → selector (node) hoặc template (ảnh), và chốt A hay C.

### Phase 1 — MVP (5–7 ngày)

- Project Kotlin, minSdk 26, targetSdk 35, Jetpack Compose, Coroutines.
- `AutoClickService` + overlay Start/Stop + setup wizard bật Accessibility.
- `Executor` (gesture + node click), `A11yDetector`, swipe theo %.
- Engine state machine port từ `main.txt`, tham số mặc định = giá trị hiện tại.
- Log ra file + màn hình log.
- **Tiêu chí xong**: chạy được đủ flow trên máy thật, đặt được ride, tỉ lệ thành công ≥ Macrorify.

### Phase 2 — Fallback ảnh & cấu hình (~~4–6 ngày~~ — **hủy phần ảnh** sau Phase 0; chỉ giữ màn hình cấu hình, gộp vào Phase 3)

- `VisionDetector`: MediaProjection (foreground service type `mediaProjection`), `ImageReader` → OpenCV `matchTemplate` trên ROI grayscale, threshold 0.85.
- Template manager: chụp màn hình trong app → crop → lưu; import 6 template hiện có.
- Màn hình cấu hình tất cả timeout/score/ROI/tọa độ swipe.

### Phase 3 — Hardening (3–5 ngày)

- Watchdog: Lyft rơi xuống background, dialog lỗi mạng, màn hình tắt → tạm dừng/khôi phục.
- Điều kiện dừng: thời gian chạy tối đa, thành công → âm báo + notification.
- Hướng dẫn tắt tối ưu pin theo hãng (Samsung, Xiaomi…) để service không bị kill.
- Dashboard latency từng pha.

### Phase 4 — Kiểm thử (song song)

- **Unit test JVM** cho engine với `FakeDetector`/`FakeExecutor`/virtual clock (thay test grep hiện tại): ride ưu tiên trước Search Area, retry khi tap bị nuốt, ride chết → Back, không báo thành công khi popup chưa đóng.
- **Replay test**: dùng các file `ui.xml`/screenshot thu ở Phase 0 làm fixture cho detector.
- Chạy thử trên thiết bị thật, so sánh latency với Macrorify.

## 7. Cấu trúc repo đề xuất

```text
.
├── macrorify/            # chuyển main.txt, test.txt, tests/ vào đây (giữ làm bản tham chiếu)
├── android/
│   ├── app/              # UI, service, DI
│   ├── engine/           # state machine thuần Kotlin (JVM test)
│   ├── detector-a11y/
│   ├── detector-vision/  # chỉ khi chọn phương án C
│   └── fixtures/         # ui.xml + screenshot từ Phase 0
└── docs/android-app/
```

## 8. Kết quả Phase 0 (2026-12-10) — chốt Phương án A

Thiết bị: Samsung SM-S948U, Android 17 (SDK 37), 1080×2340, density 450. App: `com.lyft.android.driver`, activity `.app.ui.DriverMainActivity`, màn "Scheduled Rides". Dữ liệu: `captures/phase0/20261210-132817` (đủ 4 màn hình) và `20261210-132624` (3 màn hình, để so độ ổn định).

### Phát hiện chính

1. **Lyft dùng Jetpack Compose và bật `testTagsAsResourceId`**, nên các phần tử quan trọng có `resource-id` ổn định: `primary_button`, `reject_ride_button`, `lyft_text`, `ride_info`, `stop_row_content`. Ở 2 lần chụp với 2 ride khác nhau, id và bounds của nút giống hệt nhau.
2. **Không có FLAG_SECURE**, ảnh chụp bình thường. Nhận diện bằng ảnh vẫn khả thi nếu sau này cần, nhưng hiện **không cần**.
3. **Popup "Reserve this ride?" là cửa sổ dialog riêng** (`ty=APPLICATION` trên `BASE_APPLICATION`). Service nhận `TYPE_WINDOW_STATE_CHANGED` khi popup mở, và thấy cửa sổ biến mất qua `getWindows()` khi popup đóng. Không cần poll 600/800 ms như trong `main.txt`.
4. **Có tín hiệu trạng thái bằng chữ mà bản Macrorify không dùng:**
   - Tiêu đề panel: `"0 rides available"` ↔ `"Available rides"`: biết chắc API đã trả kết quả, thay vì chờ mù 700 ms.
   - Nút `"Search this area"` biến mất sau khi bấm (lần chụp `132624`): xác nhận tap đã được nhận.
5. Mỗi target xuất hiện đúng màn hình (không nhầm lẫn):

   | | map_search | ride_list | ride_detail | confirm_popup |
   | --- | --- | --- | --- | --- |
   | "Search this area" | ✔ | ✔ (khi map vừa di chuyển) | | |
   | Giá `$x-$y` | | ✔ | ✔ | |
   | "Reserve" | | | ✔ `primary_button` | ✔ (trong dialog) |
   | "Reserve this ride?" | | | | ✔ |

### Bảng selector cho Phase 1

| Target | Cách nhận diện | Cách bấm |
| --- | --- | --- |
| SEARCH_AREA | node `content-desc == "Search this area"` (cửa sổ chính) | `ACTION_CLICK` trên cha clickable |
| RESULTS_READY | TextView `"Available rides"` (có ride) hoặc `"0 rides available"` (không có) | — |
| RIDE_CARD | node `resource-id` kết thúc bằng `lyft_text`, text khớp `\$\d` | `ACTION_CLICK` trên cha clickable gần nhất (+2), là card chứa `ride_info` |
| BTN_RESERVE | `resource-id` kết thúc bằng `primary_button`, con có text `"Reserve"` | `ACTION_CLICK` trên chính node đó |
| CONFIRM_POPUP | cửa sổ dialog có TextView `"Reserve this ride?"` | — |
| BTN_CONFIRM | trong cửa sổ dialog đó: cha clickable của TextView `"Reserve"` | `ACTION_CLICK` |
| POPUP_GONE | cửa sổ dialog không còn trong `getWindows()` | — |
| RIDE_UNAVAILABLE | **chưa chụp được** | xem bên dưới |

Không được bấm nhầm: `reject_ride_button` ("Dismiss" ở màn chi tiết), "Dismiss" và "View policy" trong popup. Selector luôn khóa theo `resource-id` hoặc theo cửa sổ dialog, không chỉ theo chữ "Reserve".

### Kết luận

- **Phương án A: chỉ dùng AccessibilityService.** Bỏ MediaProjection và OpenCV: APK nhỏ, không phải xin quyền chụp màn hình mỗi phiên, không phụ thuộc độ phân giải.
- Phase 2 (vision fallback) **hủy**. Lộ trình còn khoảng 2–3 tuần.
- **RIDE_UNAVAILABLE** là chỗ chưa biết duy nhất. Phase 1 xử lý theo hướng phòng thủ: sau khi bấm Confirm, nếu xuất hiện cửa sổ hoặc dialog mới không phải popup xác nhận thì ghi toàn bộ chữ của nó vào log (chế độ "ghi màn hình lạ"), coi là thất bại, rồi Back. Lần đầu gặp, dùng log đó để viết selector chính xác.

### Rủi ro và lưu ý mới

- **Selector theo chữ phụ thuộc ngôn ngữ app (tiếng Anh).** Ưu tiên `resource-id`; nếu đổi ngôn ngữ máy thì phải cập nhật các chuỗi chữ.
- **Popup nêu rõ cam kết:** phải online trước giờ đón, và không hoàn thành ride đã đặt có thể ảnh hưởng tài khoản. App phải dừng ngay sau một lần đặt thành công (giữ nguyên hành vi của `main.txt`), và nên có giới hạn số ride đặt mỗi phiên.
- **Android 17:** app cài ngoài Play Store phải bật "Allow restricted settings" trước khi bật Accessibility. Nếu bật Advanced Protection, Android chặn Accessibility của app không phải công cụ trợ năng, nên phải tắt chế độ này. Cài APK qua `adb install`.
- `uiautomator dump` mất khoảng 2,1 s mỗi lần, nhưng đó là chi phí của công cụ dump. AccessibilityService đọc node tree trực tiếp trong vài ms.
- Ở remote, `tests/main-flow.test.zsh` đang fail ("Search Area must use the middle region") vì lệch với `main.txt`. Lỗi có sẵn, chưa sửa.

## 9. Trạng thái Phase 1 (2026-12-13)

Code ở [`android/`](../../android/README.md): Gradle 9.8.1, AGP 9.3.1, Kotlin 2.2.21, minSdk 26, target/compileSdk 37. Không dùng Compose và OpenCV; APK debug khoảng 1,4 MB.

- ✅ `engine`: parser theo bảng §8 và flow port từ `main.txt`. 20 unit test pass, gồm 9 test parser trên fixture Phase 0 đã làm sạch và 11 test flow.
- ✅ `app`: AccessibilityService, nút nổi Start/Stop, log từng lần chạy, thông báo kết quả, màn checklist cài đặt. Build và lint không có lỗi.
- ⏳ **Chưa chạy trên máy thật.** Tiêu chí xong của Phase 1 (đặt được ride, tỉ lệ thành công ≥ Macrorify) vẫn mở.
- Quyết định mới: gặp dialog Lyft lạ thì dừng (`NeedsReview`) thay vì bấm tiếp. Swipe chuyển lên 30% chiều cao để không trùng nút Search khi panel mở.

### Chạy thử trên máy thật (2026-12-13, chế độ chạy thử)

- Phát hiện Lyft ở trên cùng: ✅. Các lần "tạm dừng" trước đó là đúng, vì lúc bấm Start cửa sổ trên cùng là app Lyft Auto Click hoặc One UI Home.
- Swipe: ✅. Gesture xong trong khoảng 122 ms, swipe phải/trái xen kẽ được 54 vòng.
- **Không thấy nút "Search this area" ở bất kỳ vòng nào.** Khi dịch vụ Trợ năng của app đang bật, `uiautomator dump` của màn Scheduled Rides chỉ còn 22 node rỗng: cây Compose bị cắt ngay dưới `compose_view`, không còn chữ hay nút nào (lặp lại 3 lần cho cùng kết quả). Ở Phase 0, khi chưa bật dịch vụ này, cùng màn hình có 92 node với đầy đủ nhãn.
- **Đã xác nhận (2026-12-13):** cùng một cửa sổ Lyft (window `9b6b773`, Lyft không khởi động lại), cùng màn Scheduled Rides:

  | Trợ năng Lyft Auto Click | Node | Node có nhãn | "Search this area" |
  | --- | --- | --- | --- |
  | Bật | 22 | 0 | không |
  | Tắt hẳn (`Enabled services:{}`) | 90 | 14 | có |

  Cả hai trạng thái đều lặp lại 3 lần cho cùng kết quả. Lyft ẩn nội dung giao diện ngay khi có dịch vụ Trợ năng bên thứ ba được bật, và hiện lại khi dịch vụ tắt.
- **Hệ quả:** Phương án A không dùng được. Đây là cơ chế chống tự động hóa của Lyft. Mình không tìm cách vượt qua cơ chế này (giả danh hay che giấu dịch vụ, hoặc đổi sang chụp màn hình để lách).

## 10. Bước tiếp theo

1. Cài APK lên SM-S948U và bật Trợ năng theo [`android/README.md`](../../android/README.md).
2. Chạy thử, kéo log về và so thời gian từng pha với Macrorify.
3. Khi gặp "no longer available" hoặc dialog thành công, lấy chữ trong log để bổ sung selector.
