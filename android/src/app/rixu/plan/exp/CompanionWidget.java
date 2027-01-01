package app.rixu.plan.exp;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 人形挂件桌面小组件（5.1.9，yun「都做一下，这是基础的。用户可以自选」）：
 * 形象按设定图自选（内置四表情或用户自选图片，不搬帖子原图）、名字默认空
 * 用户自取、点击动作自选；与悬浮/应用内挂件同配置（rixu.companion 桥写入）。
 * 显示名字（空则不显示）+ 今日剩余件数（todayPayload 缓存，应用不开也能显）。
 */
public class CompanionWidget extends AppWidgetProvider {

    static JSONObject cfg(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
        try { return new JSONObject(p.getString("companion519", "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    /** 保存页面下发的挂件配置；自选图 dataURL 落盘，返回状态 JSON。 */
    static String saveCfg(Context ctx, String payload) {
        try {
            JSONObject o = new JSONObject(payload == null || payload.isEmpty() ? "{}" : payload);
            String custom = o.optString("custom", "");
            File img = new File(ctx.getFilesDir(), "companion_custom.png");
            if (custom.startsWith("data:image")) {
                boolean written = false;
                int comma = custom.indexOf(',');
                if (comma > 0) {
                    try {
                        byte[] bytes = Base64.decode(custom.substring(comma + 1), Base64.DEFAULT);
                        if (bytes.length > 0 && bytes.length < 3_000_000) {
                            try (FileOutputStream out = new FileOutputStream(img)) { out.write(bytes); }
                            written = true;
                        }
                    } catch (Exception ignored) {}
                }
                // 5.2.5: 自选图写入失败绝不留旧图，否则旧自选图永远盖住新选姿态
                if (!written && img.exists()) img.delete();
            } else if (img.exists()) {
                img.delete();
            }
            o.remove("custom"); // 配置里不存大图，只存文件
            o.put("hasCustom", img.exists());
            ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE)
                    .edit().putString("companion519", o.toString()).apply();
            refreshAll(ctx);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            r.put("permission", FloatingShortcutService.canDraw(ctx));
            boolean floating = o.optBoolean("floating", false);
            if (floating) r.put("started", FloatingShortcutService.start(ctx));
            else { FloatingShortcutService.stop(ctx); r.put("started", false); }
            r.put("running", FloatingShortcutService.running);
            return r.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 挂件形象图：自选图优先，否则内置表情（assets/younuo，采样解码防 OOM）。 */
    static Bitmap bitmap(Context ctx, int maxPx) {
        try {
            JSONObject c = cfg(ctx);
            File img = new File(ctx.getFilesDir(), "companion_custom.png");
            if (c.optBoolean("hasCustom", false) && img.exists()) {
                Bitmap b = decodeSampled(img.getAbsolutePath(), null, ctx, maxPx);
                if (b != null) return b;
            }
            String style = "pixel".equals(c.optString("style", "chibi")) ? "pixel" : "chibi";
            String pose = c.optString("pose", "happy");
            // 5.2.5: 按风格校验组合。旧版只验姿态名，chibi-idle / pixel-angry
            // 这类不存在的资产会落到旧 younuo 图，看起来像切换没生效。
            boolean okPose = "pixel".equals(style)
                    ? pose.matches("idle|happy|sleep|surprised|work|read|drink|cheer")
                    : pose.matches("confused|happy|sleep|angry|surprised|sad|work|read|drink|cheer|encourage");
            if (!okPose) pose = "pixel".equals(style) ? "idle" : "happy";
            Bitmap b = decodeSampled(null, "pendant/" + style + "-" + pose + ".webp", ctx, maxPx);
            if (b != null) return b;
            String mood = c.optString("img", "calm");
            if (!mood.matches("calm|happy|clear|tired")) mood = "calm";
            return decodeSampled(null, "younuo/younuo-" + mood + ".png", ctx, maxPx);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeSampled(String path, String asset, Context ctx, int maxPx) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            if (path != null) BitmapFactory.decodeFile(path, bounds);
            else try (InputStream in = ctx.getAssets().open(asset)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxPx
                    && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            if (path != null) return BitmapFactory.decodeFile(path, opts);
            try (InputStream in = ctx.getAssets().open(asset)) {
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** 点击动作 → 页面/动作（与 JS COMP519_ACT 对齐）。 */
    static Intent actionIntent(Context ctx) {
        return actionIntent(ctx, cfg(ctx).optString("action", "today"));
    }

    static Intent actionIntent(Context ctx, String action) {
        switch (action) {
            case "list": return Notifier.pageIntent(ctx, "list", "", "");
            case "note": return Notifier.pageIntent(ctx, "notes", "", "text");
            case "record": return Notifier.pageIntent(ctx, "notes", "", "voice");
            case "photo": return Notifier.pageIntent(ctx, "notes", "", "photo");
            case "focus": return Notifier.pageIntent(ctx, "focus", "", "");
            default: return Notifier.pageIntent(ctx, "today", "", "");
        }
    }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) updateOne(ctx, mgr, id);
    }

    public static void refreshAll(Context ctx) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, CompanionWidget.class));
            for (int id : ids) updateOne(ctx, mgr, id);
        } catch (Exception ignored) {}
    }

    private static int idOf(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
    }

    private static void updateOne(Context ctx, AppWidgetManager mgr, int id) {
        int layout = ctx.getResources().getIdentifier(
                "widget_companion", "layout", ctx.getPackageName());
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
        Bitmap bmp = bitmap(ctx, 512);
        if (bmp != null) rv.setImageViewBitmap(idOf(ctx, "cImg"), bmp);
        String name = cfg(ctx).optString("name", "").trim();
        rv.setViewVisibility(idOf(ctx, "cName"), name.isEmpty() ? View.GONE : View.VISIBLE);
        rv.setTextViewText(idOf(ctx, "cName"), name);
        // 今日剩余（todayPayload 缓存；读不到就只显形象，不编造数字）
        String sub = "";
        try {
            SharedPreferences p = ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
            JSONObject today = new JSONObject(p.getString("todayPayload", "{}"));
            int total = today.optInt("total", -1), done = today.optInt("done", 0);
            if (total >= 0) sub = total - done > 0 ? "今日还剩 " + (total - done) + " 件" : "今日已完成";
        } catch (Exception ignored) {}
        rv.setViewVisibility(idOf(ctx, "cSub"), sub.isEmpty() ? View.GONE : View.VISIBLE);
        rv.setTextViewText(idOf(ctx, "cSub"), sub);
        PendingIntent pi = PendingIntent.getActivity(ctx, 5190, actionIntent(ctx),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(idOf(ctx, "cRoot"), pi);
        mgr.updateAppWidget(id, rv);
    }
}
