package app.rixu.plan.exp;

import android.app.PendingIntent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * 快捷设置磁贴「记一笔」（4.7.6）：下拉通知栏点磁贴直达记便签页。
 * 用户需在快捷设置编辑里手动添加，或页面经 rixu.tile 桥请求系统弹窗添加
 * （Android 13+ requestAddTileService，是否添加由用户在系统弹窗决定）。
 */
public class QuickNoteTile extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("记一笔");
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle("日序手记便签");
        tile.setIcon(Icon.createWithResource(this, Notifier.smallIcon(this)));
        tile.setState(Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(this, 5201,
                        Notifier.pageIntent(this, "notes", "", "new"),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(Notifier.pageIntent(this, "notes", "", "new"));
            }
        } catch (Exception ignored) {}
    }
}
