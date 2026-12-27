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
import android.app.AlarmManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import org.json.JSONObject;

/**
 * 通知（yun 2026-12-28：只有专注计时上岛，其他常驻）：
 * - 重要任务 = 常驻 ongoing 通知，按钮完成/删除/关闭常驻，不上岛；
 * - 专注计时进行中 = ongoing 进度通知 + Live Update/流体云提升请求
 *   （promote 只在 showFocus 调用）+ 倒计时 + 暂停/继续/结束；
 * - 任务/习惯提醒、闹钟兜底不上岛；
 * - 到点提醒/闹钟兜底为普通通知，可滑掉，按钮直接处理。
 * - 任务/习惯提醒带「完成/打卡」「延后 10 分钟」动作，动作经
 *   ActionReceiver 写入 pending，页面回到前台时 nativePull 执行。
 * - 渠道分组：番茄钟 / 任务提醒 / 习惯提醒，用户可在系统设置分别控制。
 */
public final class Notifier {
    public static final String CH_FOCUS = "rixu_focus";
    public static final String CH_FOCUS2 = "rixu_focus2";
    public static final String CH_TASKS = "rixu_tasks";
    public static final String CH_HABITS = "rixu_habits";
    public static final String CH_ALARM = "rixu_alarm";
    public static final String CH_ALARM2 = "rixu_alarm2";
    public static final String CH_ALARM_SILENT = "rixu_alarm_silent";
    public static final int FOCUS_ID = 4001;
    public static final int PINNED_ID = 4002;
    private static final String GROUP = "rixu";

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
            if (id != 0) largeIconCache = BitmapFactory.decodeResource(ctx.getResources(), id);
        } catch (Exception ignored) {}
        return largeIconCache;
    }
    /** 分类配色：任务橙红 / 习惯绿 / 倒数日蓝 / 专注红点红 */
    public static int colorOf(boolean habit, boolean count) {
        return habit ? 0xFF2E9E6B : count ? 0xFF3A7BFF : 0xFFF0643C;
    }

    public static void ensureChannels(Context ctx) {
        NotificationManager nm = nm(ctx);
        if (nm == null) return;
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
        if (nm.getNotificationChannel(CH_TASKS) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_TASKS, "任务提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("日序手记任务到点提醒，可直接完成或延后");
            ch.enableVibration(true);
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
        if (nm.getNotificationChannel(CH_HABITS) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_HABITS, "习惯提醒", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("日序手记习惯打卡提醒，可直接打卡");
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

    public static Notification.Action action(Context ctx, int req, String label, String cmd, int nid) {
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        // 4.4.1：完成/打卡/延后直达 Activity 当场执行。
        // 4.5.1：去掉 autoBack 自动退回——点完 1.2 秒应用自己消失，
        // 用户看到的就是「闪退」；冷启动时页面还没加载完 pending 甚至没执行就退了。
        // 现在点完留在应用里，页面 toast 显示结果（已完成/已延后）。
        if (cmd.startsWith("taskdone:") || cmd.startsWith("habitdone:")
                || cmd.startsWith("tasksnooze:") || cmd.startsWith("tasksnooze60:")
                || cmd.startsWith("taskdelete:") || cmd.equals("pinnedoff")) {
            Intent intent = new Intent(ctx, MainActivity.class);
            intent.setAction("app.rixu.plan.exp.NOTIF_CMD");
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            intent.putExtra("cmd", cmd);
            intent.putExtra("nid", nid);
            PendingIntent pi = PendingIntent.getActivity(ctx, req, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            return new Notification.Action.Builder(icon, label, pi).build();
        }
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
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setAction("app.rixu.plan.exp.NOTIF_ADD");
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // 4.5.1：同上，不再 autoBack 自动退回（会被看成闪退），留在应用里看结果
        PendingIntent pi = PendingIntent.getActivity(ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        Icon icon = Icon.createWithResource(ctx, smallIcon(ctx));
        return new Notification.Action.Builder(icon, "＋ 一句话加任务", pi)
                .addRemoteInput(input).build();
    }

    /** 4.5.3：不用上岛，任务常驻就行。promote 停用为空方法，不再请求 Live Update 提升。 */
    public static void promote(Notification.Builder b, String shortText) {}
    private static String shortOf(String t){ if(t==null)return ""; t=t.trim(); return t.length()>7?t.substring(0,7):t; }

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

    /** 任务/习惯到点提醒：带完成/延后动作。open 形如 open:t:<id> / open:h:<id> */
    public static void showReminder(Context ctx, int id, String title, String body, String open) {
        ensureChannels(ctx);
        boolean habit = open != null && open.startsWith("open:h:");
        boolean count = open != null && open.startsWith("open:c:");
        String itemId = "";
        if (open != null && open.length() > 7) itemId = open.substring(7);
        String kind = habit ? "习惯提醒" : count ? "倒数日" : "任务提醒";
        String detail = body + "\n点开进任务界面 · 下面按钮直接处理";
        Notification.Builder b = new Notification.Builder(ctx, habit ? CH_HABITS : CH_TASKS)
                .setSmallIcon(smallIcon(ctx))
                .setContentTitle(title)
                .setContentText(body)
                .setLargeIcon(largeIcon(ctx))
                .setStyle(new Notification.BigTextStyle().bigText(detail)
                        .setBigContentTitle(title).setSummaryText(kind))
                .setContentIntent(openIntent(ctx, id, open))
                .setSubText(kind)
                .setColor(colorOf(habit, count))
                .setCategory(Notification.CATEGORY_REMINDER)
                // 一条一条展开不分组堆叠；普通通知可滑掉，
                // 30 分钟自动过期，点按钮/正文即消失（常驻只有重要任务那条）
                .setOngoing(false)
                .setTimeoutAfter(30 * 60 * 1000L)
                .setAutoCancel(true);
        if (!itemId.isEmpty() && !count) {
            if (habit) {
                b.addAction(action(ctx, id * 10 + 1, "✓ 打卡", "habitdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 1 小时", "habitsnooze60:" + itemId + "|" + body, id));
                b.addAction(action(ctx, id * 10 + 3, "✕ 关闭", "notifclose", id));
            } else {
                b.addAction(action(ctx, id * 10 + 1, "✓ 完成", "taskdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 10 分钟", "tasksnooze:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 3, "删除任务", "taskdelete:" + itemId, id));
            }
        }
        NotificationManager nm = nm(ctx);
        if (nm != null) nm.notify(id, b.build());
    }

    /** 页面 rixu.pinned 桥：重要任务常驻通知。JSON {on,id,title,body,done,total}。
     *  4.3.9 前 Java 端缺此命令，落入默认导出分支每分钟弹文件管理——已修。 */
    public static void pinnedFromJson(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload);
            NotificationManager nm = nm(ctx);
            if (nm == null) return;
            prefs(ctx).edit().putString("pinnedPayload", payload).apply();
            if (!o.optBoolean("on", false)) { nm.cancel(PINNED_ID); return; }
            ensureChannels(ctx);
            String id = o.optString("id", "");
            int done = o.optInt("done", 0), total = Math.max(1, o.optInt("total", 1));
            Notification.Builder b = new Notification.Builder(ctx, CH_TASKS)
                    .setSmallIcon(smallIcon(ctx))
                    .setContentTitle(o.optString("title", "重要任务"))
                    .setContentText(o.optString("body", ""))
                    .setContentIntent(openIntent(ctx, PINNED_ID, id.isEmpty() ? null : "open:t:" + id))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setLargeIcon(largeIcon(ctx))
                    .setProgress(total, Math.min(done, total), false)
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(o.optString("body", "") + "\n今日进度 " + done + "/" + total
                                    + " · 按钮直接处理，「关闭常驻」清掉这条")
                            .setBigContentTitle(o.optString("title", "重要任务"))
                            .setSummaryText("重要任务常驻"))
                    .setSubText("重要任务")
                    .setColor(0xFFF0643C);
            if (!id.isEmpty()) {
                b.addAction(action(ctx, PINNED_ID * 10 + 1, "✓ 完成", "taskdone:" + id, PINNED_ID));
                b.addAction(action(ctx, PINNED_ID * 10 + 2, "删除任务", "taskdelete:" + id, PINNED_ID));
            }
            b.addAction(action(ctx, PINNED_ID * 10 + 3, "✕ 关闭常驻", "pinnedoff", PINNED_ID));
            nm.notify(PINNED_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    /** 页面 rixu.focus 桥：JSON {state,title,endAt,remainSec,totalSec} */
    public static void focusFromJson(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload);
            String state = o.optString("state", "off");
            if ("off".equals(state)) { cancelFocus(ctx); return; }
            showFocus(ctx, state, o.optString("title", "自由专注"),
                    o.optLong("endAt", 0), o.optLong("remainSec", 0), o.optLong("totalSec", 0));
        } catch (Exception ignored) {
        }
    }

    public static void showFocus(Context ctx, String state, String title,
                                 long endAt, long remainSec, long totalSec) {
        ensureChannels(ctx);
        boolean running = "running".equals(state);
        if (running && endAt > 0) remainSec = Math.max(0, (endAt - System.currentTimeMillis()) / 1000);
        prefs(ctx).edit()
                .putString("focusState", state)
                .putString("focusTitle", title)
                .putLong("focusEndAt", endAt)
                .putLong("focusRemain", remainSec)
                .putLong("focusTotal", totalSec)
                .apply();

        scheduleFocusEnd(ctx, running ? endAt : 0, title);
        String mmss = String.format("%02d:%02d", remainSec / 60, remainSec % 60);
        Notification.Builder b = new Notification.Builder(ctx, CH_FOCUS2)
                .setSmallIcon(smallIcon(ctx))
                .setContentTitle((running ? "专注中 · " : "已暂停 · ") + title)
                .setContentText(running ? "还剩 " + mmss : "已暂停，还剩 " + mmss)
                .setContentIntent(openIntent(ctx, FOCUS_ID, null))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(running)
                .setLargeIcon(largeIcon(ctx))
                .setCategory(Notification.CATEGORY_STOPWATCH)
                .setColor(0xFFE5484D)
                .setSubText("日序手记专注")
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (running && endAt > System.currentTimeMillis()) {
            b.setWhen(endAt).setUsesChronometer(true).setChronometerCountDown(true);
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
            // 专注计时上岛：请求 Live Update/流体云提升，胶囊显剩余时间；
            // 暂停时胶囊显「暂停」，仍占岛方便继续/结束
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
        scheduleFocusEnd(ctx, 0, "");
        prefs(ctx).edit().remove("focusState").remove("focusTitle")
                .remove("focusEndAt").remove("focusRemain").remove("focusTotal").apply();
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
                        Math.max(0, (endAt - System.currentTimeMillis()) / 1000) + 300, total + 300);
            else if ("paused".equals(state))
                showFocus(ctx, "paused", title, 0, remain + 300, total + 300);
            return;
        }
        if ("focus:pause".equals(cmd) && "running".equals(state)) {
            long left = endAt > 0 ? Math.max(0, (endAt - System.currentTimeMillis()) / 1000) : remain;
            showFocus(ctx, "paused", title, 0, left, total);
        } else if ("focus:resume".equals(cmd) && "paused".equals(state)) {
            showFocus(ctx, "running", title, System.currentTimeMillis() + remain * 1000, remain, total);
        }
    }

    /** 系统闹钟到点：闹钟铃声+震动，可选全屏提醒，带完成/延后/打卡动作 */
    public static void showAlarmFallback(Context ctx, int id, String body, String open) {
        ensureChannels(ctx);
        boolean habit = open != null && open.startsWith("open:h:");
        boolean count = open != null && open.startsWith("open:c:");
        String itemId = (open != null && open.length() > 7) ? open.substring(7) : "";
        String head = (body == null || body.isEmpty()) ? "日序手记提醒" : body;
        Notification.Builder b = new Notification.Builder(ctx, CH_ALARM2)
                .setSmallIcon(smallIcon(ctx))
                .setLargeIcon(largeIcon(ctx))
                .setContentTitle(head)
                .setContentText(count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面")
                .setStyle(new Notification.BigTextStyle()
                        .bigText(count ? "倒数日到了 · 点开看详情" : "到时间了 · 点开进任务界面，按钮直接处理")
                        .setBigContentTitle(head)
                        .setSummaryText(count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒"))
                .setContentIntent(openIntent(ctx, id, open))
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setSubText(count ? "倒数日" : habit ? "习惯提醒" : "闹钟提醒")
                .setColor(colorOf(habit, count))
                .setOngoing(false)
                .setTimeoutAfter(30 * 60 * 1000L)
                .setAutoCancel(true);
        if (prefs(ctx).getBoolean("alarmFull", true)) {
            b.setFullScreenIntent(openIntent(ctx, id + 50000, open), true);
        }
        if (!itemId.isEmpty() && !count) {
            if (habit) {
                b.addAction(action(ctx, id * 10 + 1, "✓ 打卡", "habitdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 1 小时", "habitsnooze60:" + itemId + "|" + body, id));
                b.addAction(action(ctx, id * 10 + 3, "✕ 关闭", "notifclose", id));
            } else {
                b.addAction(action(ctx, id * 10 + 1, "✓ 完成", "taskdone:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 2, "延后 10 分钟", "tasksnooze:" + itemId, id));
                b.addAction(action(ctx, id * 10 + 3, "删除任务", "taskdelete:" + itemId, id));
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
            SharedPreferences p = prefs(ctx);
            String state = p.getString("focusState", "");
            long endAt = p.getLong("focusEndAt", 0);
            if ("running".equals(state) && endAt > System.currentTimeMillis()) {
                showFocus(ctx, "running", p.getString("focusTitle", "自由专注"),
                        endAt, Math.max(0, (endAt - System.currentTimeMillis()) / 1000),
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
