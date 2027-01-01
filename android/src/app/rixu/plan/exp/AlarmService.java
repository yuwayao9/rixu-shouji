package app.rixu.plan.exp;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 闹钟响铃前台服务（3.6.2）：到点由 AlarmReceiver 拉起，
 * 闹钟音量流循环铃声 + 震动 + 全屏提醒通知，90 秒自动停。
 * 通知动作：停止响铃 / 延后 10 分钟 / 完成 / 打卡；点通知打开应用并停铃。
 * 参照 AOSP DeskClock 的做法：渠道本身不带声，铃声由服务播放，
 * 避免渠道单次短音 + 静音模式下听不见。
 */
public class AlarmService extends Service {
    public static final String ACT_RING = "app.rixu.plan.exp.ALARM_RING";
    public static final String ACT_STOP = "app.rixu.plan.exp.ALARM_STOP";
    public static final String ACT_SNOOZE = "app.rixu.plan.exp.ALARM_SNOOZE";
    private static final long AUTO_STOP_MS = 90_000;

    private MediaPlayer player;
    private Ringtone fallbackTone;
    private Vibrator vibrator;
    private PowerManager.WakeLock wakeLock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int slot;
    private static volatile AlarmService instance;
    private volatile int generation;
    private String open = "";
    private String title = "日序手记提醒";
    private int notifId;
    /* 5.2.8 专注结束强提醒：slot 900 专属。旧版前台到点只轻震+小声 ding
       还把原生闹钟停掉，yun 反馈「太轻相当于没有」。现在前后台统一走
       本服务：闹钟流大音量循环铃 + 强震 + 全屏/高优先级通知，90 秒自动停，
       停止/延后/滑动/应用内按钮任一关闭立刻静音静震且不复响。
       设置可关强提醒；可开「尊重静音/勿扰」则不抬音量、不绕勿扰。 */
    private boolean focusEnd;
    private boolean strong;
    private boolean respectSilent;
    private int prevAlarmVol = -1;
    private int raisedAlarmVol = -1;

    public static boolean focusStrongPref(Context ctx) {
        return AlarmScheduler.prefs(ctx).getBoolean("focusStrong528", true);
    }
    public static boolean focusRespectPref(Context ctx) {
        return AlarmScheduler.prefs(ctx).getBoolean("focusRespect528", false);
    }
    /** 静音/振动模式或勿扰（全部/优先/无）时为 true；「仅闹钟」勿扰放行闹钟。 */
    public static boolean silentOrDnd(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return true;
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            int f = nm == null ? NotificationManager.INTERRUPTION_FILTER_ALL
                    : nm.getCurrentInterruptionFilter();
            return f == NotificationManager.INTERRUPTION_FILTER_NONE
                    || f == NotificationManager.INTERRUPTION_FILTER_PRIORITY;
        } catch (Exception e) { return false; }
    }

    public static void ring(Context ctx, int slot, String open, String title) {
        ring(ctx, slot, open, title, 0);
    }
    public static void ring(Context ctx, int slot, String open, String title, long epoch) {
        Intent i = new Intent(ctx, AlarmService.class);
        i.setAction(ACT_RING);
        i.putExtra("slot", slot);
        i.putExtra("epoch", epoch);
        i.putExtra("open", open == null ? "" : open);
        i.putExtra("title", title == null ? "日序手记提醒" : title);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) {
            // 前台服务被拦时的兜底：普通高优先级通知（渠道带震动）
            Notifier.showAlarmFallback(ctx, 2000 + slot, title, open);
        }
    }

    private static volatile boolean ringing = false;
    public static boolean isRinging() { return ringing; }

    /* 5.2.6 关铃可靠化：旧版 stopRinging 靠 startService(ACT_STOP)，
       后台启动限制/ColorOS 下被系统拦掉就关不掉；ringing 静态标记在
       进程重启后为 false 时更是直接 return。现在直接停实例 + stopService
       （后台可调）+ 取消通知，永不 startService。 */
    public static void stopRinging(Context ctx) {
        AlarmService inst = instance;
        if (inst != null) { try { inst.stopEverything(); } catch (Exception ignored) {} }
        ringing = false;
        /* 实例已不在（进程重启）也要停震、恢复被抬高的闹钟音量、清通知 */
        try {
            Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.cancel();
        } catch (Exception ignored) {}
        restoreRaisedVolume(ctx);
        try { ctx.stopService(new Intent(ctx, AlarmService.class)); } catch (Exception ignored) {}
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            int last = AlarmScheduler.prefs(ctx).getInt("lastRingNotifId", 0);
            if (nm != null) {
                if (last != 0) nm.cancel(last);
                nm.cancel(2000 + 900);
            }
        } catch (Exception ignored) {}
    }

    /** 强提醒抬高闹钟流音量前把原值存 prefs，关闭/进程重启后恢复，不改用户长期设置。 */
    static void restoreRaisedVolume(Context ctx) {
        try {
            SharedPreferences p = AlarmScheduler.prefs(ctx);
            int prev = p.getInt("focusPrevAlarmVol", -1);
            int raised = p.getInt("focusRaisedAlarmVol", -1);
            if (prev < 0) return;
            p.edit().remove("focusPrevAlarmVol").remove("focusRaisedAlarmVol").apply();
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            /* 用户响铃期间自己改过音量就不覆盖，只恢复仍是我们抬的值 */
            if (am != null && am.getStreamVolume(AudioManager.STREAM_ALARM) == raised) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0);
            }
        } catch (Exception ignored) {}
    }

    /** 用户明确关掉某 slot：取消双登记（防备份闹钟迟到再响）+ 记 dismissed 挡迟到触发。 */
    public static void dismiss(Context ctx, int slot) {
        try { AlarmScheduler.cancel(ctx, slot); } catch (Exception ignored) {}
        if (slot == 900) { try { Notifier.cancelFocus(ctx); } catch (Exception ignored) {} }
        stopRinging(ctx);
    }

    public static void snooze(Context ctx, int slot, String open, String title) {
        /* 专注结束延后 5 分钟再强提醒一次；任务闹钟延后 10 分钟 */
        long at = System.currentTimeMillis() + (slot == 900 ? 5 : 10) * 60_000L;
        try { AlarmScheduler.schedule(ctx, slot, at, open == null ? "" : open,
                title == null ? "日序手记提醒" : title); } catch (Exception ignored) {}
        stopRinging(ctx);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACT_RING : intent.getAction();
        if (ACT_STOP.equals(action)) {
            int s = intent == null ? slot : intent.getIntExtra("slot", slot);
            try { AlarmScheduler.cancel(this, s); } catch (Exception ignored) {}
            try { stopEverything(); } catch (Exception ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACT_SNOOZE.equals(action)) {
            int s = intent == null ? slot : intent.getIntExtra("slot", slot);
            String o = intent == null ? open : intent.getStringExtra("open");
            String ti = intent == null ? title : intent.getStringExtra("title");
            snooze(this, s, o == null ? open : o, ti == null ? title : ti);
            stopSelf();
            return START_NOT_STICKY;
        }
        int prevSlot = slot;
        boolean wasRinging = ringing && instance == this;
        if (intent != null) {
            slot = intent.getIntExtra("slot", 0);
            open = intent.getStringExtra("open");
            if (open == null) open = "";
            title = intent.getStringExtra("title");
            if (title == null || title.isEmpty()) title = "日序手记提醒";
        }
        focusEnd = slot == 900;
        strong = focusEnd && focusStrongPref(this);
        respectSilent = strong && focusRespectPref(this) && silentOrDnd(this);
        /* 已在响同一 slot（原生登记与页面触发双路）：保持原响铃，
           绝不能 stopSelf 把正在响的铃杀掉（旧去重逻辑的坑） */
        if (wasRinging && prevSlot == slot && slot != 999) {
            return START_NOT_STICKY;
        }
        instance = this;
        notifId = 2000 + slot;
        AlarmScheduler.prefs(this).edit().putInt("lastRingNotifId", notifId)
                .putString("lastRingTitle", title).apply();
        /* 5.2.6：已被用户关掉的 slot，迟到的备份登记触发直接吞掉，不再响第二遍 */
        if (slot != 999) {
            long dismissed = AlarmScheduler.prefs(this).getLong("dismissed_" + slot, 0);
            long epoch = intent == null ? 0 : intent.getLongExtra("epoch", 0);
            if (dismissed > 0 && System.currentTimeMillis() - dismissed < 15 * 60_000L
                    && (epoch == 0 || epoch <= dismissed)) {
                if (!ringing) stopSelf();
                return START_NOT_STICKY;
            }
        }
        /* 双登记任一先到就撤掉另一份，防关铃后另一份迟到再响 */
        try { AlarmScheduler.cancelRegistrations(this, slot); } catch (Exception ignored) {}
        if (slot == 900) { try { Notifier.cancelFocus(this); } catch (Exception ignored) {} }
        // 已响过的登记清掉（延后/重复登记由页面 nativeSync 重新排）
        if (slot != 999) {
            SharedPreferences p = AlarmScheduler.prefs(this);
            String cur = p.getString("alarm_" + slot, "");
            try {
                long epoch = Long.parseLong(cur.split("\\|", 3)[0]);
                if (epoch <= System.currentTimeMillis() + 1000) p.edit().remove("alarm_" + slot).apply();
            } catch (Exception ignored) {
            }
        }
        // 3.6.16 双登记去重：同一 slot 2 分钟内只响一次（测试 slot 999 除外）
        if (slot != 999) {
            SharedPreferences p0 = AlarmScheduler.prefs(this);
            long last = p0.getLong("lastRing_" + slot, 0);
            if (System.currentTimeMillis() - last < 120_000) {
                if (!ringing) stopSelf();
                return START_NOT_STICKY;
            }
            p0.edit().putLong("lastRing_" + slot, System.currentTimeMillis()).apply();
        }
        Notifier.ensureChannels(this);
        Notification n = buildNotification();
        // 先把通知发出去：前台服务若被系统拦（国产 ROM/类型限制），用户至少收到通知
        try {
            NotificationManager nm0 = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm0 != null) nm0.notify(notifId, n);
        } catch (Exception ignored) {}
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(notifId, n);
            }
        } catch (Exception e) {
            try { startForeground(notifId, n); } catch (Exception ignored) {}
        }
        ringing = true;
        acquireWakeLock();
        startSound();
        startVibrate();
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(() -> { stopEverything(); stopSelf(); }, AUTO_STOP_MS);
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        boolean habit = open.startsWith("open:h:");
        boolean count = open.startsWith("open:c:");
        String itemId = open.length() > 7 ? open.substring(7) : "";
        Intent openApp = new Intent(this, MainActivity.class);
        openApp.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!open.isEmpty()) openApp.putExtra("open", open);
        openApp.putExtra("alarmstop", true);
        PendingIntent contentPi = PendingIntent.getActivity(this, notifId, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean vibPref = AlarmScheduler.prefs(this).getBoolean("alarmVibrate", true);
        String channel = strong
                ? (respectSilent ? Notifier.CH_FOCUS_END_RESPECT : Notifier.CH_FOCUS_END)
                : (vibPref ? Notifier.CH_ALARM2 : Notifier.CH_ALARM_SILENT);
        String body = focusEnd ? "专注时间到 · 点停止提醒，或稍后 5 分钟再提醒"
                : count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面";
        Notification.Builder b = new Notification.Builder(this, channel)
                .setSmallIcon(Notifier.smallIcon(this))
                .setLargeIcon(Notifier.largeIcon(this))
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle()
                        .bigText(focusEnd ? body + "；滑动通知也可关闭"
                                : count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面，按钮直接处理")
                        .setBigContentTitle(title)
                        .setSummaryText(focusEnd ? "专注结束" : count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒"))
                .setContentIntent(contentPi)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                /* 专注结束通知可滑动关闭（deleteIntent 立刻停铃停震）；
                   任务闹钟保持常驻防误滑 */
                .setOngoing(!focusEnd)
                .setAutoCancel(false)
                .setSubText("日序手记·" + (focusEnd ? "专注结束" : count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒"))
                .setColor(focusEnd ? 0xFFE5484D : Notifier.colorOf(habit, count))
                .setDeleteIntent(servicePi(ACT_STOP, notifId * 10 + 9));
        // 不上岛（yun 2026-12-28）：响铃中常驻通知即可，停止响铃/完成按钮处理
        /* 5.2.8：专注强提醒默认全屏（锁屏整屏弹出，应用内大按钮停止）；
           全屏 Intent 不能带 alarmstop，否则一拉起应用就把铃关了——
           改带 focusend 标记，页面显示停止横幅，铃继续响到用户关。
           点通知本体仍带 alarmstop，点开即停。未授权全屏时退化横幅。 */
        boolean fullPref = AlarmScheduler.prefs(this).getBoolean("alarmFull501", false); /* 5.0.1 默认关 */
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean canFull = Build.VERSION.SDK_INT < 34 || (nm != null && nm.canUseFullScreenIntent());
        if ((strong || fullPref) && canFull) {
            Intent fullApp = new Intent(this, MainActivity.class);
            fullApp.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (!open.isEmpty()) fullApp.putExtra("open", open);
            fullApp.putExtra("focusend", slot);
            fullApp.putExtra("focusendtitle", title);
            PendingIntent fullPi = PendingIntent.getActivity(this, notifId + 50000, fullApp,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.setFullScreenIntent(fullPi, true);
        }

        b.addAction(actionPi(focusEnd ? "停止提醒" : "停止响铃", ACT_STOP, notifId * 10 + 1));
        if (focusEnd) {
            b.addAction(actionPi("稍后 5 分钟", ACT_SNOOZE, notifId * 10 + 2));
        } else if (!itemId.isEmpty() && !count) {
            // 完成/打卡/延后直达页面当场执行（延后会改任务时间并重新登记闹钟）
            if (habit) {
                b.addAction(Notifier.action(this, notifId * 10 + 3, "✓ 打卡", "habitdone:" + itemId, notifId));
                b.addAction(Notifier.action(this, notifId * 10 + 2, "延后 1 小时", "habitsnooze60:" + itemId + "|" + title, notifId));
            }
            else {
                b.addAction(Notifier.action(this, notifId * 10 + 3, "✓ 完成", "taskdone:" + itemId, notifId));
                b.addAction(Notifier.action(this, notifId * 10 + 2, "稍后 10 分钟", "tasksnooze:" + itemId, notifId));
            }
        } else if (slot != 900) {
            b.addAction(actionPi("延后 10 分钟", ACT_SNOOZE, notifId * 10 + 2));
        }
        return b.build();
    }

    /* 5.2.6：通知动作走广播，不走 getService——后台 startService 在
       Android 12+/ColorOS 会被拦，表现为点「停止响铃」没反应。广播必达，
       ActionReceiver 里直接停实例。 */
    private PendingIntent servicePi(String action, int req) {
        Intent i = new Intent(this, ActionReceiver.class);
        i.setAction("app.rixu.plan.exp.NOTIF_ACTION");
        i.putExtra("cmd", ACT_SNOOZE.equals(action) ? "alarmsnooze" : "alarmstop");
        i.putExtra("slot", slot);
        i.putExtra("open", open);
        i.putExtra("title", title);
        i.putExtra("nid", notifId);
        return PendingIntent.getBroadcast(this, req, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification.Action actionPi(String label, String action, int req) {
        Icon icon = Icon.createWithResource(this, Notifier.smallIcon(this));
        return new Notification.Action.Builder(icon, label, servicePi(action, req)).build();
    }

    /** 尊重静音/勿扰开启且正处静音/勿扰：不发声（振动模式仍可震，见 startVibrate）。 */
    private boolean soundAllowed() {
        if (!AlarmScheduler.prefs(this).getBoolean("alarmSound", true)) return false;
        return !respectSilent;
    }

    private void startSound() {
        final int gen = ++generation;
        stopSound();
        if (!soundAllowed()) return; // 响铃开关关/尊重静音：只弹通知+震动
        if (strong) raiseAlarmVolume();
        Uri found = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (found == null) found = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        if (found == null) found = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        if (found == null) return;
        final Uri uri = found;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            player.setDataSource(this, uri);
            player.setLooping(true);
            player.setVolume(1f, 1f);
            player.setOnErrorListener((mp, what, extra) -> { if (gen == generation && ringing) playFallback(uri); return true; });
            /* 5.0.1 异步 prepare：同步 prepare 在主线程解码铃声，通知到点就卡一帧/ANR */
            player.setOnPreparedListener(mp -> { try { if (gen == generation && ringing) mp.start(); } catch (Exception ignored) {} });
            player.prepareAsync();
        } catch (Exception e) {
            playFallback(uri);
        }
    }

    private void playFallback(Uri uri) {
        try {
            stopSound();
            fallbackTone = RingtoneManager.getRingtone(this, uri);
            if (fallbackTone != null) {
                fallbackTone.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                if (Build.VERSION.SDK_INT >= 28) {
                    fallbackTone.setLooping(true);
                    fallbackTone.setVolume(1f);
                }
                fallbackTone.play();
            }
        } catch (Exception ignored) {
        }
    }

    private void stopSound() {
        try { if (player != null) { player.stop(); player.release(); } } catch (Exception ignored) {}
        player = null;
        try { if (fallbackTone != null) fallbackTone.stop(); } catch (Exception ignored) {}
        fallbackTone = null;
    }

    /** 强提醒把闹钟流音量抬到至少 85%（原值存 prefs，关铃恢复）。
        闹钟音量被调得很低正是「提醒太轻」的一大来源。 */
    private void raiseAlarmVolume() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
            int cur = am.getStreamVolume(AudioManager.STREAM_ALARM);
            int target = Math.max(cur, (int) Math.ceil(max * 0.85));
            if (target <= cur) return;
            prevAlarmVol = cur;
            raisedAlarmVol = target;
            AlarmScheduler.prefs(this).edit()
                    .putInt("focusPrevAlarmVol", cur)
                    .putInt("focusRaisedAlarmVol", target).apply();
            am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0);
        } catch (Exception ignored) {}
    }

    private void startVibrate() {
        if (!AlarmScheduler.prefs(this).getBoolean("alarmVibrate", true)) return; // 振动开关关
        /* 尊重静音：完全静音时不震；振动模式/勿扰时只震不响 */
        if (respectSilent) {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null && am.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return;
            } catch (Exception ignored) {}
        }
        try {
            vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) return;
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM).build();
            if (strong && Build.VERSION.SDK_INT >= 26) {
                long[] timings = {0, 700, 200, 700, 200, 1000, 350};
                int[] amps = {0, 255, 0, 255, 0, 255, 0};
                vibrator.vibrate(VibrationEffect.createWaveform(timings, amps, 0), attrs);
            } else {
                long[] pattern = {0, 500, 250, 500, 250, 800, 400};
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), attrs);
                } else {
                    vibrator.vibrate(pattern, 0);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rixu:alarm");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(2 * 60_000L);
        } catch (Exception ignored) {
        }
    }

    private void stopEverything() {
        ringing = false;
        generation++; /* 异步 prepare 完成回调凭代次作废，关后不复响 */
        if (instance == this) instance = null;
        try { handler.removeCallbacksAndMessages(null); } catch (Exception ignored) {}
        stopSound();
        try { if (vibrator != null) vibrator.cancel(); } catch (Exception ignored) {}
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.cancel();
        } catch (Exception ignored) {}
        restoreRaisedVolume(this);
        prevAlarmVol = -1;
        raisedAlarmVol = -1;
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        try { stopForeground(true); } catch (Exception ignored) {}
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && notifId != 0) nm.cancel(notifId);
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        stopEverything();
        super.onDestroy();
    }
}
