package com.smarley.worktimer;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** Home-screen widget: today's total, status, balance and a check-in/out button. */
public class TimerWidgetProvider extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        WorkTimerState.get(context).updateWidgets();
    }
}
