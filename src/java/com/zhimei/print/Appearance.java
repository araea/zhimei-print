package com.zhimei.print;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** 编辑期间只改草稿，点应用后才替换当前主题。 */
final class Appearance {
    enum Palette {
        GRAPHITE("石墨", R.color.primary, R.color.primary_container, R.color.on_primary_container),
        INK("墨蓝", R.color.ink, R.color.ink_container, R.color.on_ink_container),
        PINE("松青", R.color.pine, R.color.pine_container, R.color.on_pine_container),
        SAND("陶土", R.color.sand, R.color.sand_container, R.color.on_sand_container);

        final String label;
        final int primary, container, onContainer;
        Palette(String label, int primary, int container, int onContainer) {
            this.label = label;
            this.primary = primary;
            this.container = container;
            this.onContainer = onContainer;
        }
    }

    static final String[] MODES = {"跟随系统", "浅色", "深色"};
    static final String[] DENSITIES = {"紧凑", "标准", "宽松"};
    Palette palette = Palette.GRAPHITE;
    int mode;
    int density = 1;
    boolean highlight = true;
    boolean contrast;
    /** 岁末 / 新岁的氛围装饰（只在 12-20 至次年 01-10 自动出现）。 */
    boolean festival = true;

    static Appearance read(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
        Appearance style = new Appearance();
        for (Palette p : Palette.values()) {
            if (p.name().equals(prefs.getString("palette", ""))) style.palette = p;
        }
        style.mode = prefs.getInt("mode", 0);
        style.density = prefs.getInt("density", 1);
        style.highlight = prefs.getBoolean("highlight", true);
        style.contrast = prefs.getBoolean("contrast", false);
        style.festival = prefs.getBoolean("festival", true);
        return style;
    }

    void save(Context context) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
                .putString("palette", palette.name()).putInt("mode", mode)
                .putInt("density", density).putBoolean("highlight", highlight)
                .putBoolean("contrast", contrast).putBoolean("festival", festival).apply();
    }

    boolean dark(Context context) {
        if (mode != 0) return mode == 2;
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    String summary() {
        return palette.label + "  ·  " + MODES[mode] + "  ·  " + DENSITIES[density];
    }
}
