package com.smarley.worktimer;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.service.quicksettings.TileService;
import android.widget.RemoteViews;
import androidx.core.app.NotificationCompat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class WorkTimerState {
    static final String PREFS = "work_timer_state";
    static final String CHANNEL = "daily_goal";
    static final String SESSION_CHANNEL = "active_session";
    private static final int ONGOING_ID = 1002, BREAK_ID = 1003;
    private final Context context;
    private final SharedPreferences prefs;

    private static WorkTimerState instance;

    // One shared instance so the synchronized methods really serialize plugin, receiver and tile calls.
    static synchronized WorkTimerState get(Context context) {
        if (instance == null) instance = new WorkTimerState(context);
        return instance;
    }

    private WorkTimerState(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void initialize(Context context) {
        WorkTimerState state = WorkTimerState.get(context);
        state.snapshotMissingDayGoals();
        state.createChannels();
        state.rollover();
        state.scheduleMidnight();
        state.scheduleGoal();
        state.scheduleBreak();
        state.updateOngoing();
        GeofenceController.sync(context);
    }

    synchronized JSONObject snapshot() throws Exception {
        rollover();
        JSONArray sessions = sessions(today());
        long completed = completed(sessions);
        JSONObject out = new JSONObject();
        out.put("day", today());
        out.put("sessions", sessions);
        out.put("completedMs", completed);
        out.put("activeStart", prefs.contains("active_start") ? prefs.getLong("active_start", 0) : JSONObject.NULL);
        out.put("activeSource", prefs.getString("active_source", "manual"));
        out.put("goalMinutes", goalFor(today()));
        out.put("week", weekJson());
        out.put("breakMinutes", prefs.getInt("break_minutes", 0));
        out.put("geoEnabled", prefs.getBoolean("geo_enabled", false));
        out.put("latitude", prefs.contains("latitude") ? Double.longBitsToDouble(prefs.getLong("latitude", 0)) : 0);
        out.put("longitude", prefs.contains("longitude") ? Double.longBitsToDouble(prefs.getLong("longitude", 0)) : 0);
        out.put("radiusMeters", prefs.getFloat("radius", 150));
        out.put("insideGeofence", prefs.getBoolean("inside", false));
        out.put("manualSuppressed", prefs.getBoolean("manual_suppressed", false));
        out.put("fineLocationGranted", GeofenceController.hasFinePermission(context));
        out.put("backgroundLocationGranted", GeofenceController.hasBackgroundPermission(context));
        out.put("geofenceMonitoringActive", prefs.getBoolean("geofence_registered", false));
        out.put("geofenceStateKnown", prefs.getBoolean("geofence_state_known", false));
        return out;
    }

    /** Days logged before weekday goals existed get the goal that applied then, so later goal changes do not rewrite them. */
    synchronized void snapshotMissingDayGoals() {
        SharedPreferences.Editor edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith("sessions_")) continue;
            String day = key.substring("sessions_".length());
            if (!prefs.contains("daygoal_" + day)) edit.putInt("daygoal_" + day, goalFor(day));
        }
        edit.apply();
    }

    /** All recorded days with their goal, plus the overtime balance settings. */
    synchronized JSONObject history() throws Exception {
        rollover();
        JSONObject days = new JSONObject();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (!e.getKey().startsWith("sessions_")) continue;
            String day = e.getKey().substring("sessions_".length());
            days.put(day, new JSONObject().put("sessions", sessions(day)).put("goal", goalFor(day)));
        }
        JSONObject out = new JSONObject();
        out.put("days", days);
        out.put("adjustments", jsonArray(prefs.getString("adjustments", "[]")));
        out.put("balanceBase", prefs.getInt("balance_base", 0));
        out.put("balanceStart", prefs.getString("balance_start", ""));
        out.put("balanceSetAt", prefs.getLong("balance_set_at", 0));
        out.put("week", weekJson());
        return out;
    }

    synchronized void configure(int[] week, int breakMinutes, boolean geoEnabled, double lat, double lon, float radius) {
        if (week.length != 7) throw new IllegalArgumentException("Seven daily goals are required.");
        JSONArray w = new JSONArray();
        for (int minutes : week) {
            if (minutes < 0 || minutes > 1440) throw new IllegalArgumentException("Each daily goal must be between 0 and 24 hours.");
            w.put(minutes);
        }
        if (breakMinutes < 0 || breakMinutes > 720) throw new IllegalArgumentException("The break reminder must be between 0 and 12 hours.");
        if (geoEnabled && (lat < -90 || lat > 90 || lon < -180 || lon > 180 || (lat == 0 && lon == 0))) throw new IllegalArgumentException("Enter a valid workplace location.");
        // Today's goal follows the new settings; past days keep the goal they were recorded with.
        SharedPreferences.Editor goals = prefs.edit();
        if (prefs.contains("sessions_" + today())) goals.putInt("daygoal_" + today(), week[Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1]);
        else goals.remove("daygoal_" + today());
        goals.apply();
        prefs.edit().putString("goal_week", w.toString()).putInt("break_minutes", breakMinutes)
            .putBoolean("geo_enabled", geoEnabled)
            .putLong("latitude", Double.doubleToRawLongBits(lat)).putLong("longitude", Double.doubleToRawLongBits(lon))
            .putFloat("radius", Math.max(100, Math.min(radius, 1000))).remove("goal_notified_day").apply();
        if (!geoEnabled) prefs.edit().putBoolean("inside", false).putBoolean("manual_suppressed", false)
            .putBoolean("geofence_registered", false).putBoolean("geofence_state_known", false).apply();
        GeofenceController.sync(context);
        scheduleGoal();
        scheduleBreak();
        updateWidgets();
    }

    synchronized boolean isActive() {
        rollover();
        return prefs.contains("active_start");
    }

    synchronized void start(String source) {
        rollover();
        if (prefs.contains("active_start")) return;
        prefs.edit().putLong("active_start", System.currentTimeMillis()).putString("active_source", source).apply();
        scheduleGoal();
        scheduleBreak();
        updateOngoing();
    }

    synchronized void stop(boolean manual) {
        rollover();
        if (prefs.contains("active_start")) {
            long start = prefs.getLong("active_start", 0), end = System.currentTimeMillis();
            if (end > start) append(today(), start, end, prefs.getString("active_source", "manual"));
            prefs.edit().remove("active_start").remove("active_source").apply();
        }
        if (manual && prefs.getBoolean("geo_enabled", false) && prefs.getBoolean("inside", false)) {
            prefs.edit().putBoolean("manual_suppressed", true).apply();
        }
        cancelGoal();
        cancelBreak();
        updateOngoing();
    }

    synchronized void onEnter() {
        prefs.edit().putBoolean("inside", true).putBoolean("geofence_state_known", true).apply();
        if (prefs.getBoolean("geo_enabled", false) && !prefs.getBoolean("manual_suppressed", false)) start("geofence");
    }

    synchronized void onExit() {
        // The initial EXIT sent on every re-registration must not stop a manual session started outside the workplace.
        boolean wasInside = prefs.getBoolean("inside", false);
        prefs.edit().putBoolean("inside", false).putBoolean("manual_suppressed", false).putBoolean("geofence_state_known", true).apply();
        if (prefs.getBoolean("geo_enabled", false) && wasInside) stop(false);
    }

    synchronized void onGeofenceUnavailable() {
        prefs.edit().putBoolean("geofence_registered", false).putBoolean("geofence_state_known", false).apply();
    }

    synchronized void resetToday() {
        cancelGoal();
        cancelBreak();
        prefs.edit().remove("sessions_" + today()).remove("daygoal_" + today()).remove("active_start").remove("active_source").remove("goal_notified_day").apply();
        updateOngoing();
    }

    /** Replaces the completed sessions of one day. The active session, if any, is kept. */
    synchronized void saveDay(String day, JSONArray input, long expectedChecksum) throws Exception {
        rollover();
        if (day == null || !day.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException("Invalid day.");
        if (checksum(sessions(day)) != expectedChecksum) throw new IllegalStateException("This day changed while you were editing. Close the editor and open it again.");
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < input.length(); i++) {
            JSONObject s = input.getJSONObject(i);
            long start = s.getLong("start"), end = s.getLong("end");
            if (end <= start) throw new IllegalArgumentException("Each session must end after it starts.");
            if (!dayOf(start).equals(day) || end > startOfNextDay(start)) throw new IllegalArgumentException("Sessions must stay within " + day + ".");
            list.add(new JSONObject().put("start", start).put("end", end).put("source", s.optString("source", "edit")));
        }
        list.sort((a, b) -> Long.compare(a.optLong("start"), b.optLong("start")));
        long limit = prefs.contains("active_start") ? prefs.getLong("active_start", 0) : System.currentTimeMillis();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0 && list.get(i).getLong("start") < list.get(i - 1).getLong("end")) throw new IllegalArgumentException("Sessions overlap.");
            if (list.get(i).getLong("end") > limit) throw new IllegalArgumentException("Sessions cannot end in the future or after the active session started.");
        }
        SharedPreferences.Editor edit = prefs.edit();
        if (list.isEmpty()) edit.remove("sessions_" + day).remove("daygoal_" + day);
        else {
            edit.putString("sessions_" + day, new JSONArray(list).toString());
            if (!prefs.contains("daygoal_" + day)) edit.putInt("daygoal_" + day, weekGoal(list.get(0).getLong("start")));
        }
        edit.apply();
        if (day.equals(today())) { scheduleGoal(); updateOngoing(); } else updateWidgets();
    }

    synchronized void addAdjustment(String day, int minutes, String note) throws Exception {
        if (day == null || !day.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException("Invalid day.");
        if (minutes == 0 || Math.abs(minutes) > 100000) throw new IllegalArgumentException("Enter a non-zero amount.");
        JSONArray a = jsonArray(prefs.getString("adjustments", "[]"));
        a.put(new JSONObject().put("id", Math.max(System.currentTimeMillis(), prefs.getLong("balance_set_at", 0) + 1)).put("day", day).put("minutes", minutes).put("note", note == null ? "" : note));
        prefs.edit().putString("adjustments", a.toString()).apply();
        updateWidgets();
    }

    synchronized void deleteAdjustment(long id) {
        JSONArray a = jsonArray(prefs.getString("adjustments", "[]")), kept = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") != id) kept.put(o);
        }
        prefs.edit().putString("adjustments", kept.toString()).apply();
        updateWidgets();
    }

    /** Sets the balance before today; earlier days and adjustments no longer count. */
    synchronized void setBalance(int minutes) {
        if (Math.abs(minutes) > 100000) throw new IllegalArgumentException("Balance is out of range.");
        // Adjustments count only if added after this moment (their id is the creation time).
        prefs.edit().putInt("balance_base", minutes).putString("balance_start", today()).putLong("balance_set_at", System.currentTimeMillis()).apply();
        updateWidgets();
    }

    synchronized void rollover() {
        if (!prefs.contains("active_start")) return;
        long start = prefs.getLong("active_start", 0);
        String startDay = dayOf(start), currentDay = today();
        if (startDay.equals(currentDay)) return;
        String source = prefs.getString("active_source", "manual");
        long cursor = start;
        while (!dayOf(cursor).equals(currentDay)) {
            long boundary = startOfNextDay(cursor);
            append(dayOf(cursor), cursor, boundary, source);
            cursor = boundary;
        }
        prefs.edit().putLong("active_start", cursor).remove("goal_notified_day").apply();
        updateOngoing();
    }

    synchronized void fireGoalIfReached() {
        rollover();
        if (!prefs.contains("active_start")) return;
        int goal = goalFor(today());
        if (goal <= 0) return;
        long total = completed(sessions(today())) + System.currentTimeMillis() - prefs.getLong("active_start", 0);
        if (total < goal * 60000L) { scheduleGoal(); return; }
        if (today().equals(prefs.getString("goal_notified_day", ""))) return;
        prefs.edit().putString("goal_notified_day", today()).apply();
        alert(1001, "Daily goal reached", "You worked " + (goal / 60.0) + " hours today.");
    }

    synchronized void fireBreak() {
        int minutes = prefs.getInt("break_minutes", 0);
        if (minutes <= 0 || !prefs.contains("active_start")) return;
        // shortcut: measured from active_start, which restarts at midnight; good enough for daytime work.
        if (System.currentTimeMillis() - prefs.getLong("active_start", 0) < minutes * 60000L - 60000L) { scheduleBreak(); return; }
        prefs.edit().putLong("break_notified_start", prefs.getLong("active_start", 0)).apply();
        alert(BREAK_ID, "Time for a break", "You have worked " + formatMinutes(minutes) + " without a pause.");
    }

    synchronized void scheduleGoal() {
        cancelGoal();
        rollover();
        int goal = goalFor(today());
        if (goal <= 0 || !prefs.contains("active_start") || today().equals(prefs.getString("goal_notified_day", ""))) return;
        long total = completed(sessions(today())) + System.currentTimeMillis() - prefs.getLong("active_start", 0);
        long remaining = goal * 60000L - total;
        if (remaining <= 0) { fireGoalIfReached(); return; }
        scheduleAlarm(System.currentTimeMillis() + remaining, goalIntent());
    }

    synchronized void scheduleBreak() {
        cancelBreak();
        int minutes = prefs.getInt("break_minutes", 0);
        if (minutes <= 0 || !prefs.contains("active_start")) return;
        long at = prefs.getLong("active_start", 0) + minutes * 60000L;
        if (at > System.currentTimeMillis()) scheduleAlarm(at, breakIntent());
        else if (prefs.getLong("break_notified_start", -1) != prefs.getLong("active_start", 0)) fireBreak();
    }

    void scheduleMidnight() {
        Calendar c = Calendar.getInstance(); c.add(Calendar.DAY_OF_YEAR,1); c.set(Calendar.HOUR_OF_DAY,0);c.set(Calendar.MINUTE,0);c.set(Calendar.SECOND,2);c.set(Calendar.MILLISECOND,0);
        scheduleAlarm(c.getTimeInMillis(),midnightIntent());
    }

    /** Ongoing notification with today's running total and a check-out action. */
    void updateOngoing() {
        try { TileService.requestListeningState(context, new ComponentName(context, TimerTileService.class)); } catch (Exception ignored) {}
        updateWidgets();
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (!prefs.contains("active_start")) { nm.cancel(ONGOING_ID); return; }
        createChannels();
        long start = prefs.getLong("active_start", 0);
        long completed = completed(sessions(today()));
        String since = android.text.format.DateFormat.getTimeFormat(context).format(new Date(start));
        NotificationCompat.Builder n = new NotificationCompat.Builder(context, SESSION_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle("Working since " + since)
            .setContentText("Today's total").setWhen(start - completed).setShowWhen(true).setUsesChronometer(true)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setContentIntent(openApp())
            .addAction(0, "Check out", actionIntent(TimerActionReceiver.ACTION_STOP, 12));
        nm.notify(ONGOING_ID, n.build());
    }

    /** Pushes the current state to every placed widget. Must not call rollover(): rollover() calls back here. */
    synchronized void updateWidgets() {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, TimerWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        boolean active = prefs.contains("active_start");
        long now = System.currentTimeMillis();
        long total = completed(sessions(today())) + (active ? Math.max(0, now - prefs.getLong("active_start", 0)) : 0);
        long balance = balanceMs();
        RemoteViews v = new RemoteViews(context.getPackageName(), R.layout.widget_timer);
        // Chronometer counts from an elapsedRealtime base; today's total is its starting value.
        v.setChronometer(R.id.widget_total, SystemClock.elapsedRealtime() - total, null, active);
        v.setTextViewText(R.id.widget_status, active ? "WORKING" : "IDLE");
        v.setTextColor(R.id.widget_status, active ? 0xFF3DDC84 : 0xFF717784);
        v.setTextViewText(R.id.widget_balance, "BAL " + signedHm(balance));
        long minutes = Math.round(balance / 60000.0);
        v.setTextColor(R.id.widget_balance, minutes > 0 ? 0xFF3DDC84 : minutes < 0 ? 0xFFFF4F4F : 0xFFD4D6DC);
        v.setTextViewText(R.id.widget_button, active ? "■ OUT" : "▶ IN");
        v.setTextColor(R.id.widget_button, active ? 0xFFFF4F4F : 0xFF3DDC84);
        v.setInt(R.id.widget_button, "setBackgroundResource", active ? R.drawable.widget_button_stop : R.drawable.widget_button_start);
        v.setOnClickPendingIntent(R.id.widget_button, actionIntent(TimerActionReceiver.ACTION_TOGGLE, 14));
        v.setOnClickPendingIntent(R.id.widget_root, openApp());
        manager.updateAppWidget(ids, v);
    }

    /** Overtime balance of closed days. Must match WorkLogic.balance in web/logic.js. */
    synchronized long balanceMs() {
        long setAt = prefs.getLong("balance_set_at", 0);
        String start = prefs.getString("balance_start", ""), today = today();
        long total = prefs.getInt("balance_base", 0) * 60000L;
        JSONArray a = jsonArray(prefs.getString("adjustments", "[]"));
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && (setAt == 0 || o.optLong("id") > setAt)) total += o.optInt("minutes") * 60000L;
        }
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith("sessions_")) continue;
            String day = key.substring("sessions_".length());
            if (day.compareTo(today) >= 0 || (!start.isEmpty() && day.compareTo(start) < 0)) continue;
            JSONArray s = sessions(day);
            if (s.length() > 0) total += completed(s) - goalFor(day) * 60000L;
        }
        return total;
    }

    private static String signedHm(long ms) {
        long m = Math.round(Math.abs(ms) / 60000.0);
        String sign = m == 0 ? "" : ms > 0 ? "+" : "-";
        return sign + (m / 60) + ":" + String.format(Locale.US, "%02d", m % 60);
    }

    private void alert(int id, String title, String text) {
        createChannels();
        NotificationCompat.Builder n = new NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(title).setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(openApp())
            .setDefaults(NotificationCompat.DEFAULT_ALL);
        context.getSystemService(NotificationManager.class).notify(id, n.build());
    }

    private int goalFor(String day) {
        if (prefs.contains("daygoal_" + day)) return prefs.getInt("daygoal_" + day, 0);
        try { return weekGoal(new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day).getTime()); } catch (Exception e) { return 0; }
    }

    private int weekGoal(long ms) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(ms);
        return week()[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    /** Goal minutes indexed by weekday, 0 = Sunday. Older installs used one goal for every day. */
    private int[] week() {
        int[] w = new int[7];
        JSONArray a = jsonArray(prefs.getString("goal_week", ""));
        if (a.length() == 7) { for (int i = 0; i < 7; i++) w[i] = a.optInt(i); return w; }
        int legacy = prefs.getInt("goal_minutes", 480);
        for (int i = 0; i < 7; i++) w[i] = legacy;
        return w;
    }

    /** Must match WorkLogic.checksum in web/logic.js. */
    static long checksum(JSONArray a) {
        long sum = a.length();
        for (int i = 0; i < a.length(); i++) { JSONObject s = a.optJSONObject(i); if (s != null) sum += s.optLong("start") * 3 + s.optLong("end"); }
        return sum;
    }
    private JSONArray weekJson() { JSONArray a = new JSONArray(); for (int m : week()) a.put(m); return a; }
    private static JSONArray jsonArray(String s) { try { return new JSONArray(s); } catch (Exception e) { return new JSONArray(); } }
    private static String formatMinutes(int m) { return m / 60 + ":" + String.format(Locale.US, "%02d", m % 60) + " h"; }
    /** Exact when Android allows it (Alarms & reminders), otherwise inexact and possibly delayed in Doze. */
    private void scheduleAlarm(long at, PendingIntent intent) {
        AlarmManager am = alarms();
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent);
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent);
    }
    private AlarmManager alarms() { return context.getSystemService(AlarmManager.class); }
    private void cancelGoal() { alarms().cancel(goalIntent()); }
    private void cancelBreak() { alarms().cancel(breakIntent()); }
    private PendingIntent goalIntent(){return PendingIntent.getBroadcast(context,10,new Intent(context,GoalAlarmReceiver.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private PendingIntent midnightIntent(){return PendingIntent.getBroadcast(context,11,new Intent(context,DayRolloverReceiver.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private PendingIntent breakIntent(){return actionIntent(TimerActionReceiver.ACTION_BREAK,13);}
    private PendingIntent actionIntent(String action,int code){return PendingIntent.getBroadcast(context,code,new Intent(context,TimerActionReceiver.class).setAction(action),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private PendingIntent openApp(){Intent open=context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());return PendingIntent.getActivity(context,20,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private JSONArray sessions(String day){return jsonArray(prefs.getString("sessions_"+day,"[]"));}
    private long completed(JSONArray a){long total=0;for(int i=0;i<a.length();i++){JSONObject s=a.optJSONObject(i);if(s!=null)total+=Math.max(0,s.optLong("end")-s.optLong("start"));}return total;}
    private void append(String day,long start,long end,String source){
        try{
            JSONArray a=sessions(day);a.put(new JSONObject().put("start",start).put("end",end).put("source",source));
            SharedPreferences.Editor edit=prefs.edit().putString("sessions_"+day,a.toString());
            if(!prefs.contains("daygoal_"+day))edit.putInt("daygoal_"+day,weekGoal(start));
            edit.apply();
        }catch(Exception ignored){}
    }
    private static String today(){return dayOf(System.currentTimeMillis());}
    private static String dayOf(long ms){return new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date(ms));}
    private static long startOfNextDay(long ms){Calendar c=Calendar.getInstance();c.setTimeInMillis(ms);c.add(Calendar.DAY_OF_YEAR,1);c.set(Calendar.HOUR_OF_DAY,0);c.set(Calendar.MINUTE,0);c.set(Calendar.SECOND,0);c.set(Calendar.MILLISECOND,0);return c.getTimeInMillis();}
    private void createChannels(){
        if(Build.VERSION.SDK_INT<26)return;
        NotificationManager nm=context.getSystemService(NotificationManager.class);
        NotificationChannel c=new NotificationChannel(CHANNEL,"Goal and break alerts",NotificationManager.IMPORTANCE_HIGH);c.setDescription("Alerts when the daily goal is reached or a break is due");c.enableVibration(true);nm.createNotificationChannel(c);
        NotificationChannel s=new NotificationChannel(SESSION_CHANNEL,"Running timer",NotificationManager.IMPORTANCE_LOW);s.setDescription("Shows today's total while the timer runs");nm.createNotificationChannel(s);
    }
}
