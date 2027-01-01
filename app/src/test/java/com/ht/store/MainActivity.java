package com.ht.store;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int TAB_FILES = 0;
    private static final int TAB_UPLOAD = 1;
    private static final int TAB_APPS = 2;
    private static final int TAB_STORE = 3;

    private GitHubStore.Catalog catalog;
    private boolean loading;
    private String query = "";
    private View settings;
    private TextView notice;
    private final Map<String, Bitmap> images = new java.util.HashMap<>();
    private final java.util.concurrent.ExecutorService loader =
            java.util.concurrent.Executors.newFixedThreadPool(3);
    private LinearLayout content;
    private ScrollView scroll;
    private File inbox;
    private UploadServer server;
    private int port;
    private int tab = TAB_STORE;
    private boolean scanStorage;
    private boolean installing;
    private boolean downloading;
    private int generation;

    private final BroadcastReceiver packageChanges = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (tab == TAB_APPS) show(TAB_APPS);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        File external = getExternalFilesDir(null);
        inbox = new File(external != null ? external : getFilesDir(), "inbox");
        inbox.mkdirs();
        server = new UploadServer(inbox, readAsset("upload.html"), this::onUploaded);
        buildLayout();

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addDataScheme("package");
        registerReceiver(packageChanges, filter); // System broadcasts need no export flag.

        show(TAB_STORE);
        settings.requestFocus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            port = server.start(8888);
        } catch (IOException e) {
            port = 0;
            toast("Không mở được máy chủ nhận file");
        }
        show(tab);
    }

    @Override
    protected void onStop() {
        server.stop();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packageChanges);
        super.onDestroy();
    }

    // ---------- Layout ----------

    private void buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(16), dp(20), 0);
        root.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF07052B, 0xFF3A0CA3, 0xFF0B0840}));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        bar.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));

        notice = new TextView(this);
        notice.setTextColor(0xFF9FD0FF);
        notice.setSingleLine(true);
        notice.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        notice.setMarqueeRepeatLimit(-1);
        notice.setSelected(true);
        notice.setBackgroundColor(0x22FFFFFF);
        notice.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = lp.rightMargin = dp(12);
        bar.addView(notice, lp);

        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint("Tìm...");
        search.setSingleLine(true);
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(0xAAFFFFFF);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) {}
            public void afterTextChanged(android.text.Editable e) {
                query = e.toString().trim().toLowerCase(java.util.Locale.ROOT);
                show(TAB_STORE);
            }
        });
        search.setVisibility(View.GONE);
        bar.addView(search, new LinearLayout.LayoutParams(dp(140), dp(48)));
        settings = button("⚙", v -> menu());
        bar.addView(settings, new LinearLayout.LayoutParams(dp(56), dp(48)));
        root.addView(bar);

        scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(16));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private void menu() {
        String[] items = {"Trang chủ", "Ứng dụng đã cài", "Tải lại kho"};
        int[] pages = {TAB_STORE, TAB_APPS, TAB_STORE};
        new AlertDialog.Builder(this).setItems(items, (d, i) -> {
            if (i == 2) catalog = null;
            show(pages[i]);
        }).show();
    }

    private void show(int which) {
        boolean focusInContent = content.hasFocus();
        tab = which;
        generation++;
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        if (which == TAB_FILES) showFiles();
        else if (which == TAB_UPLOAD) showUpload();
        else if (which == TAB_APPS) showApps();
        else showStore();
        // Rebuilding removes the focused view, so put the focus somewhere sensible.
        if (focusInContent && !content.requestFocus()) settings.requestFocus();
    }

    @Override
    public void onBackPressed() {
        if (tab != TAB_STORE) {
            show(TAB_STORE);
            settings.requestFocus();
        } else super.onBackPressed();
    }

    // ---------- Files ----------

    private void showFiles() {
        title("Chọn file để cài đặt");
        content.addView(button(scanStorage ? "Quét lại USB / Download" : "Tìm trong USB / Download",
                v -> requestStorageAndScan()), rowParams());
        final int mine = generation;
        final boolean scan = scanStorage;
        note("Đang tìm file...");
        new Thread(() -> {
            List<File> files = new ArrayList<>();
            collect(inbox, 1, files);
            if (scan) {
                collect(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), 3, files);
                File[] volumes = new File("/storage").listFiles();
                if (volumes != null) {
                    for (File v : volumes) {
                        if (!v.getName().equals("emulated") && !v.getName().equals("self")) collect(v, 3, files);
                    }
                }
            }
            runOnUiThread(() -> {
                if (mine != generation || isDestroyed()) return;
                content.removeViewAt(content.getChildCount() - 1);
                if (files.isEmpty()) note("Chưa có file. Vào “Gửi từ máy tính” để chuyển APK sang TV.");
                for (File f : files) fileRow(f);
            });
        }).start();
    }

    private static void collect(File dir, int depth, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= 200) return;
            if (f.isDirectory()) {
                if (depth > 1) collect(f, depth - 1, out);
            } else if (UploadServer.isPackageName(f.getName())) {
                out.add(f);
            }
        }
    }

    private void fileRow(File f) {
        LinearLayout row = new LinearLayout(this);
        Button install = button(f.getName() + "  ·  " + Formatter.formatFileSize(this, f.length()),
                v -> install(f));
        install.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        row.addView(install, new LinearLayout.LayoutParams(0, dp(60), 1));
        Button delete = button("Xóa", v -> new AlertDialog.Builder(this)
                .setMessage("Xóa " + f.getName() + "?")
                .setNegativeButton("Không", null)
                .setPositiveButton("Xóa", (d, w) -> {
                    if (!f.delete()) toast("Không xóa được file này");
                    show(TAB_FILES);
                }).show());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(90), dp(60));
        lp.leftMargin = dp(8);
        row.addView(delete, lp);
        content.addView(row, rowParams());
    }

    private void install(File file) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("Hãy cho phép HT Store cài ứng dụng, rồi bấm cài lại");
            openSettings(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())), Settings.ACTION_SECURITY_SETTINGS);
            return;
        }
        if (installing) {
            toast("Đang xử lý một file khác");
            return;
        }
        installing = true;
        toast("Đang chuẩn bị cài " + file.getName());
        Context app = getApplicationContext();
        new Thread(() -> {
            String message;
            try {
                message = Installer.install(app, file);
            } catch (IOException | RuntimeException e) {
                message = "Không cài được: " + e.getMessage();
            }
            final String result = message;
            runOnUiThread(() -> {
                installing = false;
                if (result != null) toast(result);
            });
        }).start();
    }

    private void requestStorageAndScan() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                toast("Bật quyền “Truy cập mọi file” cho HT Store, rồi bấm lại");
                openSettings(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())),
                        Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                return;
            }
        } else if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
            return;
        }
        scanStorage = true;
        show(TAB_FILES);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            scanStorage = true;
            show(TAB_FILES);
        }
    }

    private void openSettings(Intent first, String fallback) {
        try {
            startActivity(first);
        } catch (RuntimeException e) {
            try {
                startActivity(new Intent(fallback));
            } catch (RuntimeException e2) {
                toast("Hãy mở Cài đặt của TV để cấp quyền");
            }
        }
    }

    // ---------- GitHub store ----------

    private void showStore() {
        if (catalog == null) {
            note("Đang tải kho ứng dụng...");
            loadCatalog();
            return;
        }
        notice.setText(catalog.notice);
        if (catalog.update != null) {
            content.addView(button("Cập nhật HT Store 1.0." + catalog.update.selfBuild,
                    v -> download(catalog.update)), rowParams());
        }
        Map<String, LinearLayout> rows = new LinkedHashMap<>();
        for (GitHubStore.Item item : catalog.apps) {
            if (!item.title.toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
            LinearLayout row = rows.get(item.category);
            if (row == null) {
                text(item.category, 18, Color.WHITE);
                android.widget.HorizontalScrollView h = new android.widget.HorizontalScrollView(this);
                row = new LinearLayout(this);
                row.setPadding(dp(4), dp(6), dp(4), dp(6));
                h.addView(row);
                content.addView(h);
                rows.put(item.category, row);
            }
            card(row, item);
        }
        if (rows.isEmpty()) note(query.isEmpty() ? "Kho chưa có ứng dụng nào." : "Không tìm thấy.");
    }

    private void loadCatalog() {
        if (loading) return;
        loading = true;
        new Thread(() -> {
            GitHubStore.Catalog found = null;
            String error = null;
            try {
                found = GitHubStore.catalog();
            } catch (IOException | RuntimeException e) {
                error = e.getMessage();
            }
            final GitHubStore.Catalog result = found;
            final String problem = error;
            runOnUiThread(() -> {
                loading = false;
                if (isDestroyed()) return;
                catalog = result;
                if (tab != TAB_STORE) return;
                if (result != null) {
                    show(TAB_STORE);
                } else {
                    content.removeAllViews();
                    note("Không tải được: " + problem);
                    content.addView(button("Thử lại", v -> show(TAB_STORE)), rowParams());
                }
            });
        }).start();
    }

    private void card(LinearLayout row, GitHubStore.Item item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setFocusable(true);
        card.setPadding(dp(3), dp(3), dp(3), dp(3));
        card.setBackground(frame(false));
        card.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(frame(focus));
            v.animate().scaleX(focus ? 1.06f : 1f).scaleY(focus ? 1.06f : 1f).setDuration(120);
        });
        card.setOnClickListener(v -> download(item));

        ImageView banner = new ImageView(this);
        // The app's own icon is its banner, unless the catalog gives a real one.
        boolean wide = !item.banner.isEmpty();
        banner.setScaleType(wide ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        image(banner, wide ? item.banner : item.icon);
        card.addView(banner, new LinearLayout.LayoutParams(-1, dp(68)));

        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        image(icon, item.icon);
        info.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView label = new TextView(this);
        label.setText(item.title + (item.version.isEmpty() ? "" : "\nPhiên bản: " + item.version));
        label.setTextColor(Color.WHITE);
        label.setTextSize(11);
        label.setMaxLines(2);
        label.setGravity(Gravity.CENTER);
        info.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
        card.addView(info, new LinearLayout.LayoutParams(-1, dp(36)));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(132), -2);
        lp.rightMargin = dp(14);
        row.addView(card, lp);
    }

    private android.graphics.drawable.Drawable frame(boolean focus) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(0x44FFFFFF);
        d.setCornerRadius(dp(8));
        if (focus) d.setStroke(dp(3), Color.WHITE);
        return d;
    }

    private void image(ImageView view, String url) {
        view.setImageResource(android.R.drawable.sym_def_app_icon);
        if (!url.startsWith("https://")) return;
        view.setTag(url);
        Bitmap cached = images.get(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        loader.execute(() -> {
            try (InputStream in = new java.net.URL(url).openStream()) {
                Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
                if (b == null) return;
                if (b.getWidth() > 480) {
                    b = Bitmap.createScaledBitmap(b, 480, Math.max(1, b.getHeight() * 480 / b.getWidth()), true);
                }
                final Bitmap small = b;
                runOnUiThread(() -> {
                    images.put(url, small);
                    if (url.equals(view.getTag())) view.setImageBitmap(small);
                });
            } catch (IOException | RuntimeException ignored) {
                // Keep the generic placeholder.
            }
        });
    }

    private void download(GitHubStore.Item item) {
        if (downloading) {
            toast("Đang tải một file khác");
            return;
        }
        downloading = true;
        toast("Đang tải " + item.name);
        new Thread(() -> {
            File file = null;
            String error = null;
            try {
                file = GitHubStore.download(item, inbox);
            } catch (IOException | RuntimeException e) {
                error = e.getMessage();
            }
            final File done = file;
            final String problem = error;
            runOnUiThread(() -> {
                downloading = false;
                if (isDestroyed()) return;
                if (done != null) install(done);
                else toast("Không tải được: " + problem);
            });
        }).start();
    }

    // ---------- Upload from computer ----------

    private void showUpload() {
        title("Gửi APK từ máy tính");
        String ip = localIp();
        if (ip == null || port == 0) {
            note("Chưa có mạng. Hãy kết nối TV vào cùng mạng Wi-Fi/LAN với máy tính.");
            content.addView(button("Thử lại", v -> show(TAB_UPLOAD)), rowParams());
            return;
        }
        String url = "http://" + ip + ":" + port;
        note("1. Máy tính (hoặc điện thoại) dùng cùng mạng với TV\n2. Mở trình duyệt, nhập địa chỉ:");
        big(url);
        note("3. Nhập mã PIN:");
        big(server.pin());
        note("Hoặc quét mã QR bằng điện thoại. Giữ HT Store đang mở trong lúc gửi.");
        Bitmap qr = qr(url + "/#" + server.pin(), dp(180));
        if (qr != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(qr);
            content.addView(image, new LinearLayout.LayoutParams(dp(180), dp(180)));
        }
    }

    private void onUploaded(File file) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (tab == TAB_FILES) show(TAB_FILES);
            new AlertDialog.Builder(this)
                    .setTitle("Đã nhận file")
                    .setMessage(file.getName())
                    .setNegativeButton("Để sau", null)
                    .setPositiveButton("Cài ngay", (d, w) -> install(file))
                    .show();
        });
    }

    private static Bitmap qr(String text, int size) {
        try {
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
            for (int x = 0; x < size; x++) {
                for (int y = 0; y < size; y++) bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
            }
            return bmp;
        } catch (WriterException e) {
            return null;
        }
    }

    private static String localIp() {
        String other = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.getName().startsWith("eth") || n.getName().startsWith("wlan")) return a.getHostAddress();
                    other = a.getHostAddress();
                }
            }
        } catch (SocketException e) {
            return null;
        }
        return other;
    }

    // ---------- Installed apps ----------

    private void showApps() {
        title("Ứng dụng đã cài");
        PackageManager pm = getPackageManager();
        Map<String, ResolveInfo> apps = new LinkedHashMap<>();
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
                String pkg = r.activityInfo.packageName;
                if (!pkg.equals(getPackageName()) && !apps.containsKey(pkg)) apps.put(pkg, r);
            }
        }
        List<ResolveInfo> sorted = new ArrayList<>(apps.values());
        Collections.sort(sorted, new ResolveInfo.DisplayNameComparator(pm));
        for (ResolveInfo r : sorted) {
            String pkg = r.activityInfo.packageName;
            String label = String.valueOf(r.loadLabel(pm));
            String version = "";
            try {
                PackageInfo info = pm.getPackageInfo(pkg, 0);
                version = info.versionName == null ? "" : "  ·  " + info.versionName;
            } catch (PackageManager.NameNotFoundException e) {
                continue;
            }
            Button b = button(label + version, v -> appActions(pkg, r.activityInfo.name, label));
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            Drawable icon = r.loadIcon(pm);
            icon.setBounds(0, 0, dp(36), dp(36));
            b.setCompoundDrawables(icon, null, null, null);
            b.setCompoundDrawablePadding(dp(16));
            content.addView(b, rowParams());
        }
    }

    private void appActions(String pkg, String activity, String label) {
        String[] actions = {"Mở", "Gỡ cài đặt", "Thông tin ứng dụng"};
        new AlertDialog.Builder(this).setTitle(label).setItems(actions, (d, which) -> {
            Uri uri = Uri.parse("package:" + pkg);
            if (which == 0) {
                openSettings(new Intent(Intent.ACTION_MAIN).setClassName(pkg, activity)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), Settings.ACTION_SETTINGS);
            } else if (which == 1) {
                openSettings(new Intent(Intent.ACTION_DELETE, uri), Settings.ACTION_APPLICATION_SETTINGS);
            } else {
                openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri),
                        Settings.ACTION_APPLICATION_SETTINGS);
            }
        }).show();
    }

    // ---------- Small helpers ----------

    private Button button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        b.setBackgroundResource(R.drawable.button);
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setFocusable(true);
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        content.addView(t, rowParams());
        return t;
    }

    private void title(String s) {
        text(s, 24, Color.WHITE);
    }

    private void note(String s) {
        text(s, 16, 0xFFB8C7E0);
    }

    private void big(String s) {
        text(s, 30, 0xFF4FE3C1);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private byte[] readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
