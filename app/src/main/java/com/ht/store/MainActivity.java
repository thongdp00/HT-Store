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

    private final Button[] tabs = new Button[4];
    private LinearLayout content;
    private ScrollView scroll;
    private File inbox;
    private UploadServer server;
    private int port;
    private int tab = TAB_FILES;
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

        show(TAB_FILES);
        tabs[TAB_FILES].requestFocus();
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
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setPadding(dp(32), dp(24), dp(32), dp(24));

        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(true);
        menu.addView(logo, new LinearLayout.LayoutParams(dp(200), dp(150)));
        String[] names = {"Cài đặt APK", "Gửi từ máy tính", "Ứng dụng đã cài", "Kho trên GitHub"};
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            tabs[i] = button(names[i], v -> show(index));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(200), dp(52));
            lp.topMargin = dp(12);
            menu.addView(tabs[i], lp);
        }
        root.addView(menu);

        scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), 0, dp(8), dp(8));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        setContentView(root);
    }

    private void show(int which) {
        boolean focusInContent = content.hasFocus();
        tab = which;
        generation++;
        for (int i = 0; i < tabs.length; i++) tabs[i].setSelected(i == which);
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        if (which == TAB_FILES) showFiles();
        else if (which == TAB_UPLOAD) showUpload();
        else if (which == TAB_APPS) showApps();
        else showStore();
        // Rebuilding removes the focused view, so put the focus somewhere sensible.
        if (focusInContent && !content.requestFocus()) tabs[which].requestFocus();
    }

    @Override
    public void onBackPressed() {
        if (content.hasFocus()) tabs[tab].requestFocus();
        else super.onBackPressed();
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
        title("Kho ứng dụng trên GitHub");
        content.addView(button("Tải lại danh sách", v -> show(TAB_STORE)), rowParams());
        final int mine = generation;
        note("Đang tải danh sách...");
        new Thread(() -> {
            List<GitHubStore.Item> items = null;
            String error = null;
            try {
                items = GitHubStore.list();
            } catch (IOException | RuntimeException e) {
                error = e.getMessage();
            }
            final List<GitHubStore.Item> found = items;
            final String problem = error;
            runOnUiThread(() -> {
                if (mine != generation || isDestroyed()) return;
                content.removeViewAt(content.getChildCount() - 1);
                if (found == null) {
                    note("Không tải được: " + problem);
                    return;
                }
                GitHubStore.Item update = null;
                int shown = 0;
                for (GitHubStore.Item item : found) {
                    if (item.selfBuild == 0) {
                        storeRow(item.name, item);
                        shown++;
                    } else if (item.selfBuild > BuildConfig.VERSION_CODE
                            && (update == null || item.selfBuild > update.selfBuild)) {
                        update = item;
                    }
                }
                if (update != null) storeRow("Cập nhật HT Store 1.0." + update.selfBuild, update);
                if (shown == 0 && update == null) note("Kho chưa có ứng dụng nào.");
            });
        }).start();
    }

    private void storeRow(String label, GitHubStore.Item item) {
        Button b = button(label + "  ·  " + Formatter.formatFileSize(this, item.size), v -> download(item));
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        content.addView(b, rowParams());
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
