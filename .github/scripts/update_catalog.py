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

ASSET_EXTENSIONS = (".apk", ".apks", ".xapk", ".zip")

HEADERS = {
    "Authorization": f"Bearer {TOKEN}",
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "HT-Store-Catalog-Updater",
}


def api_request(url: str, method: str = "GET"):
    req = urllib.request.Request(url, headers=HEADERS, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        if resp.status == 204:
            return None
        return json.loads(resp.read().decode("utf-8"))


def get_all_release_assets(repo: str, tag: str) -> list[dict]:
    encoded_tag = urllib.parse.quote(tag, safe="")
    release = api_request(f"https://api.github.com/repos/{repo}/releases/tags/{encoded_tag}")
    release_id = release["id"]

    assets = []
    page = 1
    while True:
        batch = api_request(
            f"https://api.github.com/repos/{repo}/releases/{release_id}/assets?per_page=100&page={page}"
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
    """
    Trả về (canonical_key, name, version) khớp với catalog.json của HT-Store.
    Xử lý các trường hợp đặc biệt như MX.Player.v3.0.13.Premium.apk,
    iMedia.TV.25.08.06.B.apk, Get.Out.VIP+F.apk, Kiki_24.01.01.apk.
    """
    base = re.sub(r"\.(apk|apks|xapk|zip)$", "", filename, flags=re.IGNORECASE)

    # Tách version có tiền tố v/V ở giữa (vd: MX.Player.v3.0.13.Premium)
    v_match = re.match(r"^(.*?)[._-]v(\d+(?:[._-]\d+)*)(?:[._-](.+))?$", base, flags=re.IGNORECASE)
    if v_match and not re.match(r"^\d+(?:[._-]\d+)*$", v_match.group(1)):
        raw_name = v_match.group(1)
        version = v_match.group(2).replace("_", ".")
        suffix = re.sub(r"[._-]+", " ", v_match.group(3) or "").strip()
        name = f"{re.sub(r'[._-]+', ' ', raw_name).strip()} {suffix}".strip()
    else:
        match = re.match(
            r"^(.*?)[._-](v?\d+(?:[._-]\d+)*(?:-[A-Za-z0-9]+)*)$",
            base,
        )
        if match:
            raw_name = match.group(1)
            version = match.group(2).lstrip("vV").replace("_", ".")
        else:
            raw_name = base
            version = ""
        name = re.sub(r"[._-]+", " ", raw_name).strip()

    canonical_key = re.sub(r"[^a-z0-9]+", "", name.lower())
    return canonical_key, name, version


def load_existing_names(path: str) -> dict[str, str]:
    if not os.path.exists(path):
        return {}
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except Exception:
        return {}
    if not isinstance(data, list):
        return {}
    names = {}
    for item in data:
        if isinstance(item, dict) and item.get("name"):
            key = re.sub(r"[^a-z0-9]+", "", str(item["name"]).lower())
            names.setdefault(key, str(item["name"]))
    return names


def main():
    existing_names = load_existing_names(CATALOG_PATH)
    assets = get_all_release_assets(REPO, TAG)

    grouped = defaultdict(list)
    for asset in assets:
        name = asset.get("name", "")
        if not name.lower().endswith(ASSET_EXTENSIONS):
            continue
        key, display_name, version = parse_app_filename(name)
        grouped[key].append((asset, display_name, version))

    catalog = []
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
            api_request(f"https://api.github.com/repos/{REPO}/releases/assets/{old_id}", method="DELETE")
            deleted_count += 1

        # Giữ tên hiển thị chuẩn nếu đã có trong catalog.json cũ (vd: "Aptoide TV", "MX Player")
        final_name = existing_names.get(key) or display_name

        catalog.append({
            "name": final_name,
            "file": newest_asset["name"],
            "version": version,
            "size": newest_asset["size"],
            "url": newest_asset["browser_download_url"],
            "updated_at": newest_asset["updated_at"],
        })

    catalog.sort(key=lambda x: x["name"].lower())

    parent = os.path.dirname(CATALOG_PATH)
    if parent:
        os.makedirs(parent, exist_ok=True)

    with open(CATALOG_PATH, "w", encoding="utf-8") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print(f"Done. Path={CATALOG_PATH}, deleted_old_assets={deleted_count}, total_apps={len(catalog)}")


if __name__ == "__main__":
    main()
