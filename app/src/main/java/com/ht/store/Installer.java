package com.ht.store;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Installs a single APK or a split bundle through the system PackageInstaller. */
final class Installer {
    private Installer() {}

    /** Blocking; call off the main thread. Returns a warning for the user, or null. */
    static String install(Context context, File file) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = installer.createSession(params);
        boolean committed = false;
        String warning = null;
        try (PackageInstaller.Session session = installer.openSession(id);
             ZipFile zip = new ZipFile(file)) {
            if (zip.getEntry("AndroidManifest.xml") != null) {
                // A plain APK, whatever its extension is.
                try (InputStream in = new FileInputStream(file)) {
                    write(session, "base.apk", in, file.length());
                }
            } else {
                List<String> names = new ArrayList<>();
                List<ZipEntry> obbs = new ArrayList<>();
                for (ZipEntry e : Collections.list(zip.entries())) {
                    names.add(e.getName());
                    if (e.getName().toLowerCase().endsWith(".obb")) obbs.add(e);
                }
                List<String> selected = SplitSelector.select(names, Build.SUPPORTED_ABIS);
                if (selected.isEmpty()) throw new IOException("Không tìm thấy APK trong gói");
                int i = 0;
                for (String name : selected) {
                    ZipEntry e = zip.getEntry(name);
                    try (InputStream in = zip.getInputStream(e)) {
                        write(session, "split" + (i++) + ".apk", in, e.getSize());
                    }
                }
                for (ZipEntry obb : obbs) {
                    try {
                        copyObb(zip, obb);
                    } catch (IOException ex) {
                        warning = "Không chép được dữ liệu OBB, ứng dụng có thể thiếu dữ liệu";
                    }
                }
            }
            Intent result = new Intent(context, InstallReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(context, id, result, flags);
            session.commit(pi.getIntentSender());
            committed = true;
        } finally {
            if (!committed) {
                try {
                    installer.abandonSession(id);
                } catch (RuntimeException ignored) {
                    // Session already gone.
                }
            }
        }
        return warning;
    }

    private static void write(PackageInstaller.Session session, String name, InputStream in, long size)
            throws IOException {
        try (OutputStream out = session.openWrite(name, 0, size)) {
            copy(in, out);
            session.fsync(out);
        }
    }

    /** Entry path looks like Android/obb/<package>/<file>.obb */
    private static void copyObb(ZipFile zip, ZipEntry entry) throws IOException {
        String[] p = entry.getName().split("/");
        if (p.length < 2) throw new IOException("OBB path");
        String pkg = p[p.length - 2];
        String name = p[p.length - 1];
        if (!pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) throw new IOException("OBB package");
        File dir = new File(Environment.getExternalStorageDirectory(), "Android/obb/" + pkg);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("OBB folder");
        try (InputStream in = zip.getInputStream(entry);
             OutputStream out = new FileOutputStream(new File(dir, name))) {
            copy(in, out);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
