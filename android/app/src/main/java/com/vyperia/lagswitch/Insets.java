package com.vyperia.lagswitch;

import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

final class Insets {
    static void apply(View outer, View inner, int top, int bottom) {
        float density = inner.getResources().getDisplayMetrics().density;
        outer.setOnApplyWindowInsetsListener((view, insets) -> {
            int left, up, right, down;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = bars.left;
                up = bars.top;
                right = bars.right;
                down = bars.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                up = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                down = insets.getSystemWindowInsetBottom();
            }
            inner.setPadding(Math.round(18 * density) + left, Math.round(top * density) + up,
                    Math.round(18 * density) + right, Math.round(bottom * density) + down);
            return insets;
        });
        outer.requestApplyInsets();
    }

    private Insets() {
    }
}
