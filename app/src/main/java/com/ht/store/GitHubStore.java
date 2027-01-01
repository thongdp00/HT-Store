package com.ht.store;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lists and downloads the files attached to the repository's GitHub Releases. */
final class GitHubStore {
    private static final String RELEASES =
            "https://api.github.com/repos/" + BuildConfig.STORE_REPO + "/releases?per_page=100";
    private static final Pattern SELF = Pattern.compile("HTStore-1\\.0\\.(\\d+)\\.apk");

    static final class Item {
        String name;
        String title;
        String url;
        long size;
        String category = "Ứng dụng khác", version = "", icon = "", banner = "";
        /** Build number if this file is HT Store itself, otherwise 0. */
        int selfBuild;
    }

    private GitHubStore() {}

    static final class Catalog {
        String notice = "Chào mừng đến với HT Store";
        List<Item> apps = new ArrayList<>();
        Item update;
    }

    /** Blocking. Release files, arranged by catalog.json in the repository root if present. */
    static Catalog catalog() throws IOException {
        Catalog result = new Catalog();
        List<Item> files = new ArrayList<>();
        for (Item item : list()) {
            if (item.selfBuild == 0) files.add(item);
            else if (item.selfBuild > BuildConfig.VERSION_CODE
                    && (result.update == null || item.selfBuild > result.update.selfBuild)) {
                result.update = item;
            }
        }
        try {
            HttpURLConnection c = open("https://raw.githubusercontent.com/"
                    + BuildConfig.STORE_REPO + "/HEAD/catalog.json");
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                copy(in, out);
                JSONObject json = new JSONObject(out.toString("UTF-8"));
                result.notice = json.optString("notice", result.notice);
                JSONArray apps = json.optJSONArray("apps");
                for (int i = 0; apps != null && i < apps.length(); i++) {
                    JSONObject a = apps.getJSONObject(i);
                    Item item = null;
                    String file = a.optString("file");
                    for (Item f : files) if (f.name.equals(file)) item = f;
                    if (item != null) {
                        files.remove(item);
                    } else {
                        String url = a.optString("url");
                        if (!url.startsWith("https://")) continue;
                        item = new Item();
                        item.url = url;
                        item.name = UploadServer.safeName(file.isEmpty()
                                ? url.substring(url.lastIndexOf('/') + 1) : file);
                        if (item.name == null) continue;
                    }
                    item.category = a.optString("category", item.category);
                    item.version = a.optString("version");
                    item.icon = a.optString("icon");
                    item.banner = a.optString("banner");
                    String title = a.optString("name");
                    item.title = title.isEmpty() ? item.name : title;
                    result.apps.add(item);
                }
            } finally {
                c.disconnect();
            }
        } catch (IOException | JSONException e) {
            result.notice = "Chưa đọc được catalog.json, đang hiển thị file trong Releases";
        }
        result.apps.addAll(files);
        return result;
    }

    /** Blocking. */
    static List<Item> list() throws IOException {
        HttpURLConnection c = open(RELEASES);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            JSONArray releases = new JSONArray(out.toString("UTF-8"));
            List<Item> items = new ArrayList<>();
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.getJSONObject(i);
                if (release.optBoolean("draft")) continue;
                JSONArray assets = release.getJSONArray("assets");
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject a = assets.getJSONObject(j);
                    Item item = new Item();
                    // Also drops any path characters before the name is used as a file name.
                    item.name = UploadServer.safeName(a.getString("name"));
                    if (item.name == null) continue;
                    item.title = item.name;
                    item.url = a.getString("browser_download_url");
                    item.size = a.getLong("size");
                    Matcher m = SELF.matcher(item.name);
                    if (m.matches()) item.selfBuild = Integer.parseInt(m.group(1));
                    items.add(item);
                }
            }
            return items;
        } catch (JSONException | NumberFormatException e) {
            throw new IOException("Dữ liệu từ GitHub không hợp lệ", e);
        } finally {
            c.disconnect();
        }
    }

    /** Blocking. Writes to a temporary file first, so a broken download is never installed. */
    static File download(Item item, File dir) throws IOException {
        File part = new File(dir, item.name + ".part");
        File target = new File(dir, item.name);
        HttpURLConnection c = open(item.url);
        try {
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                copy(in, out);
            }
            if (item.size > 0 && part.length() != item.size) throw new IOException("Tải chưa đủ file");
            if (!part.renameTo(target)) throw new IOException("Không lưu được file");
            return target;
        } finally {
            part.delete();
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "HTStore");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new IOException("GitHub trả về lỗi " + code);
        }
        return c;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
