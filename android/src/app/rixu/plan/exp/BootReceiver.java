package app.rixu.plan.exp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 应用更新 / 精确闹钟权限变更 / 改时间改日期后恢复闹钟、常驻通知与小组件。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 解锁触发的恢复限流 1 小时，避免频繁解锁反复登记
        if (intent != null && Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
            android.content.SharedPreferences p = AlarmScheduler.prefs(context);
            long last = p.getLong("lastUserPresentResched", 0);
            if (System.currentTimeMillis() - last < 3600_000) return;
            p.edit().putLong("lastUserPresentResched", System.currentTimeMillis()).apply();
        }
        Notifier.ensureChannels(context);
        AlarmScheduler.rescheduleAll(context);
        CountWidget.refreshAll(context);
        NotesWidget.refreshAll(context);
        Notifier.restorePersistent(context);
        // 后台守护：仅用户已开启时尝试恢复。Android 14+ 后台启动 FGS 受限，
        // 失败静默（KeepAliveService.start 返回 false），退化为闹钟+常驻通知，
        // 不假装保活；ColorOS 强杀后仍可能延迟到下次打开/解锁。
        if (KeepAliveService.enabledPref(context)
                && !Intent.ACTION_USER_PRESENT.equals(intent == null ? "" : intent.getAction())) {
            KeepAliveService.start(context);
        }
    }
}
