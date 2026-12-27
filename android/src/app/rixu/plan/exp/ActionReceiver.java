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
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null || cmd.isEmpty()) return;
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
        p.edit().putString("pending", old == null || old.isEmpty() ? cmd : old + "\n" + cmd).apply();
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
