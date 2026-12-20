package com.termux.app.ghostty;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.terminal.GhosttyTerminalBackend;
import com.termux.terminal.TerminalSession;

import java.util.Collections;
import java.util.List;

/**
 * In-terminal Find sheet searching the active Ghostty grid (case-insensitive),
 * displaying match count and line previews with 1-tap copy.
 */
public final class GhosttyFindDialog {

    private final TermuxActivity mActivity;
    private final BottomSheetDialog mDialog;
    private final GhosttyThemePalette mPalette;
    private final EditText mInput;
    private final TextView mCount;
    private final LinearLayout mResults;
    private List<GhosttyTerminalBackend.SearchMatch> mMatches = Collections.emptyList();
    private int mActiveIdx = -1;

    public GhosttyFindDialog(@NonNull TermuxActivity activity) {
        mActivity = activity;
        mPalette = GhosttySheetStyle.getActivePalette();

        float dp = activity.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Math.round(20 * dp), Math.round(16 * dp), Math.round(20 * dp), Math.round(20 * dp));

        View handle = new View(activity);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Math.round(36 * dp), Math.round(4 * dp));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = Math.round(14 * dp);
        handle.setLayoutParams(hlp);
        handle.setBackgroundColor(mPalette.border);
        root.addView(handle);

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, Math.round(10 * dp));

        mInput = new EditText(activity);
        mInput.setHint("Find in terminal…");
        mInput.setSingleLine(true);
        mInput.setTextColor(mPalette.text);
        mInput.setHintTextColor(mPalette.mutedText);
        mInput.setTextSize(14f);
        mInput.setPadding(Math.round(12 * dp), Math.round(10 * dp), Math.round(12 * dp), Math.round(10 * dp));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(10 * dp);
        inputBg.setColor(mPalette.card);
        inputBg.setStroke(Math.round(1 * dp), mPalette.border);
        mInput.setBackground(inputBg);
        mInput.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(mInput);

        mCount = new TextView(activity);
        mCount.setText("0 / 0");
        mCount.setTextColor(mPalette.accent);
        mCount.setTextSize(12f);
        mCount.setTypeface(android.graphics.Typeface.MONOSPACE);
        mCount.setPadding(Math.round(10 * dp), 0, Math.round(6 * dp), 0);
        bar.addView(mCount);

        TextView prevBtn = makeNavBtn("↑", dp);
        TextView nextBtn = makeNavBtn("↓", dp);
        prevBtn.setOnClickListener(v -> stepMatch(-1, dp));
        nextBtn.setOnClickListener(v -> stepMatch(1, dp));
        bar.addView(prevBtn);
        bar.addView(nextBtn);
        root.addView(bar);

        ScrollView scroll = new ScrollView(activity);
        mResults = new LinearLayout(activity);
        mResults.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(mResults);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.round(240 * dp)));

        mDialog = new BottomSheetDialog(activity, R.style.Theme_Ghostty_BottomSheetDialog);
        mDialog.setContentView(root);
        GhosttySheetStyle.apply(mDialog, root, true);

        mInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                runSearch(s != null ? s.toString() : "", dp);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
            mInput.requestFocus();
        }
    }

    private void runSearch(@NonNull String query, float dp) {
        String sourceText = "";
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null) {
            GhosttyTerminalBackend backend = session.getGhosttyBackend();
            if (backend != null && backend.isValid()) {
                sourceText = backend.getVisibleText();
            } else if (session.getEmulator() != null) {
                sourceText = session.getEmulator().getScreen().getSelectedText(
                    0, 0, session.getEmulator().mColumns, session.getEmulator().mRows);
            }
        }
        mMatches = GhosttyTerminalBackend.findMatches(sourceText, query);
        mActiveIdx = mMatches.isEmpty() ? -1 : 0;
        renderMatches(dp);
    }

    private void stepMatch(int delta, float dp) {
        if (mMatches.isEmpty()) return;
        mActiveIdx = (mActiveIdx + delta + mMatches.size()) % mMatches.size();
        renderMatches(dp);
    }

    private void renderMatches(float dp) {
        mResults.removeAllViews();
        mCount.setText(mMatches.isEmpty() ? "0 / 0" : (mActiveIdx + 1) + " / " + mMatches.size());

        int limit = Math.min(mMatches.size(), 40);
        for (int i = 0; i < limit; i++) {
            final GhosttyTerminalBackend.SearchMatch m = mMatches.get(i);
            boolean active = (i == mActiveIdx);
            TextView tv = new TextView(mActivity);
            tv.setText("L" + (m.row + 1) + ":" + (m.col + 1) + "  " + m.line.trim());
            tv.setTextColor(active ? mPalette.text : mPalette.mutedText);
            tv.setTextSize(12f);
            tv.setTypeface(android.graphics.Typeface.MONOSPACE);
            tv.setSingleLine(true);
            tv.setPadding(Math.round(10 * dp), Math.round(8 * dp), Math.round(10 * dp), Math.round(8 * dp));

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(8 * dp);
            bg.setColor(active ? GhosttyThemePalette.blend(mPalette.card, mPalette.accent, 0.20f) : mPalette.card);
            if (active) {
                bg.setStroke(Math.round(1 * dp), mPalette.accent);
            }
            tv.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Math.round(5 * dp);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> copyLine(m.line.trim()));
            mResults.addView(tv);
        }
    }

    private void copyLine(@NonNull String line) {
        ClipboardManager cm = (ClipboardManager) mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Ghostty Match", line));
            Toast.makeText(mActivity, "Copied line", Toast.LENGTH_SHORT).show();
        }
    }

    @NonNull
    private TextView makeNavBtn(@NonNull String label, float dp) {
        TextView btn = new TextView(mActivity);
        btn.setText(label);
        btn.setTextColor(mPalette.text);
        btn.setTextSize(15f);
        btn.setGravity(Gravity.CENTER);
        int size = Math.round(34 * dp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMarginStart(Math.round(4 * dp));
        btn.setLayoutParams(lp);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(8 * dp);
        bg.setColor(mPalette.card);
        btn.setBackground(bg);
        return btn;
    }
}
