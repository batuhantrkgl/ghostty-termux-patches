package com.termux.app.ghostty;

import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Shared styling & motion helper for all Ghostty {@link BottomSheetDialog} instances.
 * <p>
 * Eliminates the Material container background/corner mismatch behind sheets, adapts
 * surface & navigation bar colors to the active {@link GhosttyThemePalette}, and applies
 * a smooth slide + fade entrance animation.
 */
public final class GhosttySheetStyle {

    public static final int SHEET_SURFACE_COLOR = 0xFF141414;
    private static final float TOP_CORNER_RADIUS_DP = 24f;
    private static final long ENTER_DURATION_MS = 240L;
    private static final float ENTER_TRANSLATION_DP = 56f;

    private static volatile GhosttyThemePalette sActivePalette;

    private GhosttySheetStyle() {}

    public static void setActivePalette(@Nullable GhosttyThemePalette palette) {
        sActivePalette = palette;
    }

    @NonNull
    public static GhosttyThemePalette getActivePalette() {
        GhosttyThemePalette p = sActivePalette;
        return (p != null) ? p : GhosttyThemePalette.fromConfig(null);
    }

    public static void apply(@NonNull BottomSheetDialog dialog, @NonNull View contentView, boolean draggable) {
        GhosttyThemePalette palette = getActivePalette();
        int surfaceColor = palette.surface;

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setDimAmount(0.55f);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(surfaceColor);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                View decor = window.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (palette.isLight) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        }

        // Apply a crisp rounded-top GradientDrawable matching the active Ghostty theme surface.
        final float radiusPx = TOP_CORNER_RADIUS_DP * contentView.getResources().getDisplayMetrics().density;
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(surfaceColor);
        sheetBg.setCornerRadii(new float[]{
            radiusPx, radiusPx,
            radiusPx, radiusPx,
            0f, 0f,
            0f, 0f
        });
        contentView.setBackground(sheetBg);
        contentView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + Math.round(radiusPx), radiusPx);
            }
        });
        contentView.setClipToOutline(true);

        stripContainerBackgrounds(dialog, draggable);

        dialog.setOnShowListener(d -> {
            View sheet = stripContainerBackgrounds(dialog, draggable);
            View target = (sheet != null) ? sheet : contentView;
            float dp = contentView.getResources().getDisplayMetrics().density;
            target.setTranslationY(ENTER_TRANSLATION_DP * dp);
            target.setAlpha(0f);
            Interpolator interp = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
                ? new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
                : new DecelerateInterpolator();
            target.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(ENTER_DURATION_MS)
                .setInterpolator(interp)
                .start();
        });
    }

    private static View stripContainerBackgrounds(@NonNull BottomSheetDialog dialog, boolean draggable) {
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) {
            sheet.setBackground(null);
            sheet.setBackgroundTintList(null);
            sheet.setElevation(0f);
            sheet.setPadding(0, 0, 0, 0);

            ViewParent p = sheet.getParent();
            while (p instanceof View) {
                View pv = (View) p;
                pv.setBackground(null);
                pv.setBackgroundColor(Color.TRANSPARENT);
                p = pv.getParent();
            }

            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setSkipCollapsed(true);
            behavior.setDraggable(draggable);
        }
        return sheet;
    }
}
