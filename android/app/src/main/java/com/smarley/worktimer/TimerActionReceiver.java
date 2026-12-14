package com.smarley.worktimer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class TimerActionReceiver extends BroadcastReceiver {
    static final String ACTION_STOP = "com.smarley.worktimer.STOP";
    static final String ACTION_BREAK = "com.smarley.worktimer.BREAK";
    static final String ACTION_TOGGLE = "com.smarley.worktimer.TOGGLE";

    @Override public void onReceive(Context context, Intent intent) {
        WorkTimerState state = WorkTimerState.get(context);
        if (ACTION_STOP.equals(intent.getAction())) state.stop(true);
        else if (ACTION_BREAK.equals(intent.getAction())) state.fireBreak();
        else if (ACTION_TOGGLE.equals(intent.getAction())) { if (state.isActive()) state.stop(true); else state.start("manual"); }
    }
}
