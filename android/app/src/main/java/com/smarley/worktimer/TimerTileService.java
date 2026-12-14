package com.smarley.worktimer;

import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one tap checks in or out. */
public class TimerTileService extends TileService {
    @Override public void onStartListening() { refresh(); }

    @Override public void onClick() {
        WorkTimerState state = new WorkTimerState(this);
        if (state.isActive()) state.stop(true); else state.start("manual");
        refresh();
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean active = new WorkTimerState(this).isActive();
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(active ? "Working" : "Work Timer");
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(active ? "Tap to check out" : "Tap to check in");
        tile.updateTile();
    }
}
