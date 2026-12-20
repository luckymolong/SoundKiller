package com.soundkiller.core;

import android.content.Context;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 通知栏磁贴：一键开关（root 检测/部署全部在后台线程，避免 TileService 主线程 ANR）。 */
public class EnforcerTile extends TileService {

    @Override public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override public void onClick() {
        super.onClick();
        Prefs p = Prefs.get(this);
        boolean wasOn = p.enabled();
        if (wasOn) {
            p.setEnabled(false);
            Recovery.restoreAllAsync(getApplicationContext(), p);
        } else {
            // 与自定义音量互斥：开全静音时清掉自定义音量锁定与已设目标
            p.setCustomVolumeEnabled(false);
            com.soundkiller.core.VolumeController.restoreAll(this, p);
            p.setEnabled(true);
            EnforcerService.start(this);
            final Context app = getApplicationContext();
            new Thread(() -> {
                try {
                    if (Su.hasRoot()) {
                        RootOps.provision(app, p);
                        RootOps.reapply(app, p);
                    }
                } catch (Throwable t) {
                    Logs.add("磁贴部署失败: " + t);
                }
            }, "sk-tile").start();
        }
        updateTile();
    }

    private void updateTile() {
        try {
            Tile t = getQsTile();
            if (t == null) return;
            boolean on = Prefs.get(this).enabled();
            t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            t.setLabel(on ? "静音开" : "静音关");
            t.updateTile();
        } catch (Throwable ignored) {}
    }
}
