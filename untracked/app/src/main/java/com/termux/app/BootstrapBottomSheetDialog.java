package com.termux.app;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.ghostty.GhosttySheetStyle;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 2-page ModalBottomSheet for installing the Termux bootstrap environment (Page 1)
 * and optionally updating packages via {@code pkg} (Page 2), with live monospace verbose logs
 * and smooth transitions matching NowTheApp's aesthetic.
 */
public final class BootstrapBottomSheetDialog {

    private final Activity mActivity;
    private final Runnable mWhenDone;
    private final BottomSheetDialog mDialog;

    private final ViewGroup mRootContainer;
    private final ImageView mIcon;
    private final TextView mTitle;
    private final TextView mDescription;
    private final ProgressBar mProgressBar;
    private final ScrollView mLogScroll;
    private final TextView mLogText;
    private final View mDot1;
    private final View mDot2;
    private final TextView mSecondaryBtn;
    private final TextView mPrimaryBtn;

    private boolean mRunning = false;

    public BootstrapBottomSheetDialog(@NonNull Activity activity, @NonNull Runnable whenDone) {
        mActivity = activity;
        mWhenDone = whenDone;

        mDialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_bootstrap_bottom_sheet, null);
        mDialog.setContentView(view);
        mDialog.setCancelable(false);
        mDialog.setCanceledOnTouchOutside(false);
        GhosttySheetStyle.apply(mDialog, view, false);

        mRootContainer = view.findViewById(R.id.bootstrap_sheet_root);
        mIcon = view.findViewById(R.id.bootstrap_sheet_icon);
        mTitle = view.findViewById(R.id.bootstrap_sheet_title);
        mDescription = view.findViewById(R.id.bootstrap_sheet_description);
        mProgressBar = view.findViewById(R.id.bootstrap_sheet_progress);
        mLogScroll = view.findViewById(R.id.bootstrap_sheet_log_scroll);
        mLogText = view.findViewById(R.id.bootstrap_sheet_log_text);
        mDot1 = view.findViewById(R.id.bootstrap_page_dot_1);
        mDot2 = view.findViewById(R.id.bootstrap_page_dot_2);
        mSecondaryBtn = view.findViewById(R.id.bootstrap_sheet_secondary_btn);
        mPrimaryBtn = view.findViewById(R.id.bootstrap_sheet_primary_btn);

        attachTactileScale(mSecondaryBtn);
        attachTactileScale(mPrimaryBtn);

        showPage1();
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
        }
    }

    private void animateLayoutChange() {
        AutoTransition transition = new AutoTransition();
        transition.setDuration(220);
        transition.setInterpolator(new DecelerateInterpolator());
        TransitionManager.beginDelayedTransition(mRootContainer, transition);
    }

    private void animateIcon(@DrawableRes final int iconRes) {
        mIcon.animate()
            .alpha(0f)
            .scaleX(0.75f)
            .scaleY(0.75f)
            .setDuration(120)
            .withEndAction(() -> {
                mIcon.setImageResource(iconRes);
                mIcon.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180)
                    .setInterpolator(new OvershootInterpolator(1.2f))
                    .start();
            })
            .start();
    }

    @SuppressLint("ClickableViewAccessibility")
    private static void attachTactileScale(@NonNull View target) {
        target.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(160)
                        .setInterpolator(new OvershootInterpolator(1.5f))
                        .start();
                    break;
            }
            return false;
        });
    }

    private void showPage1() {
        mRunning = false;
        mIcon.setImageResource(R.drawable.ic_tabler_terminal_2);
        mTitle.setText("Install Ghostty Environment");
        mDescription.setText(
            "Ghostty needs to extract the base Linux bootstrap packages into "
                + TermuxConstants.TERMUX_PREFIX_DIR_PATH
                + " before starting your shell.");
        mDescription.setVisibility(View.VISIBLE);
        mProgressBar.setVisibility(View.GONE);
        mLogScroll.setVisibility(View.GONE);
        mLogText.setText("");

        animatePageDots(1, false);

        mSecondaryBtn.setText("Exit");
        mSecondaryBtn.setEnabled(true);
        mSecondaryBtn.setAlpha(1.0f);
        mSecondaryBtn.setOnClickListener(v -> {
            mDialog.dismiss();
            mActivity.finish();
        });

        mPrimaryBtn.setText("Install");
        mPrimaryBtn.setEnabled(true);
        mPrimaryBtn.setAlpha(1.0f);
        mPrimaryBtn.setOnClickListener(v -> startBootstrapInstall());
    }

    private void showPage2() {
        mRunning = false;
        animateLayoutChange();
        animateIcon(R.drawable.ic_tabler_package);

        mTitle.setText("Update Packages");
        mDescription.setText(
            "Bootstrap installed! Would you like to run `pkg update && pkg upgrade` now to fetch the latest packages?");
        mDescription.setVisibility(View.VISIBLE);
        mProgressBar.setVisibility(View.GONE);
        mLogScroll.setVisibility(View.GONE);
        mLogText.setText("");

        animatePageDots(2, true);

        mSecondaryBtn.setVisibility(View.VISIBLE);
        mSecondaryBtn.setText("Skip");
        mSecondaryBtn.setEnabled(true);
        mSecondaryBtn.setAlpha(1.0f);
        mSecondaryBtn.setOnClickListener(v -> {
            mDialog.dismiss();
            mWhenDone.run();
        });

        mPrimaryBtn.setText("Update");
        mPrimaryBtn.setEnabled(true);
        mPrimaryBtn.setAlpha(1.0f);
        mPrimaryBtn.setOnClickListener(v -> startPkgUpdate());
    }

    private void switchToLogMode() {
        animateLayoutChange();
        mDescription.setVisibility(View.GONE);
        mProgressBar.setVisibility(View.VISIBLE);
        mLogScroll.setVisibility(View.VISIBLE);
        mLogText.setText("");
    }

    private void appendLog(@NonNull final String line) {
        mActivity.runOnUiThread(() -> {
            mLogText.append(line);
            if (!line.endsWith("\n")) mLogText.append("\n");
            mLogScroll.post(() -> mLogScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setButtonsBusy(boolean busy) {
        mRunning = busy;
        mSecondaryBtn.setEnabled(!busy);
        mSecondaryBtn.setAlpha(busy ? 0.45f : 1.0f);
        mPrimaryBtn.setEnabled(!busy);
        mPrimaryBtn.setAlpha(busy ? 0.45f : 1.0f);
    }

    private void startBootstrapInstall() {
        if (mRunning) return;
        switchToLogMode();
        setButtonsBusy(true);

        TermuxInstaller.installBootstrap(
            mActivity,
            this::appendLog,
            () -> mActivity.runOnUiThread(this::showPage2),
            errorMessage -> mActivity.runOnUiThread(() -> {
                mProgressBar.setVisibility(View.GONE);
                appendLog("\n[ERROR] " + errorMessage);
                setButtonsBusy(false);
                mPrimaryBtn.setText("Retry");
                mPrimaryBtn.setOnClickListener(v -> startBootstrapInstall());
            }));
    }

    private void startPkgUpdate() {
        if (mRunning) return;
        switchToLogMode();
        setButtonsBusy(true);
        appendLog("$ pkg update -y && pkg upgrade -y");

        new Thread(() -> {
            int exitCode = -1;
            try {
                File homeDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
                if (!homeDir.exists() && !homeDir.mkdirs()) {
                    appendLog("[WARN] Could not create home directory: " + homeDir.getAbsolutePath());
                }
                File tmpDir = new File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
                if (!tmpDir.exists()) {
                    tmpDir.mkdirs();
                }

                File bash = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "bash");
                String shell = bash.canExecute() ? bash.getAbsolutePath() : "/system/bin/sh";
                ProcessBuilder pb = new ProcessBuilder(
                    shell, "-c", "pkg update -y && pkg upgrade -y");
                pb.directory(homeDir.isDirectory() ? homeDir : new File(TermuxConstants.TERMUX_FILES_DIR_PATH));
                pb.redirectErrorStream(true);

                Map<String, String> env = pb.environment();
                env.put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
                env.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
                env.put("TMPDIR", TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
                env.put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + ":/system/bin");
                env.put("TERM", "xterm-256color");
                env.put("DEBIAN_FRONTEND", "noninteractive");
                if (!"com.termux".equals(TermuxConstants.TERMUX_PACKAGE_NAME)) {
                    File compatSo = new File(mActivity.getApplicationInfo().nativeLibraryDir, "libghostty-compat.so");
                    java.util.HashMap<String, String> cloneEnv = new java.util.HashMap<>();
                    com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment.applyCloneEnvironment(
                        cloneEnv, TermuxConstants.TERMUX_PREFIX_DIR_PATH,
                        compatSo.exists() ? compatSo.getAbsolutePath() : null);
                    env.putAll(cloneEnv);
                }

                Process process = pb.start();
                try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        appendLog(line);
                    }
                }
                exitCode = process.waitFor();
            } catch (Exception e) {
                appendLog("[ERROR] " + e.getMessage());
            }

            final int finalExit = exitCode;
            mActivity.runOnUiThread(() -> {
                mProgressBar.setVisibility(View.GONE);
                animateLayoutChange();
                if (finalExit == 0) {
                    animateIcon(R.drawable.ic_tabler_check);
                    appendLog("\n[done] Packages updated successfully.");
                } else {
                    appendLog("\n[finished with exit code " + finalExit + "]");
                }
                mRunning = false;
                mSecondaryBtn.setVisibility(View.GONE);
                mPrimaryBtn.setEnabled(true);
                mPrimaryBtn.setAlpha(1.0f);
                mPrimaryBtn.setText("Done");
                mPrimaryBtn.setOnClickListener(v -> {
                    mDialog.dismiss();
                    mWhenDone.run();
                });
            });
        }, "GhosttyPkgUpdate").start();
    }

    private void animatePageDots(int activePage, boolean animate) {
        float density = mActivity.getResources().getDisplayMetrics().density;
        int activeW = Math.round(24 * density);
        int inactiveW = Math.round(6 * density);

        int target1 = (activePage == 1) ? activeW : inactiveW;
        int target2 = (activePage == 2) ? activeW : inactiveW;

        mDot1.setBackground(makeDotDrawable(activePage == 1 ? 0xFF7AA2F7 : 0xFF2E3440, density));
        mDot2.setBackground(makeDotDrawable(activePage == 2 ? 0xFF7AA2F7 : 0xFF2E3440, density));

        if (!animate) {
            setDotWidth(mDot1, target1);
            setDotWidth(mDot2, target2);
            return;
        }

        animateDotWidth(mDot1, target1);
        animateDotWidth(mDot2, target2);
    }

    private static void setDotWidth(@NonNull View dot, int widthPx) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) dot.getLayoutParams();
        lp.width = widthPx;
        dot.setLayoutParams(lp);
    }

    @NonNull
    private static android.graphics.drawable.GradientDrawable makeDotDrawable(int color, float density) {
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        gd.setColor(color);
        gd.setCornerRadius(99f * density);
        return gd;
    }

    private static void animateDotWidth(@NonNull View dot, int targetWidthPx) {
        int startWidth = dot.getLayoutParams().width;
        if (startWidth == targetWidthPx) return;
        ValueAnimator anim = ValueAnimator.ofInt(startWidth, targetWidthPx);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> setDotWidth(dot, (Integer) a.getAnimatedValue()));
        anim.start();
    }
}
