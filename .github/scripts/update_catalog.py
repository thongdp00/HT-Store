import hashlib
import json
import os
import re
import urllib.parse
import urllib.request
from collections import defaultdict

REPO = os.environ["GITHUB_REPOSITORY"]
TOKEN = os.environ["GITHUB_TOKEN"]
TAG = os.environ.get("RELEASE_TAG", "apps")
CATALOG_PATH = os.environ.get("CATALOG_PATH", "catalog.json").strip() or "catalog.json"
DEFAULT_NOTICE = os.environ.get(
    "CATALOG_NOTICE",
    "Chào mừng đến với HT Store, kho ứng dụng cho Android TV / Android Box",
)

ASSET_EXTENSIONS = (".apk", ".apks", ".xapk", ".zip", ".apk+")

HEADERS = {
    "Authorization": f"Bearer {TOKEN}",
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "HT-Store-Catalog-Updater",
}

# Bảng ánh xạ tên hiển thị tiếng Việt & danh mục mặc định cho các app đặc thù
APP_OVERRIDES = {
    "getoutvipf": ("Get Out VIP+F", "Thể thao"),
    "imediatv": ("iMedia TV", "Truyền hình"),
    "mxplayer": ("MX Player", "Trình phát video,duyệt web"),
    "rpnha": ("Rạp Nhà", "Phim truyện"),
    "ttcapp": ("Tất cả APP", "Tiện ích"),
    "trinhquanlyhotrotiepcan": ("Trình quản lý hỗ trợ tiếp cận", "Tiện ích"),
}


def api_request_json(url: str, method: str = "GET"):
    req = urllib.request.Request(url, headers=HEADERS, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        if resp.status == 204:
            return None
        return json.loads(resp.read().decode("utf-8"))


def compute_sha256_from_url(url: str) -> str:
    req = urllib.request.Request(
        url,
        headers={"Authorization": f"Bearer {TOKEN}", "User-Agent": "HT-Store-Catalog-Updater"},
    )
    h = hashlib.sha256()
    with urllib.request.urlopen(req, timeout=120) as resp:
        while True:
            chunk = resp.read(1024 * 256)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def format_size_human(num_bytes: int) -> str:
    if num_bytes < 1024 * 1024:
        val = num_bytes / 1024
        return f"{val:.0f} KB" if val >= 100 else f"{val:.1f} KB"
    if num_bytes < 1024 * 1024 * 1024:
        val = num_bytes / (1024 * 1024)
        if val >= 100:
            return f"{val:.0f} MB"
        if abs(val - round(val)) < 0.05:
            return f"{round(val)} MB"
        return f"{val:.2f} MB" if val < 10 else f"{val:.1f} MB"
    return f"{num_bytes / (1024 * 1024 * 1024):.2f} GB"


def normalize_key(value: str) -> str:
    cleaned = re.sub(r"\.(apk|apks|xapk|zip|apk\+)$", "", str(value or ""), flags=re.IGNORECASE)
    return re.sub(r"[^a-z0-9]+", "", cleaned.lower())


def parse_version_tuple(version_str: str) -> tuple[int, ...]:
    if (version_str or "").lower() == "apk+":
        return (0,)
    return tuple(int(n) for n in re.findall(r"\d+", version_str or ""))


def parse_app_filename(filename: str) -> tuple[str, str, str]:
    lower = filename.lower()
    if lower.endswith(".apk+"):
        base = filename[:-5]
        display = re.sub(r"[._-]+", " ", base).strip()
        return normalize_key(display), display, "apk+"

    base = re.sub(r"\.(apk|apks|xapk|zip)$", "", filename, flags=re.IGNORECASE)

    # Xử lý các file có hậu tố ngày/bản như iMedia.TV.25.08.06.B.apk
    imedia_match = re.match(r"^iMedia\.TV\.(.+)$", base, flags=re.IGNORECASE)
    if imedia_match:
        return "imediatv", "iMedia TV", imedia_match.group(1)

    # Xử lý MX.Player.v3.0.13.Premium.apk
    mx_match = re.match(r"^MX\.Player\.(v.+)$", base, flags=re.IGNORECASE)
    if mx_match:
        return "mxplayer", "MX Player", mx_match.group(1)

    match = re.match(
        r"^(.*?)[._-](v?\d+(?:[._-]\d+)*(?:[-_.][A-Za-z0-9]+)*)$",
        base,
    )
    if match:
        raw_name = match.group(1)
        version = match.group(2).lstrip("vV").replace("_", ".")
    else:
        raw_name = base
        version = "1.0" if lower.startswith("get.out.") else ""

    display_name = re.sub(r"[._-]+", " ", raw_name).strip()
    key = normalize_key(display_name)
    if key in APP_OVERRIDES:
        display_name, _ = APP_OVERRIDES[key]
    return key, display_name, version


def get_all_release_assets(repo: str, tag: str) -> list[dict]:
    encoded_tag = urllib.parse.quote(tag, safe="")
    release = api_request_json(f"https://api.github.com/repos/{repo}/releases/tags/{encoded_tag}")
    release_id = release["id"]

    assets = []
    page = 1
    while True:
        batch = api_request_json(
            f"https://api.github.com/repos/{repo}/releases/{release_id}/assets?per_page=100&page={page}"
        )
        if not batch:
            break
        assets.extend(batch)
        if len(batch) < 100:
            break
        page += 1
    return assets


def load_existing_catalog(path: str) -> tuple[str, dict[str, dict]]:
    notice = DEFAULT_NOTICE
    lookup: dict[str, dict] = {}

    if not os.path.exists(path):
        return notice, lookup

    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except Exception:
        return notice, lookup

    if isinstance(data, dict):
        notice = data.get("notice") or notice
        items = data.get("apps") if isinstance(data.get("apps"), list) else []
    elif isinstance(data, list):
        items = data
    else:
        items = []

    for entry in items:
        if not isinstance(entry, dict):
            continue
        for candidate in (entry.get("name"), entry.get("file")):
            key = normalize_key(candidate)
            if key:
                lookup.setdefault(key, dict(entry))
    return notice, lookup


def main():
    notice, existing_lookup = load_existing_catalog(CATALOG_PATH)
    assets = get_all_release_assets(REPO, TAG)

    grouped = defaultdict(list)
    for asset in assets:
        name = asset.get("name", "")
        if not name.lower().endswith(ASSET_EXTENSIONS):
            continue
        key, display_name, version = parse_app_filename(name)
        grouped[key].append((asset, display_name, version))

    apps = []
    deleted_count = 0

    for key in sorted(grouped.keys()):
        items = grouped[key]
        items.sort(
            key=lambda x: (parse_version_tuple(x[2]), x[0].get("updated_at", "")),
            reverse=True,
        )
        newest_asset, display_name, version = items[0]

        for old_asset, _, _ in items[1:]:
            old_id = old_asset["id"]
            print(f"Deleting old asset: {old_asset['name']} (id={old_id}) -> keeping {newest_asset['name']}")
            api_request_json(
                f"https://api.github.com/repos/{REPO}/releases/assets/{old_id}",
                method="DELETE",
            )
            deleted_count += 1

        old_entry = existing_lookup.get(key) or {}
        override_name, override_cat = APP_OVERRIDES.get(key, (None, None))

        final_name = old_entry.get("name") or override_name or display_name
        final_category = old_entry.get("category") or override_cat or "Ứng dụng khác"
        final_icon = old_entry.get("icon") or ""

        # Tái sử dụng sha256 cũ nếu trùng tên file; nếu đổi file mới thì tính lại từ asset
        if old_entry.get("file") == newest_asset["name"] and old_entry.get("sha256"):
            sha256 = old_entry["sha256"]
        elif newest_asset.get("digest"):
            sha256 = newest_asset["digest"].removeprefix("sha256:")
        else:
            print(f"Computing sha256 for {newest_asset['name']}...")
            sha256 = compute_sha256_from_url(newest_asset["browser_download_url"])

        apps.append({
            "name": final_name,
            "version": version or old_entry.get("version", ""),
            "category": final_category,
            "icon": final_icon,
            "file": newest_asset["name"],
            "size": format_size_human(int(newest_asset.get("size", 0))),
            "sha256": sha256,
            "url": newest_asset["browser_download_url"],
        })

    apps.sort(key=lambda x: x["name"].lower())

    output = {
        "notice": notice,
        "apps": apps,
    }

    parent = os.path.dirname(CATALOG_PATH)
    if parent:
        os.makedirs(parent, exist_ok=True)

    with open(CATALOG_PATH, "w", encoding="utf-8") as f:
        json.dump(output, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print(f"Done. Path={CATALOG_PATH}, deleted_old_assets={deleted_count}, total_apps={len(apps)}")


if __name__ == "__main__":
    main()
