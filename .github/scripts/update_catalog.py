import hashlib
import json
import os
import re
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict

REPO = os.environ["GITHUB_REPOSITORY"]
TOKEN = os.environ["GITHUB_TOKEN"]
TAG = os.environ.get("RELEASE_TAG", "apps")
BRANCH = (
    os.environ.get("GITHUB_REF_NAME")
    or os.environ.get("CATALOG_BRANCH")
    or "main"
)
CATALOG_PATH = os.environ.get("CATALOG_PATH", "catalog.json").strip() or "catalog.json"
ICON_DIR = os.environ.get("ICON_DIR", "icon").strip() or "icon"
KEEP_MISSING_APPS = os.environ.get("KEEP_MISSING_APPS", "1").strip() != "0"

DEFAULT_NOTICE = os.environ.get(
    "CATALOG_NOTICE",
    "Chào mừng đến với HT Store, kho ứng dụng cho Android TV / Android Box",
)

ASSET_EXTENSIONS = (".apk", ".apks", ".xapk", ".zip", ".apk+")
ICON_EXT_PRIORITY = (".webp", ".png", ".jpg", ".jpeg")

HEADERS = {
    "Authorization": f"Bearer {TOKEN}",
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "HT-Store-Catalog-Updater",
}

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
        headers={
            "Authorization": f"Bearer {TOKEN}",
            "User-Agent": "HT-Store-Catalog-Updater",
        },
    )
    h = hashlib.sha256()
    with urllib.request.urlopen(req, timeout=180) as resp:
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


def strip_diacritics(text: str) -> str:
    normalized = unicodedata.normalize("NFD", text or "")
    without_marks = "".join(ch for ch in normalized if unicodedata.category(ch) != "Mn")
    return without_marks.replace("đ", "d").replace("Đ", "D")


def normalize_key(value: str) -> str:
    cleaned = re.sub(
        r"\.(apk|apks|xapk|zip|apk\+)$", "", str(value or ""), flags=re.IGNORECASE
    )
    return re.sub(r"[^a-z0-9]+", "", strip_diacritics(cleaned).lower())


def icon_norm_key(value: str) -> str:
    cleaned = re.sub(r"\.(webp|png|jpe?g)$", "", str(value or ""), flags=re.IGNORECASE)
    return re.sub(r"[^a-z0-9]+", "", strip_diacritics(cleaned).lower())


def build_icon_index(icon_dir: str) -> dict[str, str]:
    index: dict[str, tuple[int, str]] = {}
    if not os.path.isdir(icon_dir):
        return {}

    for entry in sorted(os.listdir(icon_dir)):
        full_path = os.path.join(icon_dir, entry)
        if not os.path.isfile(full_path):
            continue
        lower = entry.lower()
        ext_rank = next(
            (i for i, ext in enumerate(ICON_EXT_PRIORITY) if lower.endswith(ext)),
            None,
        )
        if ext_rank is None:
            continue

        key = icon_norm_key(entry)
        if not key:
            continue

        prev = index.get(key)
        if prev is None or ext_rank < prev[0]:
            index[key] = (ext_rank, entry)

    return {k: v[1] for k, v in index.items()}


def resolve_icon_url(
    old_icon: str,
    final_name: str,
    file_name: str,
    icon_index: dict[str, str],
) -> str:
    if old_icon and str(old_icon).strip():
        return str(old_icon).strip()

    candidates = [
        icon_norm_key(final_name),
        icon_norm_key(
            re.sub(
                r"\.(apk|apks|xapk|zip|apk\+)$", "", file_name, flags=re.IGNORECASE
            )
        ),
    ]
    for key in candidates:
        if key and key in icon_index:
            matched_file = urllib.parse.quote(icon_index[key])
            return f"https://raw.githubusercontent.com/{REPO}/{BRANCH}/{ICON_DIR}/{matched_file}"

    return ""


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

    imedia_match = re.match(r"^iMedia\.TV\.(.+)$", base, flags=re.IGNORECASE)
    if imedia_match:
        return "imediatv", "iMedia TV", imedia_match.group(1)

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
    release = api_request_json(
        f"https://api.github.com/repos/{repo}/releases/tags/{encoded_tag}"
    )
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
    icon_index = build_icon_index(ICON_DIR)
    assets = get_all_release_assets(REPO, TAG)

    grouped = defaultdict(list)
    for asset in assets:
        name = asset.get("name", "")
        if not name.lower().endswith(ASSET_EXTENSIONS):
            continue
        key, display_name, version = parse_app_filename(name)
        grouped[key].append((asset, display_name, version))

    apps = []
    seen_keys = set()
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
            print(
                f"Deleting old asset: {old_asset['name']} (id={old_id}) -> keeping {newest_asset['name']}"
            )
            api_request_json(
                f"https://api.github.com/repos/{REPO}/releases/assets/{old_id}",
                method="DELETE",
            )
            deleted_count += 1

        old_entry = existing_lookup.get(key) or {}
        override_name, override_cat = APP_OVERRIDES.get(key, (None, None))

        final_name = old_entry.get("name") or override_name or display_name
        final_category = old_entry.get("category") or override_cat or "Ứng dụng khác"
        final_icon = resolve_icon_url(
            old_entry.get("icon", ""),
            final_name,
            newest_asset["name"],
            icon_index,
        )

        if old_entry.get("file") == newest_asset["name"] and old_entry.get("sha256"):
            sha256 = old_entry["sha256"]
        elif newest_asset.get("digest"):
            sha256 = newest_asset["digest"].removeprefix("sha256:")
        else:
            try:
                print(f"Computing sha256 for {newest_asset['name']}...")
                sha256 = compute_sha256_from_url(newest_asset["browser_download_url"])
            except (urllib.error.URLError, TimeoutError) as exc:
                print(f"Warn: sha256 failed for {newest_asset['name']} ({exc})")
                sha256 = old_entry.get("sha256", "")

        apps.append(
            {
                "name": final_name,
                "version": version or old_entry.get("version", ""),
                "category": final_category,
                "icon": final_icon,
                "file": newest_asset["name"],
                "size": format_size_human(int(newest_asset.get("size", 0))),
                "sha256": sha256,
                "url": newest_asset["browser_download_url"],
            }
        )
        seen_keys.add(normalize_key(final_name))
        seen_keys.add(key)

    if KEEP_MISSING_APPS:
        unique_old = {}
        for k, entry in existing_lookup.items():
            entry_key = normalize_key(entry.get("name") or k)
            if entry_key and entry_key not in seen_keys:
                unique_old[entry_key] = entry
        for entry_key, entry in unique_old.items():
            final_name = entry.get("name") or entry_key
            final_icon = resolve_icon_url(
                entry.get("icon", ""),
                final_name,
                entry.get("file", ""),
                icon_index,
            )
            apps.append(
                {
                    "name": final_name,
                    "version": entry.get("version", ""),
                    "category": entry.get("category") or "Ứng dụng khác",
                    "icon": final_icon,
                    "file": entry.get("file", ""),
                    "size": entry.get("size", ""),
                    "sha256": entry.get("sha256", ""),
                    "url": entry.get("url", ""),
                }
            )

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

    print(
        f"Done. Path={CATALOG_PATH}, deleted_old_assets={deleted_count}, total_apps={len(apps)}"
    )


if __name__ == "__main__":
    main()
