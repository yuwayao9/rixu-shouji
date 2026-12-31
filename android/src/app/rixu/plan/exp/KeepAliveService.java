package app.rixu.plan.exp;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

/**
 * 后台提醒守护前台服务（4.7.6，页面 rixu.keepalive 开关，默认关）。
 * 边界如实：本应用无推送通道（无 FCM/厂商推送），提醒靠本地精确闹钟
 * （setAlarmClock + setExactAndAllowWhileIdle 双登记）+ 常驻通知；
 * 本服务只是降低进程被回收概率，不能保证 ColorOS 等系统杀后台后仍准时，
 * 被杀/强停后仍可能延迟到下次打开应用或解锁恢复登记。
 * 类型 specialUse（本地提醒守护），不用 mediaPlayback 冒充播放。
 * 开机恢复：BootReceiver 仅在用户已开启（prefs keepAlive=true）时尝试拉起，
 * Android 14+ 后台启动 FGS 受限，失败静默退化为闹钟+常驻通知恢复。
 */
public class KeepAliveService extends Service {
    public static final String ACT_START = "app.rixu.plan.exp.KEEPALIVE_START";
    public static final String ACT_STOP = "app.rixu.plan.exp.KEEPALIVE_STOP";
    public static volatile boolean running = false;

    public static boolean enabledPref(Context ctx) {
        return ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE)
                .getBoolean("keepAlive", false);
    }

    /** 返回是否成功发出启动请求（不等于系统一定保活）。 */
    public static boolean start(Context ctx) {
        try {
            Intent i = new Intent(ctx, KeepAliveService.class);
            i.setAction(ACT_START);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, KeepAliveService.class);
            i.setAction(ACT_STOP);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACT_START : intent.getAction();
        SharedPreferences p = getSharedPreferences("rixu_native", MODE_PRIVATE);
        if (ACT_STOP.equals(action)) {
            p.edit().putBoolean("keepAlive", false).apply();
            LocalApi.stop();
            running = false;
            try { stopForeground(true); } catch (Exception ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        p.edit().putBoolean("keepAlive", true).apply();
        Notifier.ensureChannels(this);
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(Notifier.KEEPALIVE_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(Notifier.KEEPALIVE_ID, n);
            }
            running = true;
            // 本地 API 随守护启停（默认关，pref localApi=true 才监听 127.0.0.1+令牌）
            LocalApi.start(this);
        } catch (Exception e) {
            // FGS 被系统拦：退化为普通常驻通知，不崩、不假装保活成功
            running = false;
            try {
                android.app.NotificationManager nm = (android.app.NotificationManager)
                        getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(Notifier.KEEPALIVE_ID, n);
            } catch (Exception ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        PendingIntent openPi = PendingIntent.getActivity(this, Notifier.KEEPALIVE_ID,
                Notifier.pageIntent(this, "list", "", ""),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stopIntent = new Intent(this, ActionReceiver.class);
        stopIntent.setAction("app.rixu.plan.exp.NOTIF_ACTION");
        stopIntent.putExtra("cmd", "keepaliveoff");
        stopIntent.putExtra("nid", Notifier.KEEPALIVE_ID);
        PendingIntent stopPi = PendingIntent.getBroadcast(this, Notifier.KEEPALIVE_ID * 10 + 1,
                stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Icon icon = Icon.createWithResource(this, Notifier.smallIcon(this));
        String body = "本地提醒守护中：无推送通道，靠精确闹钟 + 常驻通知；"
                + "系统强杀后台仍可能延迟，打开应用会自动恢复登记。";
        return new Notification.Builder(this, Notifier.CH_KEEPALIVE)
                .setSmallIcon(Notifier.smallIcon(this))
                .setLargeIcon(Notifier.largeIcon(this))
                .setContentTitle("日序手记提醒守护")
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)
                        .setBigContentTitle("日序手记提醒守护")
                        .setSummaryText("日序手记·后台守护"))
                .setSubText("日序手记·后台守护")
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(0xFFF0643C)
                .addAction(new Notification.Action.Builder(icon, "打开清单", openPi).build())
                .addAction(new Notification.Action.Builder(icon, "关闭守护", stopPi).build())
                .build();
    }

    @Override
    public void onDestroy() {
        LocalApi.stop();
        running = false;
        super.onDestroy();
    }
}
