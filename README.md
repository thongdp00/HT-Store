# HT Store

Trình cài APK cho Android TV / Android Box (Android 5.0 trở lên).

## Build bằng GitHub Actions
1. Tạo repository mới (để Public nếu dùng kho GitHub) trên GitHub.
2. Giải nén và tải TOÀN BỘ nội dung thư mục này lên nhánh `main`, gồm cả thư mục ẩn `.github`.
   ```
   git init -b main && git add . && git commit -m "HT Store"
   git remote add origin https://github.com/<tai-khoan>/<repo>.git
   git push -u origin main
   ```
3. Mở tab **Actions** > **Build HT Store** > chờ chạy xong > tải **HTStore-apk** ở mục Artifacts.
4. Muốn tạo Release: `git tag v1.0 && git push origin v1.0`.

## Khóa ký (nên làm trước khi cài bản đầu tiên)
Không có khóa cố định thì mỗi lần build ký bằng một khóa khác nhau, TV sẽ không cho cài đè bản mới.

1. Tạo khóa (cần Java):
   `keytool -genkeypair -v -keystore htstore.jks -alias htstore -keyalg RSA -keysize 2048 -validity 10000`
2. Đổi sang base64:
   - Linux/macOS: `base64 < htstore.jks > htstore.txt`
   - Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\htstore.jks")) > htstore.txt`
3. Vào repo > Settings > Secrets and variables > Actions, thêm:
   - `KEYSTORE_BASE64`: nội dung `htstore.txt`
   - `KEYSTORE_PASSWORD`: mật khẩu đã đặt
   - `KEY_ALIAS`: `htstore`
4. Cất `htstore.jks` cẩn thận, không đưa vào repo.

## Đưa APK lên kho từ máy tính
1. Mở trang repo > **Releases** > **Kho ứng dụng** (tag `apps`) > **Edit**.
2. Kéo thả file APK / APK+ / APKS / XAPK / APKM / ZIP vào, bấm **Update release**.
3. Trên TV: **Kho trên GitHub** > **Tải lại danh sách** > chọn file để tải và cài.

Repo phải để **Public**. Ai cũng tải được các file trong kho.
Cập nhật HT Store qua mạng cần có khóa ký cố định (mục trên).

## Sắp xếp giao diện bằng catalog.json
Thêm mỗi ứng dụng vào `apps` (ảnh phải là link https, định dạng PNG/JPG/WebP):
```json
{"name": "Tên ứng dụng", "category": "Xem Phim", "version": "1.0",
 "file": "ten-file-trong-kho.apk", "icon": "https://...", "banner": "https://..."}
```
File chưa khai báo sẽ nằm ở mục "Ứng dụng khác". Nút ⚙ mở các chức năng còn lại.

## Sử dụng
- Lần cài đầu: cho phép HT Store "cài ứng dụng không rõ nguồn gốc" khi được hỏi.
- **Gửi từ máy tính:** mở mục này trên TV, nhập địa chỉ vào trình duyệt máy tính, nhập mã PIN, kéo thả file.
  Máy tính và TV phải cùng mạng. Chỉ dùng trong mạng nhà, vì kết nối không mã hóa.
- **USB / Download:** bấm "Tìm trong USB / Download" và cấp quyền.
- Nút mũi tên để di chuyển, OK để chọn, Back để quay về menu.
- Định dạng: APK, APKS, XAPK, APKM, APK+ (gói nén chứa nhiều APK).
- XAPK có dữ liệu OBB: cấp quyền bộ nhớ trước khi cài. Một số máy Android 11+ có thể chặn chép OBB.
