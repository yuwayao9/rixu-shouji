package app.rixu.plan.exp;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.graphics.Bitmap;

/**
 * 悬浮快捷入口（4.7.6 侧边栏尽力方案）：
 * ColorOS 智能侧边栏无公开第三方 API，应用无法把自己塞进侧边栏，
 * 只能引导用户在系统设置里手动添加（见 rixu.sidebar 桥返回值）。
 * 本服务提供替代：可拖动的人形挂件（形象/名字/大小/动作与桌面、应用内同配置），点按执行自选动作，长按关闭。
 * 需用户授予「显示在其他应用上层」权限（SYSTEM_ALERT_WINDOW），
 * 未授权时 start 返回 false，由页面引导去设置，不假装已开启。
 */
public class FloatingShortcutService extends Service {
    public static final String ACT_STOP = "app.rixu.plan.exp.FLOATING_STOP";
    public static volatile boolean running = false;

    private WindowManager wm;
    private LinearLayout bubble;
    private WindowManager.LayoutParams params;
    private LinearLayout menu;
    private boolean expanded = false;

    public static boolean canDraw(Context ctx) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
    }

    public static boolean start(Context ctx) {
        if (!canDraw(ctx)) return false;
        try {
            ctx.startService(new Intent(ctx, FloatingShortcutService.class));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, FloatingShortcutService.class);
            i.setAction(ACT_STOP);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACT_STOP.equals(intent.getAction())) {
            removeBubble();
            stopSelf();
            return START_NOT_STICKY;
        }
        // 配置变更（形象/大小/名字）时重建，保证三处同步
        if (bubble != null) removeBubble();
        showBubble();
        return START_STICKY;
    }

    private void showBubble() {
        if (!canDraw(this)) { stopSelf(); return; }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) { stopSelf(); return; }
        float density = getResources().getDisplayMetrics().density;
        org.json.JSONObject cfg = CompanionWidget.cfg(this);
        int sizeDp = Math.min(120, Math.max(52, cfg.optInt("size", 72)));
        int size = (int) (sizeDp * density);
        bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setGravity(Gravity.CENTER);
        // 链子 + 星坠
        TextView star = new TextView(this);
        star.setText("★");
        star.setTextColor(0xFFC9A86A);
        star.setTextSize(13);
        star.setGravity(Gravity.CENTER);
        bubble.addView(star);
        // 透明亚克力框
        LinearLayout acrylic = new LinearLayout(this);
        acrylic.setGravity(Gravity.CENTER);
        GradientDrawable frame = new GradientDrawable();
        frame.setShape(GradientDrawable.RECTANGLE);
        frame.setCornerRadius(20 * density);
        frame.setColor(0x59FFFFFF);
        frame.setStroke((int) (1.5f * density), 0xD9FFFFFF);
        acrylic.setBackground(frame);
        int pad = (int) (4 * density);
        acrylic.setPadding(pad, pad, pad, pad);
        ImageView iv = new ImageView(this);
        Bitmap bmp = CompanionWidget.bitmap(this, 512);
        if (bmp != null) iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        acrylic.addView(iv, new LinearLayout.LayoutParams(size, (int) (size * 1.18f)));
        bubble.addView(acrylic);
        String name = cfg.optString("name", "").trim();
        if (!name.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(name);
            tv.setTextColor(0xFF33302A);
            tv.setTextSize(11);
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(1);
            GradientDrawable pill = new GradientDrawable();
            pill.setShape(GradientDrawable.RECTANGLE);
            pill.setCornerRadius(999f);
            pill.setColor(0xEBFFFFFF);
            pill.setStroke((int) density, 0xFFD8D0C2);
            tv.setBackground(pill);
            tv.setPadding((int) (9 * density), (int) (2 * density),
                    (int) (9 * density), (int) (2 * density));
            bubble.addView(tv);
        }
        // 点按展开的快捷菜单（默认收起）
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setVisibility(View.GONE);
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setShape(GradientDrawable.RECTANGLE);
        menuBg.setCornerRadius(16 * density);
        menuBg.setColor(0xF5FFFFFF);
        menuBg.setStroke((int) density, 0xFFD8D0C2);
        menu.setBackground(menuBg);
        menu.setPadding(pad * 2, pad * 2, pad * 2, pad * 2);
        String[][] acts = {{"today", "今日"}, {"note", "记便签"}, {"record", "录音"},
                {"photo", "拍照"}, {"focus", "专注"}};
        for (String[] a : acts) {
            TextView btn = new TextView(this);
            btn.setText(a[1]);
            btn.setTextColor(0xFF33302A);
            btn.setTextSize(13);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding((int) (12 * density), (int) (7 * density),
                    (int) (12 * density), (int) (7 * density));
            final String act = a[0];
            btn.setOnClickListener(v -> {
                try { startActivity(CompanionWidget.actionIntent(
                        FloatingShortcutService.this, act)); } catch (Exception ignored) {}
                expanded = false;
                if (menu != null) menu.setVisibility(View.GONE);
                placeEdge();
            });
            menu.addView(btn);
        }
        bubble.addView(menu);
        bubble.setElevation(8 * density);
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        params = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        placeEdge();
        bubble.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private long downAt;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = params.x; startY = params.y;
                        touchX = e.getRawX(); touchY = e.getRawY();
                        downAt = System.currentTimeMillis();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - touchX);
                        int dy = (int) (e.getRawY() - touchY);
                        if (Math.abs(dx) > 12 || Math.abs(dy) > 12) moved = true;
                        if (moved && wm != null && bubble != null) {
                            int sw = getResources().getDisplayMetrics().widthPixels;
                            int sh = getResources().getDisplayMetrics().heightPixels;
                            float d = getResources().getDisplayMetrics().density;
                            params.x = Math.max((int) (-40 * d),
                                    Math.min(sw - (int) (40 * d), startX + dx));
                            params.y = Math.max((int) (-10 * d),
                                    Math.min(sh - (int) (170 * d), startY + dy));
                            try { wm.updateViewLayout(bubble, params); } catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        long dt = System.currentTimeMillis() - downAt;
                        if (!moved && dt >= 600) {
                            // 长按关闭悬浮入口，并经 pending 通知页面同步开关
                            android.content.SharedPreferences p =
                                    getSharedPreferences("rixu_native", MODE_PRIVATE);
                            String old = p.getString("pending", "");
                            p.edit().putString("pending",
                                    old == null || old.isEmpty() ? "floatingoff" : old + "\nfloatingoff")
                                    .apply();
                            removeBubble();
                            stopSelf();
                        } else if (moved) {
                            snapEdge();
                        } else {
                            expanded = !expanded;
                            if (menu != null) menu.setVisibility(
                                    expanded ? View.VISIBLE : View.GONE);
                            if (expanded) { // 展开时整只进屏，菜单不被边缘切掉
                                int sw = getResources().getDisplayMetrics().widthPixels;
                                float d = getResources().getDisplayMetrics().density;
                                params.x = Math.max((int) (6 * d),
                                        Math.min(sw - (int) (110 * d), params.x));
                                try { wm.updateViewLayout(bubble, params); }
                                catch (Exception ignored) {}
                            } else placeEdge();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(bubble, params);
            running = true;
        } catch (Exception e) {
            bubble = null;
            running = false;
            stopSelf();
        }
    }

    /** 按配置 edge/pos 边缘悬挂半探头，避开顶部按钮带与底部导航区。 */
    private void placeEdge() {
        if (params == null) return;
        float d = getResources().getDisplayMetrics().density;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        org.json.JSONObject cfg = CompanionWidget.cfg(this);
        int sizeDp = Math.min(120, Math.max(52, cfg.optInt("size", 72)));
        int w = (int) ((sizeDp + 10) * d);
        double pos = Math.min(1, Math.max(0, cfg.optDouble("pos", 0.42)));
        String edge = cfg.optString("edge", "right");
        int topMin = (int) (84 * d), botMax = Math.max(topMin, sh - (int) (210 * d));
        if ("top".equals(edge)) {
            params.x = (int) (12 * d + pos * Math.max(0, sw - w - 24 * d));
            params.y = (int) (-14 * d);
        } else {
            params.y = (int) (topMin + pos * (botMax - topMin));
            params.x = "left".equals(edge) ? (int) (-w * 0.26f) : (int) (sw - w * 0.74f);
        }
        if (wm != null && bubble != null && bubble.isAttachedToWindow()) {
            try { wm.updateViewLayout(bubble, params); } catch (Exception ignored) {}
        }
    }

    /** 拖动松手吸附最近边缘并持久化 edge/pos。 */
    private void snapEdge() {
        if (params == null) return;
        float d = getResources().getDisplayMetrics().density;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int cx = params.x + (int) (40 * d);
        String edge = params.y < 110 * d && params.y <= cx && params.y <= sw - cx
                ? "top" : (cx < sw / 2 ? "left" : "right");
        int topMin = (int) (84 * d), botMax = Math.max(topMin, sh - (int) (210 * d));
        double pos = "top".equals(edge)
                ? Math.min(1, Math.max(0, (params.x - 12 * d) / Math.max(1, sw - 110 * d)))
                : Math.min(1, Math.max(0, (params.y - topMin) / (double) Math.max(1, botMax - topMin)));
        try {
            android.content.SharedPreferences p =
                    getSharedPreferences("rixu_native", MODE_PRIVATE);
            org.json.JSONObject cfg = new org.json.JSONObject(
                    p.getString("companion519", "{}"));
            cfg.put("edge", edge);
            cfg.put("pos", pos);
            p.edit().putString("companion519", cfg.toString()).apply();
        } catch (Exception ignored) {}
        expanded = false;
        if (menu != null) menu.setVisibility(View.GONE);
        placeEdge();
    }

    private void removeBubble() {
        running = false;
        if (wm != null && bubble != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) {}
        }
        bubble = null;
    }

    @Override
    public void onDestroy() {
        removeBubble();
        super.onDestroy();
    }
}
