package com.example.screencast;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends Activity {
    static final int REQ = 1;
    TextView info;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 96, 48, 48);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(this);
        title.setText("ScreenCast");
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        info = new TextView(this);
        info.setTextSize(18);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, 48, 0, 48);
        root.addView(info);

        Button start = new Button(this);
        start.setText("Начать показ экрана");
        start.setOnClickListener(v -> {
            MediaProjectionManager m =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(m.createScreenCaptureIntent(), REQ);
        });
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("Остановить");
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, ScreenService.class));
            info.setText("Показ остановлен");
        });
        root.addView(stop);

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ScreenService.isRunning) showUrl();
        else info.setText("Нажми кнопку, чтобы начать.\nОба телефона должны быть в одной Wi-Fi сети.");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ && res == RESULT_OK && data != null) {
            Intent i = new Intent(this, ScreenService.class);
            i.putExtra("code", res);
            i.putExtra("data", data);
            startForegroundService(i);
            showUrl();
        }
    }

    void showUrl() {
        String ip = ip();
        if (ip == null) {
            info.setText("Показ идёт, но Wi-Fi не найден.\nПодключись к Wi-Fi или включи точку доступа.");
        } else {
            info.setText("Открой на другом телефоне в браузере:\n\nhttp://" + ip + ":" + ScreenService.PORT);
        }
    }

    static String ip() {
        String found = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String n = ni.getName();
                        if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan")) {
                            return a.getHostAddress();
                        }
                        if (found == null) found = a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return found;
    }
}
