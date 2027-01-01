package app.rixu.plan.exp;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 通知按钮动作：写入 pending；进程存活时立即让页面执行（暂停/停止当场生效），
 *  进程已死则下次打开 nativePull 执行。番茄按钮先乐观刷新通知。 */
public class ActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 4.5.1：通知按钮广播全程兜底，异常不许拖垮进程（表现为点通知闪退）
        try { onReceiveInner(context, intent); } catch (Exception ignored) {}
    }

    private void onReceiveInner(Context context, Intent intent) {
        /* 5.0.1 常驻一句话加任务（RemoteInput 广播）：只写 pending，不拉界面 */
        try {
            android.os.Bundle results =
                    android.app.RemoteInput.getResultsFromIntent(intent);
            if (results != null) {
                CharSequence text = results.getCharSequence("rixu_add_text");
                if (text != null && !text.toString().trim().isEmpty()) {
                    android.content.SharedPreferences p1 = context.getSharedPreferences(
                            "rixu_native", Context.MODE_PRIVATE);
                    String old1 = p1.getString("pending", "");
                    String add = "addtask:" + text.toString().trim();
                    p1.edit().putString("pending",
                            old1 == null || old1.isEmpty() ? add : old1 + "\n" + add).apply();
                    if (MainActivity.instance != null) MainActivity.instance.applyPendingNow();
                    return;
                }
            }
        } catch (Exception ignored) {}
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null || cmd.isEmpty()) return;
        /* 5.2.6 闹钟关铃/延后：广播直达，不写 pending、不拉界面 */
        if (cmd.equals("alarmstop")) {
            AlarmService.dismiss(context, intent.getIntExtra("slot", 0));
            return;
        }
        if (cmd.equals("alarmsnooze")) {
            AlarmService.snooze(context, intent.getIntExtra("slot", 0),
                    intent.getStringExtra("open"), intent.getStringExtra("title"));
            return;
        }
        // 习惯延后 1 小时：原生直接登记一小时后再提醒，不进页面、不写 pending
        if (cmd.startsWith("habitsnooze60:")) {
            String rest = cmd.substring(14);
            String hid = rest, htitle = "习惯提醒";
            int bar = rest.indexOf('|');
            if (bar >= 0) { hid = rest.substring(0, bar); htitle = rest.substring(bar + 1); }
            int slot = 500 + (Math.abs(hid.hashCode()) % 300);
            AlarmScheduler.schedule(context, slot, System.currentTimeMillis() + 3600000L,
                    "open:h:" + hid, htitle);
            AlarmService.stopRinging(context);
            int nid0 = intent.getIntExtra("nid", 0);
            if (nid0 != 0) {
                NotificationManager nm0 = (NotificationManager)
                        context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm0 != null) nm0.cancel(nid0);
            }
            return;
        }
        // 4.7.6 关闭今日常驻：先把缓存 payload 置 off 防开机恢复复活，再走通用 pending 通知页面
        if (cmd.equals("pinnedoff")) {
            try {
                android.content.SharedPreferences p0 =
                        context.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
                org.json.JSONObject o = new org.json.JSONObject(p0.getString("pinnedPayload", "{}"));
                o.put("on", false);
                p0.edit().putString("pinnedPayload", o.toString()).apply();
            } catch (Exception ignored) {}
        }
        if (cmd.equals("todayoff")) {
            try {
                android.content.SharedPreferences p0 =
                        context.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
                org.json.JSONObject o = new org.json.JSONObject(p0.getString("todayPayload", "{}"));
                o.put("on", false);
                p0.edit().putString("todayPayload", o.toString()).apply();
            } catch (Exception ignored) {}
        }
        // 4.7.6 关闭后台守护：停服务（服务内清 keepAlive 偏好），pending 通知页面同步开关
        if (cmd.equals("keepaliveoff")) {
            KeepAliveService.stop(context);
        }
        int nid = intent.getIntExtra("nid", 0);
        // 关闭固定通知：只清通知+停响铃，不写 pending、不动任务
        if (cmd.equals("notifclose")) {
            AlarmService.stopRinging(context);
            if (nid != 0) {
                NotificationManager nmc = (NotificationManager)
                        context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nmc != null) nmc.cancel(nid);
            }
            return;
        }
        android.content.SharedPreferences p =
                context.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
        String old = p.getString("pending", "");
        String stamped = cmd.startsWith("focus:") ? cmd + "@" + System.currentTimeMillis() : cmd;
        p.edit().putString("pending", old == null || old.isEmpty() ? stamped : old + "\n" + stamped).apply();
        // 完成/打卡/延后同时停掉正在响的闹钟
        if (cmd.startsWith("taskdone:") || cmd.startsWith("habitdone:") || cmd.startsWith("tasksnooze:") || cmd.startsWith("tasksnooze60:") || cmd.startsWith("taskdelete:")) {
            AlarmService.stopRinging(context);
        }
        if (intent.getBooleanExtra("widget", false) && cmd.startsWith("taskdone:")) {
            CountWidget.optimisticDone(context, cmd.substring(9));
        }
        if (cmd.startsWith("focus:")) {
            Notifier.focusActionOptimistic(context, cmd);
        } else if (nid != 0) {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(nid);
        }
        if (MainActivity.instance != null) MainActivity.instance.applyPendingNow();
    }
}
