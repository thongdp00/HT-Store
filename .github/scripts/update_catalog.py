import json
import os
import re
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict

REPO = os.environ["GITHUB_REPOSITORY"]
TOKEN = os.environ["GITHUB_TOKEN"]
TAG = os.environ.get("RELEASE_TAG", "apps")
CATALOG_PATH = os.environ.get("CATALOG_PATH", "catalog.json").strip() or "catalog.json"

# Nguồn tham chiếu schema chuẩn trên nhánh main
RAW_CATALOG_URL = (
    os.environ.get("CATALOG_SOURCE_URL")
    or f"https://raw.githubusercontent.com/{REPO}/main/{CATALOG_PATH.lstrip('/')}"
)

ASSET_EXTENSIONS = (".apk", ".apks", ".xapk", ".zip")

API_HEADERS = {
    "Authorization": f"Bearer {TOKEN}",
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "HT-Store-Catalog-Updater",
}


def http_json(url: str, method: str = "GET", headers: dict | None = None):
    req = urllib.request.Request(url, headers=headers or {}, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        if resp.status == 204:
            return None
        return json.loads(resp.read().decode("utf-8"))


def get_all_release_assets(repo: str, tag: str) -> list[dict]:
    encoded_tag = urllib.parse.quote(tag, safe="")
    release = http_json(
        f"https://api.github.com/repos/{repo}/releases/tags/{encoded_tag}",
        headers=API_HEADERS,
    )
    release_id = release["id"]

    assets = []
    page = 1
    while True:
        batch = http_json(
            f"https://api.github.com/repos/{repo}/releases/{release_id}/assets?per_page=100&page={page}",
            headers=API_HEADERS,
        )
        if not batch:
            break
        assets.extend(batch)
        if len(batch) < 100:
            break
        page += 1
    return assets


def parse_version_tuple(version_str: str) -> tuple[int, ...]:
    return tuple(int(n) for n in re.findall(r"\d+", version_str or ""))


def parse_app_filename(filename: str) -> tuple[str, str, str]:
    base = re.sub(r"\.(apk|apks|xapk|zip)$", "", filename, flags=re.IGNORECASE)
    match = re.match(
        r"^(.*?)[._-](v?\d+(?:[._-]\d+)*(?:[-_.][A-Za-z0-9]+)*)$",
        base,
    )
    if match:
        raw_name, version = match.group(1), match.group(2).lstrip("vV")
    else:
        raw_name, version = base, ""

    display_name = re.sub(r"[._-]+", " ", raw_name).strip()
    canonical_key = re.sub(r"[^a-z0-9]+", "", display_name.lower())
    return canonical_key, display_name, version


def normalize_key(value: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", str(value or "").lower())


def parse_catalog_payload(data):
    if isinstance(data, dict):
        for wrapper in ("apps", "items", "data", "catalog"):
            if isinstance(data.get(wrapper), list):
                meta = {
                    "type": "dict",
                    "wrapper": wrapper,
                    "extra": {k: v for k, v in data.items() if k != wrapper},
                }
                return meta, data[wrapper]
        return {"type": "dict", "wrapper": "apps", "extra": dict(data)}, []
    if isinstance(data, list):
        return {"type": "list"}, data
    return {"type": "list"}, []


def load_reference_catalog(local_path: str, raw_url: str):
    """
    Ưu tiên đọc catalog.json hiện tại từ raw main (nếu có), fallback sang file local
    để giữ đúng cấu trúc wrapper và metadata của HT-Store.
    """
    candidates = []
    cache_bust_url = f"{raw_url}?t={os.environ.get('GITHUB_RUN_ID', 'local')}"
    try:
        raw_data = http_json(cache_bust_url, headers={"Accept": "application/json"})
        candidates.append(("raw", raw_data))
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
        print(f"Warn: không tải được {raw_url} ({exc}), thử file local.")

    if os.path.exists(local_path):
        try:
            with open(local_path, "r", encoding="utf-8") as f:
                candidates.append(("local", json.load(f)))
        except json.JSONDecodeError as exc:
            print(f"Warn: {local_path} lỗi JSON ({exc}).")

    chosen_meta = {"type": "list"}
    lookup = {}

    for source_name, data in candidates:
        meta, items = parse_catalog_payload(data)
        if source_name == "raw" and items:
            chosen_meta = meta
        elif source_name == "local" and not lookup:
            chosen_meta = meta

        for entry in items:
            if not isinstance(entry, dict):
                continue
            for field in ("id", "slug", "package", "package_name", "name", "title", "file"):
                val = entry.get(field)
                if val:
                    key = normalize_key(re.sub(r"\.(apk|apks|xapk|zip)$", "", str(val), flags=re.IGNORECASE))
                    if key:
                        lookup.setdefault(key, dict(entry))

    return chosen_meta, lookup


def detect_url_fields(old_entry: dict) -> list[str]:
    fields = [
        f for f in ("url", "apk_url", "download_url", "browser_download_url")
        if f in old_entry
    ]
    return fields or ["url"]


def main():
    meta, existing_lookup = load_reference_catalog(CATALOG_PATH, RAW_CATALOG_URL)
    assets = get_all_release_assets(REPO, TAG)

    grouped = defaultdict(list)
    for asset in assets:
        name = asset.get("name", "")
        if not name.lower().endswith(ASSET_EXTENSIONS):
            continue
        key, display_name, version = parse_app_filename(name)
        grouped[key].append((asset, display_name, version))

    updated_entries = []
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
            http_json(
                f"https://api.github.com/repos/{REPO}/releases/assets/{old_id}",
                method="DELETE",
                headers=API_HEADERS,
            )
            deleted_count += 1

        old_entry = existing_lookup.get(key) or {}
        entry = dict(old_entry)

        if not entry.get("name"):
            entry["name"] = display_name
        entry["version"] = version or entry.get("version", "")
        entry["file"] = newest_asset["name"]
        entry["size"] = newest_asset["size"]
        entry["updated_at"] = newest_asset["updated_at"]

        for url_field in detect_url_fields(old_entry):
            entry[url_field] = newest_asset["browser_download_url"]

        if "sha256" in old_entry and newest_asset.get("digest"):
            entry["sha256"] = newest_asset["digest"].removeprefix("sha256:")

        updated_entries.append(entry)

    updated_entries.sort(key=lambda x: str(x.get("name", "")).lower())

    parent_dir = os.path.dirname(CATALOG_PATH)
    if parent_dir:
        os.makedirs(parent_dir, exist_ok=True)

    if meta.get("type") == "dict":
        output = dict(meta.get("extra", {}))
        output[meta["wrapper"]] = updated_entries
    else:
        output = updated_entries

    with open(CATALOG_PATH, "w", encoding="utf-8") as f:
        json.dump(output, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print(
        f"Done. Path={CATALOG_PATH}, deleted_old_assets={deleted_count}, total_apps={len(updated_entries)}"
    )


if __name__ == "__main__":
    main()
