package com.tuananh.quickpdf.ui

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tuananh.quickpdf.R

object LegalDialogs {

    private const val PREFS_NAME = "quickpdf_legal_prefs"
    private const val KEY_TERMS_ACCEPTED = "terms_accepted_v3"

    fun ensureAccepted(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_TERMS_ACCEPTED, false)) return

        MaterialAlertDialogBuilder(context, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Điều khoản & Quyền riêng tư")
            .setMessage(
                "Chào mừng bạn đến với QuickPDF Office!\n\n" +
                    "• Tài liệu được xử lý trực tiếp trên thiết bị (On-Device), không tải lên máy chủ.\n" +
                    "• Tính năng Dịch Anh → Việt chỉ tải gói ngôn ngữ cục bộ 1 lần duy nhất, sau đó dịch ngoại tuyến ngay trên máy.\n" +
                    "• Quyền Camera chỉ dùng khi bạn chụp Scan tài liệu.\n\n" +
                    "Bản quyền thuộc Tuấn Anh (SĐT/Zalo: 0355824060 • Email: anhdtt.lop9a8@gmail.com).\n\n" +
                    "Bằng việc nhấn Đồng ý, bạn chấp nhận Điều khoản sử dụng và Chính sách quyền riêng tư."
            )
            .setCancelable(false)
            .setPositiveButton("Đồng ý & Tiếp tục") { d, _ ->
                prefs.edit().putBoolean(KEY_TERMS_ACCEPTED, true).apply()
                d.dismiss()
            }
            .setNeutralButton("Xem đầy đủ") { _, _ ->
                showTermsDialog(context) { ensureAccepted(context) }
            }
            .show()
    }

    fun showTermsDialog(context: Context, onDismiss: (() -> Unit)? = null) {
        MaterialAlertDialogBuilder(context, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Điều khoản sử dụng (Terms of Service)")
            .setMessage(TERMS_TEXT)
            .setPositiveButton("Đóng") { d, _ ->
                d.dismiss()
                onDismiss?.invoke()
            }
            .show()
    }

    fun showPrivacyDialog(context: Context) {
        MaterialAlertDialogBuilder(context, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Chính sách quyền riêng tư (Privacy Policy)")
            .setMessage(PRIVACY_TEXT)
            .setPositiveButton("Đóng") { d, _ -> d.dismiss() }
            .show()
    }

    const val TERMS_TEXT = """1. CHẤP NHẬN ĐIỀU KHOẢN
Khi tải xuống và sử dụng QuickPDF Office, bạn đồng ý tuân thủ các điều khoản dưới đây.

2. PHẠM VI SỬ DỤNG
QuickPDF Office cung cấp bộ công cụ văn phòng: thư viện & trình đọc toàn màn hình (PDF, Word, Excel, PowerPoint, Text), dịch tài liệu Tiếng Anh sang Tiếng Việt, tạo PDF từ ảnh/camera scan, chuyển PDF sang PPTX, gộp/tách/nén/ký tên/watermark/khóa mật khẩu PDF và OCR ngoại tuyến.

3. TRÁCH NHIỆM NGƯỜI DÙNG
Bạn chịu trách nhiệm hoàn toàn đối với nội dung tài liệu bạn tạo, dịch, mã hóa hoặc chia sẻ. Vui lòng ghi nhớ mật khẩu khi mã hóa PDF vì ứng dụng không lưu mật khẩu trên máy chủ.

4. QUYỀN SỞ HỮU TRÍ TUỆ
Ứng dụng QuickPDF Office, mã nguồn, giao diện và biểu trưng thuộc quyền sở hữu của Tuấn Anh (© 2026 Tuấn Anh). Nghiêm cấm sao chép hoặc phân phối trái phép.

5. LIÊN HỆ HỖ TRỢ
• Chủ sở hữu / Tác giả: Tuấn Anh
• Điện thoại / Zalo: 0355824060
• Email: anhdtt.lop9a8@gmail.com"""

    const val PRIVACY_TEXT = """CHÍNH SÁCH QUYỀN RIÊNG TƯ — QUICKPDF OFFICE
Cập nhật lần cuối: 2026

1. CAM KẾT BẢO MẬT DỮ LIỆU
QuickPDF Office xử lý toàn bộ tài liệu (PDF, Word, Excel, PowerPoint, ảnh scan, chữ ký, OCR và dịch Anh → Việt) trực tiếp trên thiết bị của bạn (On-Device). Chúng tôi KHÔNG thu thập, KHÔNG tải tài liệu lên máy chủ và KHÔNG chia sẻ dữ liệu người dùng cho bên thứ ba.

2. QUYỀN TRUY CẬP HỆ THỐNG
• Storage Access Framework (SAF): Ứng dụng chỉ truy cập đúng tệp bạn chủ động chọn qua trình chọn tệp Android, tuân thủ Scoped Storage của Google Play.
• Quyền Camera: Chỉ yêu cầu khi bạn dùng tính năng Chụp Scan tài liệu.
• Quyền Internet: Chỉ sử dụng để tải 1 lần gói mô hình dịch Anh – Việt (ML Kit On-Device) xuống bộ nhớ máy khi bạn kích hoạt tính năng Dịch tài liệu.

3. LIÊN HỆ
• Tác giả: Tuấn Anh
• SĐT / Zalo: 0355824060
• Email: anhdtt.lop9a8@gmail.com"""
}
