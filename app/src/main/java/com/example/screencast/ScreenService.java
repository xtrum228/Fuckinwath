package com.example.screencast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;

public class ScreenService extends Service {
    static final int PORT = 8080;
    static volatile boolean isRunning = false;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private ServerSocket server;
    private volatile boolean running = false;

    private final Object lock = new Object();
    private Bitmap latest;
    private long frameId = 0;
    private long lastFrameTime = 0;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !intent.hasExtra("data")) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (isRunning) return START_NOT_STICKY;

        goForeground();

        try {
            int code = intent.getIntExtra("code", 0);
            Intent data = intent.getParcelableExtra("data");
            startCapture(code, data);
            startServer();
            isRunning = true;
        } catch (Exception e) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                "cast", "Показ экрана", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "cast")
                .setContentTitle("Экран транслируется")
                .setContentText("Порт " + PORT)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    private void startCapture(int code, Intent data) {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);

        float k = Math.min(1f, 1080f / Math.min(dm.widthPixels, dm.heightPixels));
        final int w = Math.round(dm.widthPixels * k);
        final int h = Math.round(dm.heightPixels * k);

        thread = new HandlerThread("capture");
        thread.start();
        Handler handler = new Handler(thread.getLooper());

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, handler);

        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> onImage(r, w, h), handler);

        display = projection.createVirtualDisplay("cast", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);
    }

    private void onImage(ImageReader r, int w, int h) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long now = System.currentTimeMillis();
            if (now - lastFrameTime < 60) return;
            lastFrameTime = now;

            Image.Plane p = img.getPlanes()[0];
            ByteBuffer buf = p.getBuffer();
            int pixelStride = p.getPixelStride();
            int rowPadding = p.getRowStride() - pixelStride * w;

            Bitmap full = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888);
            full.copyPixelsFromBuffer(buf);
            Bitmap bmp = full;
            if (rowPadding != 0) {
                bmp = Bitmap.createBitmap(full, 0, 0, w, h);
                full.recycle();
            }
            synchronized (lock) {
                latest = bmp;
                frameId++;
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    private void startServer() throws Exception {
        server = new ServerSocket(PORT);
        running = true;
        new Thread(() -> {
            while (running) {
                try {
                    final Socket s = server.accept();
                    new Thread(() -> handle(s)).start();
                } catch (Exception e) {
                    break;
                }
            }
        }).start();
    }

    private void handle(Socket s) {
        try {
            s.setTcpNoDelay(true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) { }

            int qm = path.indexOf('?');
            String route = qm < 0 ? path : path.substring(0, qm);
            String query = qm < 0 ? null : path.substring(qm + 1);

            OutputStream out = s.getOutputStream();
            if (route.equals("/stream")) {
                stream(out, query);
            } else {
                page(out);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void page(OutputStream out) throws Exception {
        InputStream is = getAssets().open("viewer.html");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] t = new byte[4096];
        int n;
        while ((n = is.read(t)) > 0) b.write(t, 0, n);
        is.close();
        byte[] body = b.toByteArray();
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n").getBytes());
        out.write(body);
        out.flush();
    }

    private void stream(OutputStream out, String query) throws Exception {
        int w = qi(query, "w", 540, 120, 1080);
        int q = qi(query, "q", 60, 10, 95);
        int fps = qi(query, "fps", 10, 1, 20);

        out.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-cache\r\nConnection: close\r\n\r\n").getBytes());
        out.flush();

        long last = -1;
        long lastSend = 0;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        while (running) {
            Bitmap src;
            long id;
            synchronized (lock) {
                src = latest;
                id = frameId;
            }
            long now = System.currentTimeMillis();
            if (src != null && (id != last || now - lastSend > 1000)) {
                Bitmap b = src;
                if (w < src.getWidth()) {
                    int hh = Math.round(src.getHeight() * (w / (float) src.getWidth()));
                    b = Bitmap.createScaledBitmap(src, w, hh, true);
                }
                baos.reset();
                b.compress(Bitmap.CompressFormat.JPEG, q, baos);
                if (b != src) b.recycle();

                out.write(("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + baos.size() + "\r\n\r\n").getBytes());
                baos.writeTo(out);
                out.write("\r\n".getBytes());
                out.flush();
                last = id;
                lastSend = now;
            }
            Thread.sleep(1000 / fps);
        }
    }

    private static int qi(String query, String key, int def, int min, int max) {
        if (query == null) return def;
        for (String p : query.split("&")) {
            String[] kv = p.split("=");
            if (kv.length == 2 && kv[0].equals(key)) {
                try {
                    return Math.max(min, Math.min(max, Integer.parseInt(kv[1])));
                } catch (Exception ignored) {
                }
            }
        }
        return def;
    }

    @Override
    public void onDestroy() {
        running = false;
        isRunning = false;
        try {
            if (server != null) server.close();
        } catch (Exception ignored) {
        }
        try {
            if (display != null) display.release();
            if (reader != null) reader.close();
            if (projection != null) projection.stop();
        } catch (Exception ignored) {
        }
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }
}
