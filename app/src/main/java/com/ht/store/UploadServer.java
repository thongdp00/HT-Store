package com.ht.store;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small LAN web server that receives APK files from a computer, protected by a PIN. */
final class UploadServer {
    interface Listener {
        void onReceived(File file);
    }

    private static final int MAX_BAD_PINS = 10;

    private final File dir;
    private final byte[] page;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private volatile String pin;
    private int badPins;
    private ServerSocket socket;
    private ExecutorService pool;

    UploadServer(File dir, byte[] page, Listener listener) {
        this.dir = dir;
        this.page = page;
        this.listener = listener;
        newPin();
    }

    String pin() {
        return pin;
    }

    private void newPin() {
        pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        badPins = 0;
    }

    /** Returns the port actually used. */
    synchronized int start(int preferredPort) throws IOException {
        IOException last = null;
        for (int port = preferredPort; port < preferredPort + 10; port++) {
            try {
                socket = new ServerSocket(port);
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (socket == null || socket.isClosed()) throw last;
        final ServerSocket server = socket;
        final ExecutorService workers = Executors.newFixedThreadPool(4);
        pool = workers;
        new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket client = server.accept();
                    workers.execute(() -> handle(client));
                } catch (IOException | RuntimeException e) {
                    // Closed by stop(); the loop condition ends the thread.
                }
            }
        }, "upload-server").start();
        return server.getLocalPort();
    }

    synchronized void stop() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Nothing to do.
            }
            socket = null;
            pool.shutdown(); // Running uploads are allowed to finish.
        }
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(60_000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String request = readLine(in);
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length < 2) return;
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0 && headers.size() < 100) {
                    headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
                }
            }
            String method = parts[0];
            String target = parts[1];
            int q = target.indexOf('?');
            String path = q < 0 ? target : target.substring(0, q);
            Map<String, String> query = query(q < 0 ? "" : target.substring(q + 1));

            if (method.equals("GET") && path.equals("/")) {
                reply(out, 200, "text/html; charset=utf-8", page);
            } else if (method.equals("PUT") && path.equals("/upload")) {
                upload(in, out, headers, query);
            } else {
                text(out, 404, "Không tìm thấy");
            }
        } catch (IOException | RuntimeException e) {
            // A broken connection only affects this request.
        }
    }

    private synchronized boolean checkPin(String given) {
        if (pin.equals(given)) return true;
        if (++badPins >= MAX_BAD_PINS) newPin();
        return false;
    }

    private void upload(InputStream in, OutputStream out, Map<String, String> headers,
                        Map<String, String> query) throws IOException {
        if (!checkPin(query.get("pin"))) {
            text(out, 403, "Sai mã PIN");
            return;
        }
        String name = safeName(query.get("name"));
        if (name == null) {
            text(out, 400, "Chỉ nhận file .apk .apks .xapk .apkm .apk+");
            return;
        }
        long length;
        try {
            length = Long.parseLong(headers.get("content-length"));
        } catch (NumberFormatException e) {
            text(out, 411, "Thiếu kích thước file");
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            text(out, 500, "Không tạo được thư mục");
            return;
        }
        if (length <= 0 || length > dir.getUsableSpace() - 50_000_000L) {
            text(out, 507, "TV không đủ bộ nhớ trống");
            return;
        }
        if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
        File part = File.createTempFile("upload", ".part", dir);
        boolean done = false;
        try {
            try (OutputStream file = new FileOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                long left = length;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new IOException("Upload interrupted");
                    file.write(buf, 0, n);
                    left -= n;
                }
            }
            File dest = new File(dir, name);
            if (!part.renameTo(dest)) throw new IOException("Rename failed");
            done = true;
            text(out, 200, "OK");
            listener.onReceived(dest);
        } finally {
            if (!done) part.delete();
        }
    }

    static boolean isPackageName(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(apk|apks|xapk|apkm|apk\\+|zip)");
    }

    /** Strips any folder and control characters; null if not an installable file. */
    static String safeName(String name) {
        if (name == null) return null;
        String n = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        n = n.replaceAll("[\\p{Cntrl}:*?\"<>|]", "_");
        while (n.startsWith(".")) n = n.substring(1);
        if (!isPackageName(n)) return null;
        // File systems limit names to 255 bytes; keep the extension.
        while (n.getBytes(StandardCharsets.UTF_8).length > 200) {
            int dot = n.lastIndexOf('.');
            n = n.substring(0, dot - 1) + n.substring(dot);
        }
        return n;
    }

    private static Map<String, String> query(String q) throws IOException {
        Map<String, String> map = new HashMap<>();
        for (String pair : q.split("&")) {
            int e = pair.indexOf('=');
            if (e > 0) map.put(pair.substring(0, e), URLDecoder.decode(pair.substring(e + 1), "UTF-8"));
        }
        return map;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("Header too long");
        }
        return c < 0 && b.size() == 0 ? null : new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void text(OutputStream out, int code, String body) throws IOException {
        reply(out, code, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void reply(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Error")
                + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }
}
