package app.rixu.plan.exp;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/**
 * 便签桌面小组件（4.7.6）：
 * - 4x2 置顶便签 + 记一笔/录音/拍照/编辑按钮；2x2 单条；4x4 便签墙（最多 6 条）。
 *   三个 provider（本类 4x2、NotesWidgetSmall 2x2、NotesWidgetBig 4x4）共用渲染，
 *   均 resizeMode=horizontal|vertical，拉伸时按尺寸切换布局（API31+ SizeF 映射）。
 * - 数据由页面 rixu.noteswidget 桥写入 SharedPreferences「notesWidget」JSON：
 *   {count, pinned:{id,title,summary,type,time}, notes:[{id,title,summary,type,time}]}
 *   （标题/摘要/类型/条数；小组件只读缓存，应用不开也能显示上次同步内容）。
 * - 点击深链进 MainActivity：intent extra page=notes/record/photo/edit
 *   （记一笔 page=notes+pageAction=new；编辑/点条目带 noteId），
 *   MainActivity 转发给 WebView JS，不 reload 页面。
 */
public class NotesWidget extends AppWidgetProvider {
    static final int MODE_STANDARD = 0, MODE_SMALL = 1, MODE_BIG = 2;
    private final int mode;

    public NotesWidget() { this(MODE_STANDARD); }
    protected NotesWidget(int mode) { this.mode = mode; }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) updateOne(ctx, mgr, id, mode);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager mgr, int id, Bundle options) {
        updateOne(ctx, mgr, id, mode);
    }

    public static void refreshAll(Context ctx) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            Class<?>[] providers = {NotesWidget.class, NotesWidgetSmall.class, NotesWidgetBig.class};
            int[] modes = {MODE_STANDARD, MODE_SMALL, MODE_BIG};
            for (int i = 0; i < providers.length; i++) {
                int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, providers[i]));
                for (int id : ids) updateOne(ctx, mgr, id, modes[i]);
            }
        } catch (Exception ignored) {}
    }

    private static int idOf(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
    }

    private static PendingIntent pagePi(Context ctx, int req, String page, String noteId, String act) {
        return PendingIntent.getActivity(ctx, req, Notifier.pageIntent(ctx, page, noteId, act),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static JSONObject payload(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
        try { return new JSONObject(p.getString("notesWidget", "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    private static JSONObject pinnedOf(JSONObject o) {
        JSONObject pin = o.optJSONObject("pinned");
        if (pin != null) return pin;
        JSONArray notes = o.optJSONArray("notes");
        if (notes != null && notes.length() > 0) return notes.optJSONObject(0);
        return null;
    }

    private static String typeLabel(String type) {
        if (type == null) return "";
        switch (type) {
            case "record": case "audio": case "voice": return "录音";
            case "photo": case "image": case "pic": return "拍照";
            case "text": case "note": return "文字";
            default: return type;
        }
    }

    private static void bindButtons(Context ctx, RemoteViews rv, String noteId) {
        rv.setOnClickPendingIntent(idOf(ctx, "nBtnNew"), pagePi(ctx, 5101, "notes", "", "new"));
        rv.setOnClickPendingIntent(idOf(ctx, "nBtnRecord"), pagePi(ctx, 5102, "record", "", ""));
        rv.setOnClickPendingIntent(idOf(ctx, "nBtnPhoto"), pagePi(ctx, 5103, "photo", "", ""));
        rv.setOnClickPendingIntent(idOf(ctx, "nBtnEdit"), pagePi(ctx, 5104, "edit", noteId, ""));
    }

    private static RemoteViews buildStandard(Context ctx, JSONObject o) {
        int layout = ctx.getResources().getIdentifier("widget_notes", "layout", ctx.getPackageName());
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
        JSONObject pin = pinnedOf(o);
        int count = o.optInt("count", o.optJSONArray("notes") == null ? 0 : o.optJSONArray("notes").length());
        rv.setTextViewText(idOf(ctx, "nHead"), "便签" + (count > 0 ? " · " + count + " 条" : ""));
        String noteId = pin == null ? "" : pin.optString("id", "");
        if (pin == null) {
            rv.setTextViewText(idOf(ctx, "nTitle"), "还没有便签");
            rv.setTextViewText(idOf(ctx, "nSummary"), "点「记一笔」写第一条");
        } else {
            String type = typeLabel(pin.optString("type", ""));
            String time = pin.optString("time", "");
            rv.setTextViewText(idOf(ctx, "nTitle"), pin.optString("title", "无标题便签"));
            String sub = pin.optString("summary", "");
            String meta = (type.isEmpty() ? "" : type) + (time.isEmpty() ? "" : (type.isEmpty() ? time : " · " + time));
            rv.setTextViewText(idOf(ctx, "nSummary"),
                    sub.isEmpty() ? meta : (meta.isEmpty() ? sub : sub + "\n" + meta));
        }
        rv.setOnClickPendingIntent(idOf(ctx, "nBody"), pagePi(ctx, 5100, "notes", noteId, ""));
        rv.setOnClickPendingIntent(idOf(ctx, "nHead"), pagePi(ctx, 5105, "notes", "", ""));
        bindButtons(ctx, rv, noteId);
        return rv;
    }

    private static RemoteViews buildSmall(Context ctx, JSONObject o) {
        int layout = ctx.getResources().getIdentifier("widget_notes_small", "layout", ctx.getPackageName());
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
        JSONObject pin = pinnedOf(o);
        String noteId = pin == null ? "" : pin.optString("id", "");
        if (pin == null) {
            rv.setTextViewText(idOf(ctx, "nTitle"), "便签");
            rv.setTextViewText(idOf(ctx, "nSummary"), "点「记一笔」写第一条");
        } else {
            rv.setTextViewText(idOf(ctx, "nTitle"), pin.optString("title", "无标题便签"));
            rv.setTextViewText(idOf(ctx, "nSummary"), pin.optString("summary", ""));
        }
        rv.setOnClickPendingIntent(idOf(ctx, "nBody"), pagePi(ctx, 5110, "notes", noteId, ""));
        rv.setOnClickPendingIntent(idOf(ctx, "nBtnNew"), pagePi(ctx, 5111, "notes", "", "new"));
        return rv;
    }

    private static RemoteViews buildBig(Context ctx, JSONObject o) {
        int layout = ctx.getResources().getIdentifier("widget_notes_big", "layout", ctx.getPackageName());
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
        JSONArray notes = o.optJSONArray("notes");
        int count = o.optInt("count", notes == null ? 0 : notes.length());
        rv.setTextViewText(idOf(ctx, "nHead"), "便签墙" + (count > 0 ? " · " + count + " 条" : ""));
        rv.setOnClickPendingIntent(idOf(ctx, "nHead"), pagePi(ctx, 5120, "notes", "", ""));
        int n = notes == null ? 0 : Math.min(6, notes.length());
        String firstId = "";
        for (int i = 0; i < 6; i++) {
            int rowId = idOf(ctx, "nRow" + i);
            if (i >= n) { rv.setViewVisibility(rowId, View.GONE); continue; }
            JSONObject t = notes.optJSONObject(i);
            if (t == null) { rv.setViewVisibility(rowId, View.GONE); continue; }
            rv.setViewVisibility(rowId, View.VISIBLE);
            String nid = t.optString("id", "");
            if (firstId.isEmpty()) firstId = nid;
            rv.setTextViewText(idOf(ctx, "nNoteTitle" + i), t.optString("title", "无标题便签"));
            String type = typeLabel(t.optString("type", ""));
            String time = t.optString("time", "");
            String summary = t.optString("summary", "");
            String meta = (type.isEmpty() ? "" : type) + (time.isEmpty() ? "" : (type.isEmpty() ? time : " · " + time));
            rv.setTextViewText(idOf(ctx, "nNoteSub" + i),
                    summary.isEmpty() ? meta : (meta.isEmpty() ? summary : meta + " · " + summary));
            rv.setOnClickPendingIntent(rowId, pagePi(ctx, 5130 + i, "edit", nid, ""));
        }
        rv.setViewVisibility(idOf(ctx, "nEmpty"), n == 0 ? View.VISIBLE : View.GONE);
        bindButtons(ctx, rv, firstId);
        return rv;
    }

    private static void updateOne(Context ctx, AppWidgetManager mgr, int id, int mode) {
        JSONObject o = payload(ctx);
        if (Build.VERSION.SDK_INT >= 31) {
            // 拉伸自适应：小=2x2 单条，中=4x2 置顶+按钮，大=4x4 便签墙
            Map<SizeF, RemoteViews> map = new HashMap<>();
            map.put(new SizeF(110, 110), buildSmall(ctx, o));
            map.put(new SizeF(250, 110), buildStandard(ctx, o));
            map.put(new SizeF(250, 250), buildBig(ctx, o));
            mgr.updateAppWidget(id, new RemoteViews(map));
        } else {
            Bundle opt = mgr.getAppWidgetOptions(id);
            int h = opt == null ? 0 : opt.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            int w = opt == null ? 0 : opt.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            RemoteViews rv = h >= 250 ? buildBig(ctx, o)
                    : (w < 200 && mode == MODE_SMALL) ? buildSmall(ctx, o) : buildStandard(ctx, o);
            mgr.updateAppWidget(id, rv);
        }
    }
}
