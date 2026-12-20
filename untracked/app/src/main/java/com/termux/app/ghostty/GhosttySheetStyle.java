package com.termux.app.ghostty;

import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

/**
 * Shared styling & motion helper for all Ghostty {@link BottomSheetDialog} instances.
 * <p>
 * Eliminates the Material container background/corner mismatch behind {@code bg_bottom_sheet_dark},
 * matches the dialog navigation bar to the sheet surface, and applies a smooth slide + fade
 * entrance animation.
 */
public final class GhosttySheetStyle {

    public static final int SHEET_SURFACE_COLOR = 0xFF141414;
    private static final float TOP_CORNER_RADIUS_DP = 24f;
    private static final long ENTER_DURATION_MS = 240L;
    private static final float ENTER_TRANSLATION_DP = 56f;

    private GhosttySheetStyle() {}

    public static void apply(@NonNull BottomSheetDialog dialog, @NonNull View contentView, boolean draggable) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setDimAmount(0.55f);
            window.setNavigationBarColor(SHEET_SURFACE_COLOR);
        }

        // Clip the content view cleanly to the exact same 24dp top corner radius
        // so no square background or inner child ever bleeds past the rounded corners.
        final float radiusPx = TOP_CORNER_RADIUS_DP * contentView.getResources().getDisplayMetrics().density;
        contentView.setBackgroundResource(R.drawable.bg_bottom_sheet_dark);
        contentView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + Math.round(radiusPx), radiusPx);
            }
        });
        contentView.setClipToOutline(true);

        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) {
            // Strip Material's default tinted rounded shape drawable & elevation shadow
            // which otherwise render as a mismatched second rounded layer behind the content.
            sheet.setBackground(null);
            sheet.setBackgroundTintList(null);
            sheet.setElevation(0f);
            sheet.setPadding(0, 0, 0, 0);

            if (sheet.getParent() instanceof View) {
                View parent = (View) sheet.getParent();
                parent.setBackgroundColor(Color.TRANSPARENT);
            }

            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setSkipCollapsed(true);
            behavior.setDraggable(draggable);
        }

        // Smooth entrance animation (M3 emphasized decelerate)
        dialog.setOnShowListener(d -> {
            float dp = contentView.getResources().getDisplayMetrics().density;
            contentView.setTranslationY(ENTER_TRANSLATION_DP * dp);
            contentView.setAlpha(0f);
            Interpolator interp = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
                ? new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
                : new DecelerateInterpolator();
            contentView.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(ENTER_DURATION_MS)
                .setInterpolator(interp)
                .start();
        });
    }
}
