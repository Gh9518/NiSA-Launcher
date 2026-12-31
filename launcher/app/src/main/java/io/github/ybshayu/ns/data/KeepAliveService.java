package io.github.ybshayu.ns.data;

import io.github.ybshayu.ns.diag.FlightLog;
import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * v3.6.0: keep-alive foreground service. A car launcher that dies must
 * cold-start while the driver watches a black screen, and on a low-RAM
 * Android 4.4 head unit the launcher process used to get killed whenever a
 * heavy app (Amap) filled memory. A foreground service lifts the process
 * priority to foreground level so LMK stops treating it as expendable.
 *
 * The notification is PRIORITY_MIN + invisible-category content so it does
 * not shout in the shade, and the service does literally nothing else.
 */
public class KeepAliveService extends Service {

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // v3.7.0: log service lifecycle so the U-disk log can answer "was the
        // keep-alive service actually alive when the process died?"
        try {
            // v3.9.1: async log - the sync variant used to trigger a full USB
            // mirror on the main thread here (10 s wedge, 20260920 watchdog)
            FlightLog.get(this).log("APP", "保活服务 onCreate（前台服务已挂）");
        } catch (Throwable ignored) {
        }
        try {
            Notification.Builder b = notificationBuilder();
            if (b != null) {
                b.setSmallIcon(android.R.drawable.ic_menu_compass)
                        .setContentTitle("NiSA桌面运行中")
                        .setContentText("保持桌面随时可用")
                        .setPriority(Notification.PRIORITY_MIN)
                        .setOngoing(true);
                startForeground(1, b.build());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.0.17：Android 8.0+（真机为 8.1 / API 27）要求每条通知归属于 NotificationChannel，
     * 否则前台服务通知可能不显示或被 ROM 抛 IllegalArgumentException。
     * 编译基准仍是 android-4.4.2，故用反射创建渠道与 Builder(Context, channelId)。
     */
    @android.annotation.TargetApi(26)
    private Notification.Builder notificationBuilder() {
        Notification.Builder b = null;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            try {
                final String id = "nisa_keepalive";
                Class<?> nc = Class.forName("android.app.NotificationChannel");
                Object channel = nc.getConstructor(String.class, CharSequence.class, int.class)
                        .newInstance(id, "桌面保活", 1);   // IMPORTANCE_MIN = 1
                Object nm = getSystemService("notification");
                if (nm != null) {
                    nm.getClass().getMethod("createNotificationChannel", nc)
                            .invoke(nm, channel);
                }
                b = (Notification.Builder) Notification.Builder.class
                        .getConstructor(android.content.Context.class, String.class)
                        .newInstance(this, id);
            } catch (Throwable ignored) {
                b = null;
            }
        }
        if (b == null) b = new Notification.Builder(this);
        return b;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            FlightLog.get(this).log("APP", "保活服务 onStartCommand");
        } catch (Throwable ignored) {
        }
        return START_STICKY;
    }
}
