package app.rixu.plan.exp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.app.AlarmManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 通知（yun 2026-12-28：只有专注计时上岛，其他常驻）：
 * - 重要任务 = 常驻 ongoing 通知（4.7.6 按钮完成/稍后10分钟/打开），不上岛；
 * - 今日剩余 = 常驻 InboxStyle 全列表，按钮打开清单/完成第一件/关闭常驻；
 * - 专注计时进行中 = ongoing 进度通知 + Live Update/流体云提升请求
 *   （不用上岛，常驻）+ 倒计时 + 暂停/继续/结束；
 * - 任务/习惯提醒、闹钟兜底不上岛；
 * - 到点提醒/闹钟兜底为普通通知，可滑掉，按钮直接处理。
 * - 任务/习惯提醒带「完成/打卡」「延后 10 分钟」动作，动作经
 *   ActionReceiver 写入 pending，页面回到前台时 nativePull 执行。
 * - 渠道分组：番茄钟 / 任务提醒 / 习惯提醒，用户可在系统设置分别控制。
 */
public final class Notifier {
    public static final String CH_FOCUS = "rixu_focus";
    public static final String CH_FOCUS2 = "rixu_focus2";
    public static final String CH_TASKS = "rixu_tasks2";
    public static final String CH_TASKS_OLD = "rixu_tasks";
    public static final String CH_HABITS = "rixu_habits2";
    public static final String CH_HABITS_OLD = "rixu_habits";
    public static final String CH_ALARM = "rixu_alarm";
    public static final String CH_ALARM2 = "rixu_alarm2";
    public static final String CH_ALARM_SILENT = "rixu_alarm_silent";
    /* 5.2.8 专注结束强提醒渠道：高重要性+强震（铃声由 AlarmService 闹钟流循环）；
       RESPECT 版不绕勿扰，供「尊重静音/勿扰」开启时使用 */
    public static final String CH_FOCUS_END = "rixu_focus_end";
    public static final String CH_FOCUS_END_RESPECT = "rixu_focus_end_respect";
    public static final int FOCUS_ID = 4001;
    public static final int PINNED_ID = 4002;
    // 4.7.6：今日剩余常驻（与重要任务常驻分开两条）；后台守护前台服务通知
    public static final String CH_TODAY = "rixu_today";
    public static final String CH_KEEPALIVE = "rixu_keepalive";
    public static final int TODAY_ID = 4003;
    public static final int KEEPALIVE_ID = 4004;
    private static final String GROUP = "rixu";
    // 5.2.3 流体云胶囊文字是静态 shortCriticalText，只发一次会卡住：
    // 原生每秒按同一 endAt 重发通知，胶囊/正文/进度与软件内倒计时同源。
    private static final Handler FOCUS_TICKER = new Handler(Looper.getMainLooper());
    private static Runnable focusTickTask;
    private static void stopFocusTicker() {
        if (focusTickTask != null) { FOCUS_TICKER.removeCallbacks(focusTickTask); focusTickTask = null; }
    }
    private static void startFocusTicker(final Context ctx) {
        stopFocusTicker();
        final Context app = ctx.getApplicationContext();
        focusTickTask = new Runnable() {
            @Override public void run() {
                SharedPreferences pr = prefs(app);
                if (!"running".equals(pr.getString("focusState", ""))) { focusTickTask = null; return; }
                long endAt = pr.getLong("focusEndAt", 0);
                long now = System.currentTimeMillis();
                if (endAt > 0 && endAt <= now) { focusTickTask = null; return; }
                postFocus(app, "running", pr.getString("focusTitle", "自由专注"),
                        endAt, pr.getLong("focusRemain", 0), pr.getLong("focusTotal", 0),
                        pr.getLong("focusStartedAt", 0));
                long delay;
                if (endAt > 0) delay = ((endAt - now - 1) % 1000) + 1;
                else delay = 1000 - (now % 1000);
                FOCUS_TICKER.postDelayed(this, Math.max(50, delay));
            }
        };
        long endAt = prefs(ctx).getLong("focusEndAt", 0);
        long now = System.currentTimeMillis();
        long delay = endAt > now ? ((endAt - now - 1) % 1000) + 1 : 1000 - (now % 1000);
        FOCUS_TICKER.postDelayed(focusTickTask, Math.max(50, delay));
    }
    static long ceilRemain(long endAt, long now) {
        return endAt > now ? (endAt - now + 999) / 1000 : 0;
    }

    private Notifier() {}

    private static NotificationManager nm(Context ctx) {
        return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
    }

    public static int smallIcon(Context ctx) {
        int id = ctx.getResources().getIdentifier("ic_stat_rixu", "drawable", ctx.getPackageName());
        if (id != 0) return id;
        id = ctx.getResources().getIdentifier("ic_launcher", "mipmap", ctx.getPackageName());
        return id != 0 ? id : android.R.drawable.ic_dialog_info;
    }

    private static Bitmap largeIconCache;
    /** 通知大图标：新应用图标（凹槽圆盘）原图，展开/横幅右侧显示，质感对齐应用内。
     *  标准样式内添加，展开/横幅右侧显示。 */
    public static Bitmap largeIcon(Context ctx) {
        if (largeIconCache != null) return largeIconCache;
        try {
            int id = ctx.getResources().getIdentifier("ic_launcher", "mipmap", ctx.getPackageName());
            if (id != 0) {
                Bitmap full = BitmapFactory.decodeResource(ctx.getResources(), id);
                /* 5.0.1：大图标降到 128px，原图整张进通知 parcel 又慢又吃内存 */
                if (full != null && full.getWidth() > 128) {
                    largeIconCache = Bitmap.createScaledBitmap(full, 128, 128, true);
                    if (largeIconCache != full) full.recycle();
                } else largeIconCache = full;
            }
        } catch (Exception ignored) {}
        return largeIconCache;
    }
    /** 分类配色：任务橙红 / 习惯绿 / 倒数日蓝 / 专注红点红 */
    public static int colorOf(boolean habit, boolean count) {
        return habit ? 0xFF2E9E6B : count ? 0xFF3A7BFF : 0xFFF0643C;
    }

    private static volatile boolean channelsEnsured = false;
    public static void ensureChannels(Context ctx) {
        /* 5.0.1：渠道每进程只建一次。此前每次发通知都 delete+create 多个渠道
           （多次系统 IPC），通知一到就卡；渠道建好后系统持久化，无需重复。 */
        if (channelsEnsured) return;
        NotificationManager nm = nm(ctx);
        if (nm == null) return;
        channelsEnsured = true;
        // 专注常驻渠道（旧 rixu_focus 已删；同 id 重建只更新名称/描述）
        try { nm.deleteNotificationChannel(CH_FOCUS); } catch (Exception ignored) {}
        {
            NotificationChannel ch = new NotificationChannel(
                    CH_FOCUS2, "专注计时", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("专注计时进行中上岛显示进度，通知栏常驻可暂停/结束");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        // 4.7.1 系统级明显：任务/习惯换新渠道（旧渠道重要性被系统/用户改低后
        // 程序改不回来），高重要性=横幅弹出+声音+震动+锁屏可见
        try { nm.deleteNotificationChannel(CH_TASKS_OLD); } catch (Exception ignored) {}
        if (nm.getNotificationChannel(CH_TASKS) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_TASKS, "任务提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("任务到点横幅弹出，可直接完成或延后");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 350, 150, 350});
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try { ch.setBypassDnd(true); } catch (Exception ignored) {}
            nm.createNotificationChannel(ch);
        }
        // 3.6.2：旧闹钟渠道可能被系统/用户改过声音且渠道创建后不可改，
        // 换新渠道 rixu_alarm2（高重要性+震动；铃声由 AlarmService 闹钟流循环播放）
        try { nm.deleteNotificationChannel(CH_ALARM); } catch (Exception ignored) {}
        if (nm.getNotificationChannel(CH_ALARM2) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_ALARM2, "系统闹钟提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("任务/习惯/番茄/倒计时到点：闹钟铃声 + 震动 + 全屏提醒");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 500, 250, 500, 250, 800});
            ch.setSound(null, null);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try { ch.setBypassDnd(true); } catch (Exception ignored) {}
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_ALARM_SILENT) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_ALARM_SILENT, "系统闹钟提醒（无振动）", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("振动开关关闭时使用：只弹通知，不振动");
            ch.enableVibration(false);
            ch.setSound(null, null);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try { ch.setBypassDnd(true); } catch (Exception ignored) {}
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_FOCUS_END) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_FOCUS_END, "专注结束强提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("专注到点：闹钟铃声循环 + 强震 + 全屏提醒，停止/延后/滑动关闭");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 700, 200, 700, 200, 1000});
            ch.setSound(null, null); /* 铃声由 AlarmService 闹钟流循环播放 */
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try { ch.setBypassDnd(true); } catch (Exception ignored) {}
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_FOCUS_END_RESPECT) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_FOCUS_END_RESPECT, "专注结束提醒（尊重勿扰）",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("开启「尊重静音/勿扰」且正处静音/勿扰时使用：不绕勿扰");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 700, 200, 700, 200, 1000});
            ch.setSound(null, null);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        try { nm.deleteNotificationChannel(CH_HABITS_OLD); } catch (Exception ignored) {}
        if (nm.getNotificationChannel(CH_HABITS) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_HABITS, "习惯提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("习惯到点横幅弹出，可直接打卡");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 250, 120, 250});
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            try { ch.setBypassDnd(true); } catch (Exception ignored) {}
            nm.createNotificationChannel(ch);
        }
        // 4.7.6 今日常驻 / 后台守护：低重要性静默常驻，不横幅不响铃
        if (nm.getNotificationChannel(CH_TODAY) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_TODAY, "今日清单常驻", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("今日剩余任务常驻列表，展开看全部，可直接完成第一件");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_KEEPALIVE) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_KEEPALIVE, "后台提醒守护", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("开启后台守护时常驻：本地闹钟与常驻通知保活（无推送通道）");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    public static void ensureChannel(Context ctx) { ensureChannels(ctx); }

    private static PendingIntent openIntent(Context ctx, int req, String open) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (open != null && !open.isEmpty()) intent.putExtra("open", open);
        return PendingIntent.getActivity(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 深链 Intent：page=notes/record/photo/edit/list，MainActivity 转发给 WebView（不 reload）。 */
    public static Intent pageIntent(Context ctx, String page, String noteId, String act) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setAction("app.rixu.plan.exp.OPEN_PAGE");
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (page != null && !page.isEmpty()) intent.putExtra("page", page);
        if (noteId != null && !noteId.isEmpty()) intent.putExtra("noteId", noteId);
        if (act != null && !act.isEmpty()) intent.putExtra("pageAction", act);
        return intent;
    }

    /** 「打开 / 打开清单」按钮：直达 Activity（open 形如 open:t:<id>，或 page:<page>）。 */
    public static Notification.Action openAction(Context ctx, int req, String label, String open) {
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        Intent intent;
        if (open != null && open.startsWith("page:")) {
            intent = pageIntent(ctx, open.substring(5), "", "");
        } else {
            intent = new Intent(ctx, MainActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (open != null && !open.isEmpty()) intent.putExtra("open", open);
        }
        PendingIntent pi = PendingIntent.getActivity(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(icon, label, pi).build();
    }

    /** 完整详情行：时间/地点/备注逐行不截断；无结构化字段时退回 body 原文。 */
    static String detailLines(String time, String place, String note, String body) {
        StringBuilder sb = new StringBuilder();
        if (time != null && !time.isEmpty()) sb.append("时间：").append(time);
        if (place != null && !place.isEmpty()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("地点：").append(place);
        }
        if (note != null && !note.isEmpty()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("备注：").append(note);
        }
        if (sb.length() == 0 && body != null) sb.append(body);
        return sb.toString();
    }

    public static Notification.Action action(Context ctx, int req, String label, String cmd, int nid) {
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        // 4.4.1：完成/打卡/延后直达 Activity 当场执行。
        // 4.5.1：去掉 autoBack 自动退回——点完 1.2 秒应用自己消失，
        // 用户看到的就是「闪退」；冷启动时页面还没加载完 pending 甚至没执行就退了。
        // 现在点完留在应用里，页面 toast 显示结果（已完成/已延后）。
        /* 5.0.1 通知路径根治：完成/打卡/延后/关闭常驻一律走广播 ActionReceiver，
           只写 pending + 乐观刷通知，绝不拉起 MainActivity/WebView。
           此前这些按钮是 Activity PendingIntent，点一下就冷启动整页重渲染，
           正是 yun 说的「有通知最卡、还闪退」。页面在前台时广播会顺手
           applyPendingNow 当场执行；不在前台则下次打开执行，通知先消失。 */
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction("app.rixu.plan.exp.NOTIF_ACTION");
        intent.putExtra("cmd", cmd);
        intent.putExtra("nid", nid);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(icon, label, pi).build();
    }

    /** 常驻通知里一句话加任务（RemoteInput，本地解析不用 AI） */
    public static Notification.Action addTaskAction(Context ctx, int req) {
        RemoteInput input = new RemoteInput.Builder("rixu_add_text")
                .setLabel("一句话加任务，如 明早八点取药").build();
        /* 5.0.1：一句话加任务也走广播，不拉界面；ActionReceiver 收 RemoteInput
           写 pending，页面下次打开/前台时解析建任务。 */
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction("app.rixu.plan.exp.NOTIF_ADD");
        PendingIntent pi = PendingIntent.getBroadcast(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        return new Notification.Action.Builder(icon, "＋ 一句话加任务", pi)
                .addRemoteInput(input).build();
    }

    /** 专注上岛（yun 2026-12-31 4.7.1 定版，覆盖此前不用上岛）：
     *  Android 16 Live Update 提升请求 + 胶囊短文本（剩余时间/暂停），
     *  ColorOS 流体云据此收纳；系统不支持或未授权时退化为常驻通知，不崩。 */
    public static void promote(Notification.Builder b, String shortText) {
        try {
            if (Build.VERSION.SDK_INT >= 36) {
                // 本地 android-36 jar 无 setRequestPromotedOngoing 公开签名：
                // 反射调用真机 API + 写 androidx 同名 extras，双保险
                try {
                    b.getClass().getMethod("setRequestPromotedOngoing", boolean.class)
                            .invoke(b, true);
                } catch (Exception ignored) {}
                Bundle extras = new Bundle();
                extras.putBoolean("android.requestPromotedOngoing", true);
                b.addExtras(extras);
                if (shortText != null && !shortText.isEmpty()) {
                    b.setShortCriticalText(shortText);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 通用即时通知（页面 rixu.notify） */
    public static void show(Context ctx, int id, String title, String body, String open) {
        ensureChannels(ctx);
        Notification n = new Notification.Builder(ctx, CH_TASKS)
                .setSmallIcon(smallIcon(ctx))
                .setContentTitle(title)
                .setContentText(body)
                .setLargeIcon(largeIcon(ctx))
                .setStyle(new Notification.BigTextStyle().bigText(body).setBigContentTitle(title))
                .setContentIntent(openIntent(ctx, id, open))
                .setSubText("日序手记")
                .setColor(0xFFF0643C)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.notify(id, n);
    }

    /** 任务/习惯到点提醒：带完成/延后/打开动作。open 形如 open:t:<id> / open:h:<id>。
     *  4.7.6：标题只放任务名（完整不截断靠 BigText 展开；收起一行截断是系统限制），
     *  抬头小字「日序手记·任务提醒」，正文时间/地点/备注完整换行，删「删除任务」按钮。 */
    public static void showReminder(Context ctx, int id, String title, String body, String open) {
        showReminderFull(ctx, id, title, body, open, "", "", "");
    }

    public static void showReminderFull(Context ctx, int id, String title, String body,
                                        String open, String time, String place, String note) {
        ensureChannels(ctx);
        boolean habit = open != null && open.startsWith("open:h:");
        boolean count = open != null && open.startsWith("open:c:");
        String itemId = "";
        if (open != null && open.length() > 7) itemId = open.substring(7);
        String kind = habit ? "习惯提醒" : count ? "倒数日" : "任务提醒";
        String detail = detailLines(time, place, note, body);
        if (detail.isEmpty()) detail = "到时间了";
        Notification.Builder b = new Notification.Builder(ctx, habit ? CH_HABITS : CH_TASKS)
                .setSmallIcon(smallIcon(ctx))
                .setContentTitle(title)
                .setContentText(detail.replace("\n", " · "))
                .setLargeIcon(largeIcon(ctx))
                .setStyle(new Notification.BigTextStyle().bigText(detail)
                        .setBigContentTitle(title).setSummaryText("日序手记·" + kind))
                .setContentIntent(openIntent(ctx, id, open))
                .setSubText("日序手记·" + kind)
                .setColor(colorOf(habit, count))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(false)
                .setTimeoutAfter(30 * 60 * 1000L)
                .setAutoCancel(true);
        if (!itemId.isEmpty() && !count) {
            if (habit) {
                b.addAction(action(ctx, id * 10 + 1, "✓ 打卡", "habitdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 1 小时", "habitsnooze60:" + itemId + "|" + title, id));
                b.addAction(openAction(ctx, id * 10 + 3, "打开", open));
            } else {
                b.addAction(action(ctx, id * 10 + 1, "✓ 完成", "taskdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "稍后 10 分钟", "tasksnooze:" + itemId, id));
                b.addAction(openAction(ctx, id * 10 + 3, "打开", open));
            }
        }
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.notify(id, b.build());
    }

    /** 页面 rixu.pinned 桥：重要任务常驻通知。
     *  JSON {on,id,title,time,place|location,note|notes,body,done,total,
     *        remaining:[{id,title,time}], todayOn}（旧 {on,id,title,body,done,total} 兼容）。
     *  4.7.6：标题只放完整任务名，抬头小字「日序手记·重要任务」，正文时间/地点/备注
     *  完整换行（BigText 展开全文；收起一行截断是系统限制），进度一行小字，
     *  按钮完成/稍后 10 分钟/打开（删删除任务）。带 remaining 时同步刷新今日常驻。 */
    public static void pinnedFromJson(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload);
            NotificationManager nm = nm(ctx);
            if (nm == null) return;
            prefs(ctx).edit().putString("pinnedPayload", payload).apply();
            if (o.has("remaining") && o.optBoolean("todayOn", true)) {
                JSONObject t = new JSONObject();
                t.put("on", o.optBoolean("on", false));
                t.put("remaining", o.optJSONArray("remaining"));
                t.put("done", o.optInt("done", 0));
                t.put("total", o.optInt("total", 0));
                todayFromJson(ctx, t.toString());
            }
            if (!o.optBoolean("on", false)) { nm.cancel(PINNED_ID); return; }
            ensureChannels(ctx);
            String id = o.optString("id", "");
            String title = o.optString("title", o.optString("name", "重要任务"));
            int done = o.optInt("done", 0), total = Math.max(1, o.optInt("total", 1));
            JSONArray rem = o.optJSONArray("remaining");
            int remain = rem == null ? Math.max(0, total - done) : rem.length();
            String progress = o.optString("progressText", "");
            if (progress.isEmpty()) progress = "今日进度 " + done + "/" + total + " · 还剩 " + remain + " 件";
            String detail = detailLines(o.optString("time", ""),
                    o.optString("place", o.optString("location", "")),
                    o.optString("note", o.optString("notes", "")),
                    o.optString("body", ""));
            String big = detail.isEmpty() ? progress : detail + "\n" + progress;
            Notification.Builder b = new Notification.Builder(ctx, CH_TASKS)
                    .setSmallIcon(smallIcon(ctx))
                    .setContentTitle(title)
                    .setContentText(detail.isEmpty() ? progress : detail.replace("\n", " · "))
                    .setContentIntent(openIntent(ctx, PINNED_ID, id.isEmpty() ? null : "open:t:" + id))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setLargeIcon(largeIcon(ctx))
                    .setProgress(total, Math.min(done, total), false)
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(big)
                            .setBigContentTitle(title)
                            .setSummaryText(progress))
                    .setSubText("日序手记·重要任务")
                    .setColor(0xFFF0643C);
            if (!id.isEmpty()) {
                b.addAction(action(ctx, PINNED_ID * 10 + 1, "✓ 完成", "taskdone:" + id, PINNED_ID));
                b.addAction(action(ctx, PINNED_ID * 10 + 2, "稍后 10 分钟", "tasksnooze:" + id, PINNED_ID));
            }
            b.addAction(openAction(ctx, PINNED_ID * 10 + 3, "打开",
                    id.isEmpty() ? "page:list" : "open:t:" + id));
            nm.notify(PINNED_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    /** 页面 rixu.today / rixu.todaypinned 桥：今日剩余常驻。
     *  JSON {on, remaining|tasks:[{id,title,time}], done, total}。
     *  InboxStyle 展开列全部剩余任务完整名+时间（收起一行截断是系统限制）；
     *  按钮打开清单/完成第一件/关闭常驻（todayoff 经 pending 通知页面关开关）。 */
    public static void todayFromJson(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload);
            NotificationManager nm = nm(ctx);
            if (nm == null) return;
            prefs(ctx).edit().putString("todayPayload", payload).apply();
            JSONArray rem = o.optJSONArray("remaining");
            if (rem == null) rem = o.optJSONArray("tasks");
            if (!o.optBoolean("on", false) || rem == null || rem.length() == 0) {
                nm.cancel(TODAY_ID);
                return;
            }
            ensureChannels(ctx);
            int done = o.optInt("done", 0);
            int total = o.optInt("total", done + rem.length());
            String progress = "今日进度 " + done + "/" + total + " · 还剩 " + rem.length() + " 件";
            Notification.InboxStyle style = new Notification.InboxStyle()
                    .setBigContentTitle("今日剩余 " + rem.length() + " 件")
                    .setSummaryText(progress);
            String firstId = "", firstLine = "";
            for (int i = 0; i < rem.length(); i++) {
                JSONObject t = rem.optJSONObject(i);
                if (t == null) continue;
                String time = t.optString("time", "");
                String name = t.optString("title", t.optString("name", ""));
                String line = time.isEmpty() ? name : time + "  " + name;
                style.addLine(line);
                if (firstId.isEmpty()) { firstId = t.optString("id", ""); firstLine = line; }
            }
            Notification.Builder b = new Notification.Builder(ctx, CH_TODAY)
                    .setSmallIcon(smallIcon(ctx))
                    .setContentTitle("今日剩余 " + rem.length() + " 件")
                    .setContentText(firstLine)
                    .setContentIntent(PendingIntent.getActivity(ctx, TODAY_ID,
                            pageIntent(ctx, "list", "", ""),
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setLargeIcon(largeIcon(ctx))
                    .setStyle(style)
                    .setSubText("日序手记·今日清单")
                    .setColor(0xFFF0643C);
            b.addAction(openAction(ctx, TODAY_ID * 10 + 1, "打开清单", "page:list"));
            if (!firstId.isEmpty()) {
                b.addAction(action(ctx, TODAY_ID * 10 + 2, "✓ 完成第一件", "taskdone:" + firstId, TODAY_ID));
            }
            b.addAction(action(ctx, TODAY_ID * 10 + 3, "✕ 关闭常驻", "todayoff", TODAY_ID));
            nm.notify(TODAY_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    /** 页面 rixu.focus 桥：JSON {state,title,endAt,remainSec,totalSec} */
    public static void focusFromJson(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload);
            /* 5.2.8：页面设置同步原生（备份恢复后也随专注桥对齐） */
            if (o.has("strong") || o.has("respect")) {
                prefs(ctx).edit()
                        .putBoolean("focusStrong528", o.optBoolean("strong", true))
                        .putBoolean("focusRespect528", o.optBoolean("respect", false))
                        .apply();
            }
            String state = o.optString("state", "off");
            if ("off".equals(state)) { cancelFocus(ctx); return; }
            showFocus(ctx, state, o.optString("title", "自由专注"),
                    o.optLong("endAt", 0), o.optLong("remainSec", 0), o.optLong("totalSec", 0));
        } catch (Exception ignored) {
        }
    }

    public static void showFocus(Context ctx, String state, String title,
                                 long endAt, long remainSec, long totalSec) {
        boolean running = "running".equals(state);
        long now = System.currentTimeMillis();
        if (running && endAt > 0) remainSec = ceilRemain(endAt, now);
        long startedAt = (running && endAt == 0) ? now - remainSec * 1000 : 0;
        prefs(ctx).edit()
                .putString("focusState", state)
                .putString("focusTitle", title)
                .putLong("focusEndAt", endAt)
                .putLong("focusRemain", remainSec)
                .putLong("focusTotal", totalSec)
                .putLong("focusStartedAt", startedAt)
                .apply();
        scheduleFocusEnd(ctx, running ? endAt : 0, title);
        postFocus(ctx, state, title, endAt, remainSec, totalSec, startedAt);
        if (running) startFocusTicker(ctx); else stopFocusTicker();
    }

    private static void postFocus(Context ctx, String state, String title,
                                  long endAt, long remainSec, long totalSec, long startedAt) {
        ensureChannels(ctx);
        boolean running = "running".equals(state);
        long now = System.currentTimeMillis();
        if (running && endAt > 0) remainSec = ceilRemain(endAt, now);
        if (running && endAt == 0 && startedAt > 0) remainSec = Math.max(0, (now - startedAt) / 1000);
        String mmss = String.format("%02d:%02d", remainSec / 60, remainSec % 60);
        Notification.Builder b = new Notification.Builder(ctx, CH_FOCUS2)
                .setSmallIcon(smallIcon(ctx))
                .setContentTitle((running ? "专注中 · " : "已暂停 · ") + title)
                .setContentText(running ? "还剩 " + mmss : "已暂停，还剩 " + mmss)
                .setContentIntent(openIntent(ctx, FOCUS_ID, "open:focus"))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(running)
                .setLargeIcon(largeIcon(ctx))
                .setCategory(Notification.CATEGORY_STOPWATCH)
                .setColor(0xFFE5484D)
                .setSubText("日序手记专注")
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (running && endAt > now) {
            b.setWhen(endAt).setUsesChronometer(true).setChronometerCountDown(true);
        } else if (running && startedAt > 0) {
            b.setWhen(startedAt).setUsesChronometer(true).setChronometerCountDown(false);
            b.setContentText("已专注 " + mmss);
        }
        long done = totalSec > 0 ? Math.max(0, totalSec - remainSec) : 0;
        if (Build.VERSION.SDK_INT >= 36) {
            Notification.ProgressStyle style = new Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgress(totalSec > 0 ? (int) Math.min(100, done * 100 / totalSec) : 0);
            if (totalSec > 0) {
                style.addProgressSegment(new Notification.ProgressStyle.Segment(100)
                        .setColor(0xFFF0643C));
            }
            try { style.setProgressTrackerIcon(Icon.createWithResource(ctx, smallIcon(ctx))); }
            catch (Exception ignored) {}
            b.setStyle(style);
            promote(b, running ? mmss : "暂停");
        } else if (totalSec > 0) {
            b.setProgress((int) totalSec, (int) done, false);
        }
        if (Build.VERSION.SDK_INT >= 36 && totalSec <= 0) promote(b, running ? mmss : "暂停");
        b.addAction(action(ctx, 9101, running ? "暂停" : "继续",
                running ? "focus:pause" : "focus:resume", FOCUS_ID));
        b.addAction(action(ctx, 9103, "+5 分钟", "focus:extend", FOCUS_ID));
        b.addAction(action(ctx, 9102, "结束", "focus:stop", FOCUS_ID));
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.notify(FOCUS_ID, b.build());
    }

    public static void cancelFocus(Context ctx) {
        stopFocusTicker();
        scheduleFocusEnd(ctx, 0, "");
        prefs(ctx).edit().remove("focusState").remove("focusTitle")
                .remove("focusEndAt").remove("focusRemain").remove("focusTotal").remove("focusStartedAt").apply();
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.cancel(FOCUS_ID);
    }

    /** 通知按钮在页面不在前台时，先乐观刷新通知本身，页面回前台再对齐计时 */
    public static void focusActionOptimistic(Context ctx, String cmd) {
        SharedPreferences p = prefs(ctx);
        String state = p.getString("focusState", "");
        String title = p.getString("focusTitle", "自由专注");
        long endAt = p.getLong("focusEndAt", 0);
        long remain = p.getLong("focusRemain", 0);
        long total = p.getLong("focusTotal", 0);
        if ("focus:stop".equals(cmd)) { cancelFocus(ctx); return; }
        if ("focus:extend".equals(cmd)) {
            if ("running".equals(state) && endAt > System.currentTimeMillis())
                showFocus(ctx, "running", title, endAt + 300000L,
                        ceilRemain(endAt, System.currentTimeMillis()) + 300, total + 300);
            else if ("paused".equals(state))
                showFocus(ctx, "paused", title, 0, remain + 300, total + 300);
            return;
        }
        if ("focus:pause".equals(cmd) && "running".equals(state)) {
            long left = endAt > 0 ? ceilRemain(endAt, System.currentTimeMillis()) : remain;
            showFocus(ctx, "paused", title, 0, left, total);
        } else if ("focus:resume".equals(cmd) && "paused".equals(state)) {
            showFocus(ctx, "running", title, System.currentTimeMillis() + remain * 1000, remain, total);
        }
    }

    /** 系统闹钟到点：闹钟铃声+震动，可选全屏提醒，带完成/延后/打卡动作 */
    /** 闹钟停止/延后广播动作（带 slot，ActionReceiver 直达 dismiss/snooze）。 */
    public static Notification.Action alarmAction(Context ctx, int req, String label,
            String cmd, int slot, int nid, String open, String title) {
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction("app.rixu.plan.exp.NOTIF_ACTION");
        intent.putExtra("cmd", cmd);
        intent.putExtra("slot", slot);
        intent.putExtra("nid", nid);
        intent.putExtra("open", open == null ? "" : open);
        intent.putExtra("title", title == null ? "" : title);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(icon, label, pi).build();
    }

    public static void showAlarmFallback(Context ctx, int id, String body, String open) {
        ensureChannels(ctx);
        boolean habit = open != null && open.startsWith("open:h:");
        boolean count = open != null && open.startsWith("open:c:");
        boolean focusEnd = id == 2000 + 900;
        boolean strong = focusEnd && AlarmService.focusStrongPref(ctx);
        boolean respect = strong && AlarmService.focusRespectPref(ctx)
                && AlarmService.silentOrDnd(ctx);
        String itemId = (open != null && open.length() > 7) ? open.substring(7) : "";
        String head = (body == null || body.isEmpty()) ? "日序手记提醒" : body;
        Notification.Builder b = new Notification.Builder(ctx,
                strong ? (respect ? CH_FOCUS_END_RESPECT : CH_FOCUS_END) : CH_ALARM2)
                .setSmallIcon(smallIcon(ctx))
                .setLargeIcon(largeIcon(ctx))
                .setContentTitle(head)
                .setContentText(focusEnd ? "专注时间到 · 点停止提醒，或稍后 5 分钟再提醒"
                        : count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面")
                .setStyle(new Notification.BigTextStyle()
                        .bigText(focusEnd ? "专注时间到 · 点停止提醒，或稍后 5 分钟再提醒；滑动通知也可关闭"
                                : count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面，按钮直接处理")
                        .setBigContentTitle(head)
                        .setSummaryText(focusEnd ? "专注结束" : count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒"))
                .setContentIntent(openIntent(ctx, id, open))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setSubText("日序手记·" + (focusEnd ? "专注结束" : count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒"))
                .setColor(focusEnd ? 0xFFE5484D : colorOf(habit, count))
                .setOngoing(false)
                .setTimeoutAfter(30 * 60 * 1000L)
                .setAutoCancel(true);
        if (focusEnd) {
            b.setDeleteIntent(alarmAction(ctx, id * 10 + 9, "", "alarmstop", 900, id, open, head)
                    .actionIntent);
        }
        if (strong || prefs(ctx).getBoolean("alarmFull501", false)) {
            /* 全屏拉起应用显示停止横幅，不带 alarmstop 防自关 */
            Intent fullApp = new Intent(ctx, MainActivity.class);
            fullApp.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (open != null && !open.isEmpty()) fullApp.putExtra("open", open);
            if (focusEnd) {
                fullApp.putExtra("focusend", 900);
                fullApp.putExtra("focusendtitle", head);
            }
            b.setFullScreenIntent(PendingIntent.getActivity(ctx, id + 50000, fullApp,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE), true);
        }
        if (focusEnd) {
            b.addAction(alarmAction(ctx, id * 10 + 1, "停止提醒", "alarmstop", 900, id, open, head));
            b.addAction(alarmAction(ctx, id * 10 + 2, "稍后 5 分钟", "alarmsnooze", 900, id, open, head));
        } else if (!itemId.isEmpty() && !count) {
            if (habit) {
                b.addAction(action(ctx, id * 10 + 1, "✓ 打卡", "habitdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 1 小时", "habitsnooze60:" + itemId + "|" + body, id));
                b.addAction(action(ctx, id * 10 + 3, "✕ 关闭", "notifclose", id));
            } else {
                b.addAction(action(ctx, id * 10 + 1, "✓ 完成", "taskdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "稍后 10 分钟", "tasksnooze:" + itemId, id));
                b.addAction(openAction(ctx, id * 10 + 3, "打开", open));
            }
        }
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.notify(id, b.build());
    }
    /** 开机/解锁后恢复常驻通知与进行中的专注常驻通知 */
    public static void restorePersistent(Context ctx) {
        try {
            String pinned = prefs(ctx).getString("pinnedPayload", "");
            if (pinned != null && !pinned.isEmpty()) pinnedFromJson(ctx, pinned);
        } catch (Exception ignored) {}
        try {
            String today = prefs(ctx).getString("todayPayload", "");
            if (today != null && !today.isEmpty()) todayFromJson(ctx, today);
        } catch (Exception ignored) {}
        try {
            SharedPreferences p = prefs(ctx);
            String state = p.getString("focusState", "");
            long endAt = p.getLong("focusEndAt", 0);
            if ("running".equals(state) && endAt > 0 && endAt <= System.currentTimeMillis()) {
                cancelFocus(ctx);
            } else if ("running".equals(state) && endAt > System.currentTimeMillis()) {
                showFocus(ctx, "running", p.getString("focusTitle", "自由专注"),
                        endAt, ceilRemain(endAt, System.currentTimeMillis()),
                        p.getLong("focusTotal", 0));
            } else if ("paused".equals(state)) {
                showFocus(ctx, "paused", p.getString("focusTitle", "自由专注"),
                        0, p.getLong("focusRemain", 0), p.getLong("focusTotal", 0));
            }
        } catch (Exception ignored) {}
    }

    /** 番茄结束系统闹钟（slot 900） */
    public static void scheduleFocusEnd(Context ctx, long endAt, String title) {
        if (endAt > System.currentTimeMillis()) {
            AlarmScheduler.schedule(ctx, 900, endAt, "", "专注结束：" + title);
        } else {
            AlarmScheduler.cancel(ctx, 900);
        }
    }
}
