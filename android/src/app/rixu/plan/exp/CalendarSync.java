package app.rixu.plan.exp;

import android.Manifest;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.ContentProviderOperation;
import java.util.ArrayList;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.provider.CalendarContract;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.TimeZone;
import java.util.HashSet;
import java.util.Set;

/**
 * 系统日历同步（3.6.2，可选权限）：
 * - 在系统日历里建专用本地日历「日序手记」，任务/倒计时全量同步进去，
 *   带系统提醒（与应用闹钟双保险，系统日历通知也会响）。
 * - 全量替换：每次同步先删带 rixu-sync: 标记的旧事件再写入，幂等不重复。
 * - 读取：未来 60 天其他日历事件（排除日序手记专用日历），供应用内查看/转任务。
 * - 权限可选：没授权时所有方法返回状态，不崩、不强求。
 */
public final class CalendarSync {
    private static final String CAL_NAME = "日序手记";
    private static final String MARK = "rixu-sync:";

    private CalendarSync() {}

    public static boolean hasPerm(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                && ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    private static Uri asSyncAdapter(Uri uri) {
        return uri.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, CAL_NAME)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                .build();
    }

    private static long findCalendar(Context ctx) {
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID},
                CalendarContract.Calendars.NAME + "=? AND " + CalendarContract.Calendars.ACCOUNT_TYPE + "=?",
                new String[]{CAL_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL}, null)) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {}
        return -1;
    }

    private static long ensureCalendar(Context ctx) {
        long id = findCalendar(ctx);
        if (id > 0) return id;
        try {
            ContentValues v = new ContentValues();
            v.put(CalendarContract.Calendars.ACCOUNT_NAME, CAL_NAME);
            v.put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL);
            v.put(CalendarContract.Calendars.NAME, CAL_NAME);
            v.put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CAL_NAME);
            v.put(CalendarContract.Calendars.CALENDAR_COLOR, Color.parseColor("#0E7C7B"));
            v.put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER);
            v.put(CalendarContract.Calendars.OWNER_ACCOUNT, CAL_NAME);
            v.put(CalendarContract.Calendars.VISIBLE, 1);
            v.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
            v.put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().getID());
            Uri uri = ctx.getContentResolver().insert(asSyncAdapter(CalendarContract.Calendars.CONTENT_URI), v);
            if (uri != null) { lastError = ""; return ContentUris.parseId(uri); }
            lastError = "专用日历创建返回空";
        } catch (Exception e) { lastError = "专用日历创建失败：" + e; }
        // 兜底：本地日历建不了（部分 ColorOS 限制）时，用第一个可写可见日历，
        // 事件带 rixu-sync: 标记区分，不冒充专用日历
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID},
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=? AND "
                        + CalendarContract.Calendars.VISIBLE + "=1",
                new String[]{String.valueOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)},
                CalendarContract.Calendars._ID + " ASC")) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception e) { lastError += "；无可写日历：" + e; }
        return -1;
    }

    public static String lastError = "";

    public static String status(Context ctx) {
        try {
            JSONObject o = new JSONObject();
            boolean perm = hasPerm(ctx);
            o.put("perm", perm);
            long calId = perm ? ensureCalendar(ctx) : -1;
            o.put("calendar", calId > 0);
            o.put("calId", calId);
            o.put("error", lastError);
            if (calId > 0) {
                // 专用日历必须可见，否则系统日历应用里看不到（ColorOS 本地日历常被隐藏）
                try {
                    ContentValues v = new ContentValues();
                    v.put(CalendarContract.Calendars.VISIBLE, 1);
                    v.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
                    ctx.getContentResolver().update(
                            ContentUris.withAppendedId(asSyncAdapter(
                                    CalendarContract.Calendars.CONTENT_URI), calId), v, null, null);
                } catch (Exception ignored) {}
                try (Cursor c = ctx.getContentResolver().query(
                        CalendarContract.Events.CONTENT_URI,
                        new String[]{CalendarContract.Events._ID},
                        CalendarContract.Events.CALENDAR_ID + "=? AND "
                                + CalendarContract.Events.DESCRIPTION + " LIKE ?",
                        new String[]{String.valueOf(calId), MARK + "%"}, null)) {
                    o.put("ownEvents", c == null ? 0 : c.getCount());
                } catch (Exception e) { o.put("ownEvents", -1); }
            }
            return o.toString();
        } catch (Exception e) {
            try { return new JSONObject().put("perm", hasPerm(ctx))
                    .put("error", String.valueOf(e)).toString(); }
            catch (Exception e2) { return "{}"; }
        }
    }

    /** payload: JSON 数组 [{uid,title,start,end,allDay,remindMin}]，返回写入条数或 -1 */
    public static int sync(Context ctx, String payload) {
        if (!hasPerm(ctx)) return -1;
        long calId = ensureCalendar(ctx);
        if (calId <= 0) return -1;
        try {
            // 全量替换：删旧标记事件
            ctx.getContentResolver().delete(CalendarContract.Events.CONTENT_URI,
                    CalendarContract.Events.CALENDAR_ID + "=? AND " + CalendarContract.Events.DESCRIPTION + " LIKE ?",
                    new String[]{String.valueOf(calId), MARK + "%"});
            JSONArray arr = new JSONArray(payload);
            int n = 0;
            String tz = TimeZone.getDefault().getID();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null) continue;
                long start = e.optLong("start", 0);
                long end = e.optLong("end", start + 3600000);
                if (start <= 0) continue;
                boolean allDay = e.optBoolean("allDay", false);
                ContentValues v = new ContentValues();
                if (e.optLong("eventId", 0) <= 0)
                    v.put(CalendarContract.Events.CALENDAR_ID, calId);
                v.put(CalendarContract.Events.TITLE, e.optString("title", "日序手记提醒"));
                v.put(CalendarContract.Events.DESCRIPTION, MARK + e.optString("uid", String.valueOf(i)));
                v.put(CalendarContract.Events.DTSTART, start);
                v.put(CalendarContract.Events.DTEND, Math.max(end, start + 60000));
                v.put(CalendarContract.Events.EVENT_TIMEZONE, allDay ? "UTC" : tz);
                v.put(CalendarContract.Events.ALL_DAY, allDay ? 1 : 0);
                v.put(CalendarContract.Events.HAS_ALARM, 1);
                Uri uri = ctx.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, v);
                if (uri == null) continue;
                long eventId = ContentUris.parseId(uri);
                int remind = e.optInt("remindMin", 0);
                ContentValues r = new ContentValues();
                r.put(CalendarContract.Reminders.EVENT_ID, eventId);
                r.put(CalendarContract.Reminders.MINUTES, Math.max(0, remind));
                r.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                ctx.getContentResolver().insert(CalendarContract.Reminders.CONTENT_URI, r);
                n++;
            }
            return n;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 读取未来 60 天其他日历事件（排除日序手记专用日历），JSON 数组字符串 */
    public static String read(Context ctx) { return readRange(ctx, 0, 60, 100); }

    /** 导出用：过去 30 天到未来 365 天系统待办/事件（含地点备注），上限 500 */
    public static String readExport(Context ctx) { return readRange(ctx, -30, 365, 500); }

    private static String readRange(Context ctx, int fromDays, int toDays, int cap) {
        JSONArray out = new JSONArray();
        if (!hasPerm(ctx)) return out.toString();
        long now = System.currentTimeMillis() + fromDays * 86400000L;
        long until = System.currentTimeMillis() + toDays * 86400000L;
        long own = findCalendar(ctx);
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, now);
        ContentUris.appendId(b, until);
        String[] proj = {CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION};
        try (Cursor c = ctx.getContentResolver().query(b.build(), proj, null, null,
                CalendarContract.Instances.BEGIN + " ASC")) {
            if (c != null) {
                while (c.moveToNext() && out.length() < cap) {
                    if (own > 0 && c.getLong(5) == own) continue;
                    JSONObject o = new JSONObject();
                    o.put("id", c.getLong(0));
                    o.put("title", c.isNull(1) ? "" : c.getString(1));
                    o.put("start", c.getLong(2));
                    o.put("end", c.getLong(3));
                    o.put("allDay", c.getInt(4) == 1);
                    o.put("calendar", c.isNull(6) ? "" : c.getString(6));
                    o.put("location", c.isNull(7) ? "" : c.getString(7));
                    String desc = c.isNull(8) ? "" : c.getString(8);
                    o.put("notes", desc.startsWith(MARK) ? "" : desc);
                    out.put(o);
                }
            }
        } catch (Exception ignored) {}
        return out.toString();
    }

    /** 4.7.3 双向：列出全部系统日历，供用户选择要回同步的其他日历 */
    public static String calendars(Context ctx) {
        JSONArray out = new JSONArray();
        if (!hasPerm(ctx)) return out.toString();
        long own = findCalendar(ctx);
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                        CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE,
                        CalendarContract.Calendars.VISIBLE, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL},
                null, null, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC")) {
            if (c != null) while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("name", c.isNull(1) ? "" : c.getString(1));
                o.put("account", c.isNull(2) ? "" : c.getString(2));
                o.put("type", c.isNull(3) ? "" : c.getString(3));
                o.put("visible", c.getInt(4) == 1);
                o.put("writable", c.getInt(5) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR);
                o.put("own", c.getLong(0) == own);
                out.put(o);
            }
        } catch (Exception ignored) {}
        return out.toString();
    }

    /**
     * 4.7.3 双向读取：专用日历 + 用户选的其他日历，Events 表（含已删行 deleted 标记）。
     * payload: {"ids":[其他日历id...]}。系统事件无公开 lastModified 字段，
     * 返回 dirty 标记供上层结合基线签名判冲突。
     */
    public static String readSync(Context ctx, String payload) {
        JSONArray out = new JSONArray();
        if (!hasPerm(ctx)) return out.toString();
        long own = ensureCalendar(ctx);
        Set<Long> ids = new HashSet<>();
        if (own > 0) ids.add(own);
        try {
            JSONArray sel = new JSONObject(payload == null || payload.isEmpty() ? "{}" : payload)
                    .optJSONArray("ids");
            if (sel != null) for (int i = 0; i < sel.length(); i++) ids.add(sel.optLong(i));
        } catch (Exception ignored) {}
        if (ids.isEmpty()) return out.toString();
        long from = System.currentTimeMillis() - 31L * 86400000L;
        long to = System.currentTimeMillis() + 400L * 86400000L;
        StringBuilder in = new StringBuilder();
        String[] args = new String[ids.size() + 2];
        int ai = 0;
        for (Long id : ids) { if (ai > 0) in.append(','); in.append('?'); args[ai++] = String.valueOf(id); }
        args[ai++] = String.valueOf(from); args[ai] = String.valueOf(to);
        String[] proj = {CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.TITLE, CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY, CalendarContract.Events.DELETED,
                CalendarContract.Events.DIRTY, CalendarContract.Events.RRULE,
                CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.DURATION};
        Uri uri = CalendarContract.Events.CONTENT_URI; // 4.7.4：不用 syncadapter 参数，否则其他日历读不到
        try (Cursor c = ctx.getContentResolver().query(uri, proj,
                CalendarContract.Events.CALENDAR_ID + " IN (" + in + ") AND "
                        + CalendarContract.Events.DTSTART + ">=? AND "
                        + CalendarContract.Events.DTSTART + "<=?",
                args, CalendarContract.Events.DTSTART + " ASC")) {
            if (c != null) while (c.moveToNext() && out.length() < 800) {
                JSONObject o = new JSONObject();
                o.put("eventId", c.getLong(0));
                o.put("calId", c.getLong(1));
                o.put("own", c.getLong(1) == own);
                o.put("title", c.isNull(2) ? "" : c.getString(2));
                String desc = c.isNull(3) ? "" : c.getString(3);
                o.put("uid", desc.startsWith(MARK) ? desc.substring(MARK.length()).trim() : "");
                o.put("notes", desc.startsWith(MARK) ? "" : desc);
                o.put("start", c.getLong(4));
                o.put("end", c.isNull(5) ? c.getLong(4) + 3600000 : c.getLong(5));
                o.put("allDay", c.getInt(6) == 1);
                o.put("deleted", c.getInt(7) == 1);
                o.put("dirty", c.getInt(8) == 1);
                o.put("rrule", c.isNull(9) ? "" : c.getString(9));
                o.put("location", c.isNull(10) ? "" : c.getString(10));
                out.put(o);
            }
        } catch (Exception e) { lastError = "读取系统日历失败：" + e; }
        return out.toString();
    }

    /**
     * 4.7.3 双向增量写入：payload {"upserts":[{eventId,calId,uid,title,start,end,allDay,remindMin,notes}],
     * "deletes":[eventId...]}。eventId>0 更新原事件（可写回用户选的其他日历），否则写入专用日历。
     * 返回 {"map":{uid:eventId},"deleted":n}
     */
    public static String applySync(Context ctx, String payload) {
        JSONObject res = new JSONObject();
        try {
            res.put("map", new JSONObject()); res.put("deleted", 0);
            if (!hasPerm(ctx)) return res.toString();
            long own = ensureCalendar(ctx);
            JSONObject req = new JSONObject(payload == null || payload.isEmpty() ? "{}" : payload);
            String tz = TimeZone.getDefault().getID();
            JSONArray dels = req.optJSONArray("deletes");
            int dn = 0;
            if (dels != null) for (int base = 0; base < dels.length(); base += 40) {
                ArrayList<ContentProviderOperation> ops = new ArrayList<>();
                for (int i = base; i < Math.min(base + 40, dels.length()); i++) {
                    long eid = dels.optLong(i);
                    if (eid <= 0) continue;
                    ops.add(ContentProviderOperation.newDelete(ContentUris.withAppendedId(
                            asSyncAdapter(CalendarContract.Events.CONTENT_URI), eid)).build());
                }
                if (!ops.isEmpty()) try {
                    dn += ctx.getContentResolver().applyBatch(CalendarContract.AUTHORITY, ops).length;
                } catch (Exception ignored) {}
            }
            res.put("deleted", dn);
            JSONArray ups = req.optJSONArray("upserts");
            JSONObject map = new JSONObject();
            if (ups != null) for (int i = 0; i < ups.length(); i++) { /* 5.1.6 后台线程逐条写，提醒只在新建时插，更新不删重插减IPC */
                JSONObject e = ups.optJSONObject(i);
                if (e == null) continue;
                long start = e.optLong("start", 0);
                if (start <= 0) continue;
                long end = e.optLong("end", start + 3600000);
                boolean allDay = e.optBoolean("allDay", false);
                long calId = e.optLong("calId", 0);
                if (calId <= 0) calId = own;
                if (calId <= 0) continue;
                String uid = e.optString("uid", "");
                ContentValues v = new ContentValues();
                if (e.optLong("eventId", 0) <= 0)
                    v.put(CalendarContract.Events.CALENDAR_ID, calId);
                v.put(CalendarContract.Events.TITLE, e.optString("title", "日序手记提醒"));
                String notes = e.optString("notes", "");
                v.put(CalendarContract.Events.DESCRIPTION,
                        calId == own && !uid.isEmpty() ? MARK + uid : notes);
                v.put(CalendarContract.Events.DTSTART, start);
                v.put(CalendarContract.Events.DTEND, Math.max(end, start + 60000));
                v.put(CalendarContract.Events.EVENT_TIMEZONE, allDay ? "UTC" : tz);
                v.put(CalendarContract.Events.ALL_DAY, allDay ? 1 : 0);
                v.put(CalendarContract.Events.HAS_ALARM, 1);
                long eventId = e.optLong("eventId", 0);
                try {
                    if (eventId > 0) {
                        Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId);
                        if (ctx.getContentResolver().update(u, v, null, null) == 0) eventId = 0;
                    }
                    if (eventId <= 0) {
                        Uri uri = ctx.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, v);
                        if (uri == null) continue;
                        eventId = ContentUris.parseId(uri);
                    }
                } catch (Exception ex) {
                    lastError = "写入「" + e.optString("title", "") + "」失败：" + ex;
                    try { res.put("failed", res.optInt("failed", 0) + 1); } catch (Exception ignored) {}
                    continue; }
                try {
                    if (e.optLong("eventId", 0) > 0 && e.optInt("remindMin", 0) == 0) {
                        if (!uid.isEmpty()) map.put(uid, eventId);
                        continue;
                    }
                    ctx.getContentResolver().delete(CalendarContract.Reminders.CONTENT_URI,
                            CalendarContract.Reminders.EVENT_ID + "=?",
                            new String[]{String.valueOf(eventId)});
                    ContentValues r = new ContentValues();
                    r.put(CalendarContract.Reminders.EVENT_ID, eventId);
                    r.put(CalendarContract.Reminders.MINUTES, Math.max(0, e.optInt("remindMin", 0)));
                    r.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                    ctx.getContentResolver().insert(CalendarContract.Reminders.CONTENT_URI, r);
                } catch (Exception ignored) {}
                if (!uid.isEmpty()) map.put(uid, eventId);
            }
            res.put("map", map);
            res.put("ownCalId", own);
            res.put("error", lastError);
        } catch (Exception e) {
            try { res.put("error", "同步写入失败：" + e); } catch (Exception ignored) {}
        }
        return res.toString();
    }
}
