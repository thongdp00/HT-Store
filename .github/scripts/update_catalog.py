import json
import os
import re
import urllib.request
from collections import defaultdict

REPO = os.environ["GITHUB_REPOSITORY"]  # thongdp00/HT-Store
TOKEN = os.environ["GITHUB_TOKEN"]
TAG = "apps"
CATALOG_PATH = "catalog.json"

HEADERS = {
    "Authorization": f"Bearer {TOKEN}",
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
}


def api_request(url, method="GET"):
    req = urllib.request.Request(url, headers=HEADERS, method=method)
    with urllib.request.urlopen(req) as resp:
        if resp.status == 204:
            return None
        return json.loads(resp.read().decode("utf-8"))


def parse_apk_name(filename: str):
    """
    Tách tên ứng dụng và version từ tên file.
    Ví dụ:
      Aptoide.TV.5.1.3.apk       -> ('Aptoide.TV', '5.1.3')
      CloudStream.4.9.1-PRE.apk  -> ('CloudStream', '4.9.1-PRE')
      DL.Store.16.0.5.apk        -> ('DL.Store', '16.0.5')
    """
    base = re.sub(r"\.(apk|apks|xapk|zip)$", "", filename, flags=re.IGNORECASE)
    # Tìm đoạn version bắt đầu bằng dấu chấm/gạch ngang + số
    match = re.match(r"^(.*?)[._-](v?\d+(?:\.\d+)*(?:-[A-Za-z0-9.]+)?)$", base)
    if match:
        app_name = match.group(1)
        version = match.group(2)
        return app_name, version
    return base, ""


def main():
    # 1. Lấy thông tin release theo tag 'apps'
    release = api_request(f"https://api.github.com/repos/{REPO}/releases/tags/{TAG}")
    assets = release.get("assets", [])

    # 2. Nhóm các asset theo app_name (chuẩn hóa chữ thường để so sánh chính xác)
    grouped = defaultdict(list)
    for asset in assets:
        name = asset["name"]
        if not name.lower().endswith((".apk", ".apks", ".xapk", ".zip")):
            continue
        app_name, version = parse_apk_name(name)
        key = app_name.lower()
        grouped[key].append((asset, app_name, version))

    catalog = []
    deleted_count = 0

    # 3. Với mỗi ứng dụng: giữ bản mới nhất (theo updated_at), xóa bản cũ
    for key, items in sorted(grouped.items()):
        # Sắp xếp giảm dần theo thời gian cập nhật/upload
        items.sort(key=lambda x: x[0]["updated_at"], reverse=True)
        newest_asset, app_name, version = items[0]

        for old_asset, _, _ in items[1:]:
            print(f"Xóa bản cũ: {old_asset['name']} (thay bằng {newest_asset['name']})")
            delete_url = f"https://api.github.com/repos/{REPO}/releases/assets/{old_asset['id']}"
            api_request(delete_url, method="DELETE")
            deleted_count += 1

        catalog.append({
            "name": app_name.replace(".", " ").strip(),
            "file": newest_asset["name"],
            "version": version,
            "size": newest_asset["size"],
            "url": newest_asset["browser_download_url"],
            "updated_at": newest_asset["updated_at"],
        })

    # 4. Ghi lại catalog.json
    with open(CATALOG_PATH, "w", encoding="utf-8") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=2)

    print(f"Hoàn tất! Đã xóa {deleted_count} file cũ. Tổng số app trong catalog: {len(catalog)}")


if __name__ == "__main__":
    main()
