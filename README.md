<p align="center">
  <img src="store_assets/feature_graphic_1024x500.png" alt="QuickPDF Office Banner" width="100%"/>
</p>

<h1 align="center">QuickPDF Office v3.1.0</h1>

<p align="center">
  <b>Bộ công cụ văn phòng, chuyển giọng nói AI &amp; xử lý PDF chuẩn iOS 26 Liquid Glass dành cho Android</b><br/>
  Đọc PDF • Word • Excel • PowerPoint • Ghi âm/MP4 → DOCX • Dịch Anh → Việt • PDF → PPTX • Scan 4 góc • Ký tên • OCR
</p>

<p align="center">
  <a href="https://github.com/anhdttlop9a8-hue/QuickPDFOffice/releases/latest/download/app-release.apk">
    <b>⬇️ Tải APK cài trực tiếp (Android 8.0+)</b>
  </a>
  &nbsp;•&nbsp;
  <a href="https://github.com/anhdttlop9a8-hue/QuickPDFOffice/releases/latest/download/app-release.aab">
    <b>📦 Tải AAB (Google Play Bundle)</b>
  </a>
  &nbsp;•&nbsp;
  <a href="PRIVACY_POLICY.md"><b>🔒 Chính sách quyền riêng tư</b></a>
</p>

---

## ✨ Tính năng nổi bật

1. **Thư viện & Trình đọc tài liệu toàn màn hình (`DocumentViewerActivity`)**
   - Mở trực tiếp **PDF, Word (`.docx`/`.doc`), Excel (`.xlsx` nhiều sheet tab / `.csv`), PowerPoint (`.pptx` kèm ảnh nhúng), Text / Markdown / JSON**.
   - Hỗ trợ lọc theo định dạng, tìm kiếm nhanh, lưu lịch sử mở tệp qua SAF, chụm 2 ngón phóng to PDF tới `3.5x` + double-tap zoom.
2. **Dịch tài liệu Tiếng Anh → Tiếng Việt (`DocumentTranslator`)**
   - Dịch trực tiếp nội dung từ **PDF (qua OCR), DOCX, XLSX, PPTX, TXT** bằng Google ML Kit On-Device Translation.
   - Chế độ xem **Song ngữ Anh – Việt** hoặc **Chỉ Tiếng Việt**, hỗ trợ **Lưu PDF dịch** đầy đủ dấu tiếng Việt chuẩn Unicode.
3. **Chuyển đổi PDF → PowerPoint (`.pptx`)**
   - Xuất trực tiếp tệp OOXML 16:9 sắc nét, mở mượt trên Microsoft PowerPoint, WPS Office và Google Slides.
4. **Tạo PDF & Máy Scan tài liệu 4 góc (`PerspectiveCropView` + `ImageProcessor`)**
   - Chụp trực tiếp từ Camera hoặc chọn nhiều ảnh, kéo 4 góc căn thẳng trang (`Matrix.setPolyToPoly`), xoay 90°, bộ lọc: *Gốc / Scan sắc nét / Xám văn bản / Trắng đen*.
5. **Bộ công cụ PDF nâng cao (`PdfToolkit` + `PdfCrypto` + `OcrEngine`)**
   - **Gộp PDF** nhiều tệp thành 1.
   - **Tách / Cắt PDF** theo khoảng trang (`1-3, 5`).
   - **PDF → Ảnh** lưu thẳng `JPG` / `PNG` vào `Pictures/QuickPDF` qua `MediaStore`.
   - **Nén PDF theo dung lượng mục tiêu** (`< 1MB`, `< 2MB`, `< 5MB`).
   - **Ký tên tay (`SignaturePadView`) & Đóng dấu Watermark**.
   - **Khóa mật khẩu PDF** chuẩn mã hóa **RC4-128**.
   - **OCR ngoại tuyến** trích xuất văn bản từ Ảnh hoặc PDF để sao chép/chia sẻ.
6. **Chuyển Ghi âm & Video MP4 → Văn bản / Word (`.docx`) độ chính xác cao (`AudioToDocxActivity` + `whisper.cpp`)**
   - Hỗ trợ mọi định dạng ghi âm & video: `MP4`, `MKV`, `MOV`, `WebM`, `M4A`, `MP3`, `WAV`, `AAC`, `OGG`, `FLAC` qua `MediaExtractor` + `MediaCodec` (chuẩn hóa 16 kHz mono PCM).
   - **Offline 100% miễn phí trên máy:** lõi native ARM64 `whisper.cpp v1.7.4` (`libwhisper_jni.so`, FP16 NEON, 16 KB ELF page-aligned) với **Beam Search x5**, tải 1 chạm mô hình GGML (`Small Q5_1 ~181MB` khuyên dùng tiếng Việt, `Base`, `Medium Q5_0`).
   - **Cloud Turbo tùy chọn:** hỗ trợ API Key **Groq Whisper Large-v3-Turbo** hoặc **OpenAI Whisper-1**, tự cắt thông minh file dài tại khoảng lặng.
   - Xuất trực tiếp **Microsoft Word (`.docx`)** chuẩn tiếng Việt Unicode (có tùy chọn gắn mốc giờ `[MM:SS → MM:SS]`), **`.txt`**, phụ đề **`.srt`**, sao chép & chia sẻ.

---

## 🫧 Kiến trúc Giao diện iOS 26 Liquid Glass (Toán học & Vật lý)

- **AGSL GPU `RuntimeShader` (Android 13+ / API 33+):** tính Signed Distance Field (SDF) viền bo, pháp tuyến vát kính 3D, khúc xạ quang học **Định luật Snell**, tán sắc RGB **Cauchy Dispersion** ở mép cong và phản xạ **Schlick Fresnel**.
- **Vật lý lò xo giảm chấn (`Spring1D`):** giải phương trình $a = -k(x - x_t) - cv$ đồng bộ `Choreographer` 60/120Hz; hỗ trợ **kéo trượt ngón tay trực tiếp trên thanh điều hướng đáy (`LiquidTabBar`)** với biến dạng chất lỏng bảo toàn diện tích ($s_x \cdot s_y = 1$) và thấu kính phóng đại Gaussian.
- **Blur phần cứng (`BlurAnimator`):** sử dụng `RenderEffect.createBlurEffect` (API 31+).

---

## 🛠️ Cấu trúc dự án

```text
QuickPDFOffice/
├── app/src/main/
│   ├── java/com/tuananh/quickpdf/
│   │   ├── MainActivity.kt                  # Thư viện tài liệu, Tạo PDF/Scan, Bento Menu
│   │   ├── DocumentViewerActivity.kt        # Trình đọc toàn màn hình + Dịch EN→VI
│   │   ├── AudioToDocxActivity.kt           # Chuyển Ghi âm / MP4 → Văn bản & DOCX
│   │   ├── engine/
│   │   │   ├── WhisperNative.kt             # Cầu nối JNI whisper.cpp ARM64
│   │   │   ├── AudioDecoder.kt              # MediaExtractor + MediaCodec -> 16kHz PCM
│   │   │   ├── AudioTranscriber.kt          # Whisper Offline + Cloud Turbo + Model DL
│   │   │   ├── DocxWriter.kt                # Trình xuất .DOCX (OOXML), .SRT, .TXT
│   │   │   ├── PdfWriter.kt                 # Trình ghi %PDF-1.5 thuần (DCTDecode + Encrypt)
│   │   │   ├── PdfCrypto.kt                 # Mã hóa PDF RC4-128 (/V 2 /R 3)
│   │   │   ├── PdfToolkit.kt                # Gộp, tách, nén, ký, watermark, PDF→Ảnh
│   │   │   ├── PdfToPptxConverter.kt        # Chuyển đổi PDF → PPTX (OOXML)
│   │   │   ├── OfficeDocumentParser.kt      # Parser DOCX / XLSX / PPTX / CSV / TXT
│   │   │   ├── DocumentTranslator.kt        # Dịch EN→VI & xuất PDF tiếng Việt
│   │   │   ├── ImageProcessor.kt            # EXIF, Perspective Crop 4 góc, Scan filters
│   │   │   ├── OcrEngine.kt                 # ML Kit OCR ngoại tuyến
│   │   │   └── DocumentRepository.kt        # Quản lý lịch sử tài liệu SAF
│   │   └── ui/
│   │       ├── LiquidPhysics.kt             # Spring1D & BlurAnimator
│   │       ├── BackdropProvider.kt          # LiveBackdropFrameLayout (0.30x live capture)
│   │       ├── LiquidBackdropView.kt        # Nền Daylight sống
│   │       ├── LiquidGlassLayout.kt         # Thẻ kính lỏng AGSL RuntimeShader
│   │       ├── LiquidTabBar.kt              # Thanh đáy viên thuốc + giọt kính thấu kính
│   │       ├── PerspectiveCropView.kt       # Khung cắt 4 góc tài liệu
│   │       ├── SignaturePadView.kt          # Bảng ký tên tay
│   │       ├── ZoomablePdfContainer.kt      # Pinch-to-zoom & double-tap PDF
│   │       └── LegalDialogs.kt              # Điều khoản & Chính sách quyền riêng tư
│   └── res/                                 # Layouts, Vector Icons, Adaptive Launcher Icon
├── store_assets/                            # Icon 512px, Feature Graphic 1024x500, Privacy HTML
├── PRIVACY_POLICY.md                        # Chính sách quyền riêng tư chuẩn Google Play
└── app/build.gradle.kts                     # compileSdk 35, targetSdk 35, minSdk 26, R8 minify
```

---

## ⚙️ Hướng dẫn tự Build từ mã nguồn

Yêu cầu: **JDK 17**, **Android SDK 35**, **Gradle 8.10.2**.

1. Tạo file `local.properties` tại thư mục gốc:
   ```properties
   sdk.dir=D:\\AndroidDev\\Sdk
   ```
2. Build bản Debug hoặc Release:
   ```powershell
   # Build APK Debug
   gradle assembleDebug --no-daemon

   # Build APK Release (cần keystore.properties)
   gradle assembleRelease --no-daemon

   # Build AAB chuẩn Google Play
   gradle bundleRelease --no-daemon
   ```

---

## 📄 Bản quyền & Liên hệ

- **Tác giả / Chủ sở hữu bản quyền:** **Tuấn Anh** (`© 2026 Tuấn Anh`)
- **Điện thoại / Zalo:** `0355824060`
- **Email:** `anhdtt.lop9a8@gmail.com`
- **Quyền riêng tư:** Toàn bộ tài liệu được xử lý trực tiếp trên thiết bị (On-Device), không thu thập hay gửi dữ liệu lên máy chủ. Xem chi tiết tại [PRIVACY_POLICY.md](PRIVACY_POLICY.md).
