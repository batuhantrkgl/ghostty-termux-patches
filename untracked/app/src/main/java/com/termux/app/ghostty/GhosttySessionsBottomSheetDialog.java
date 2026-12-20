package com.termux.app.ghostty;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalSession;

import java.util.List;

/**
 * Redesigned Ghostty Sessions & Actions {@link BottomSheetDialog} that replaces the
 * left-edge {@code DrawerLayout} swipe gesture (preventing conflicts with Android's
 * system back gesture).
 */
public final class GhosttySessionsBottomSheetDialog {

    private static final int ACCENT_COLOR = 0xFF7AA2F7;

    private final TermuxActivity mActivity;
    private final TermuxTerminalSessionActivityClient mSessionClient;
    private final TermuxTerminalViewClient mViewClient;
    private final BottomSheetDialog mDialog;
    private final LinearLayout mListContainer;
    private final TextView mCountView;

    public GhosttySessionsBottomSheetDialog(
        @NonNull TermuxActivity activity,
        @NonNull TermuxTerminalSessionActivityClient sessionClient,
        @Nullable TermuxTerminalViewClient viewClient) {
        mActivity = activity;
        mSessionClient = sessionClient;
        mViewClient = viewClient;

        mDialog = new BottomSheetDialog(activity);
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_ghostty_sessions_bottom_sheet, null);
        mDialog.setContentView(view);

        if (mDialog.getWindow() != null) {
            mDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        View sheet = mDialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) {
            sheet.setBackgroundColor(Color.TRANSPARENT);
            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setSkipCollapsed(true);
        }

        mListContainer = view.findViewById(R.id.ghostty_sessions_list_container);
        mCountView = view.findViewById(R.id.ghostty_sessions_count);

        view.findViewById(R.id.ghostty_sessions_btn_new).setOnClickListener(v -> {
            mDialog.dismiss();
            mSessionClient.addNewSession(false, null);
        });

        view.findViewById(R.id.ghostty_sessions_btn_keyboard).setOnClickListener(v -> {
            mDialog.dismiss();
            if (mViewClient != null) {
                mViewClient.onToggleSoftKeyboardRequest();
            } else {
                KeyboardUtils.toggleSoftKeyboard(mActivity);
            }
        });

        view.findViewById(R.id.ghostty_sessions_btn_settings).setOnClickListener(v -> {
            mDialog.dismiss();
            new GhosttySettingsBottomSheetDialog(mActivity, mSessionClient::checkForFontAndColors).show();
        });

        populateSessions();
    }

    public void show() {
        if (!mActivity.isFinishing()) {
            mDialog.show();
        }
    }

    private void populateSessions() {
        mListContainer.removeAllViews();
        TermuxService service = mActivity.getTermuxService();
        if (service == null) {
            mCountView.setText("0 active");
            return;
        }

        List<TermuxSession> sessions = service.getTermuxSessions();
        TerminalSession current = mActivity.getCurrentSession();
        mCountView.setText(sessions.size() + " active");

        float dp = mActivity.getResources().getDisplayMetrics().density;
        for (int i = 0; i < sessions.size(); i++) {
            final TermuxSession ts = sessions.get(i);
            final TerminalSession term = ts.getTerminalSession();
            boolean isActive = (term == current);
            mListContainer.addView(createSessionCard(term, i + 1, isActive, dp));
        }
    }

    @NonNull
    private View createSessionCard(@NonNull final TerminalSession session, int index, boolean active, float dp) {
        LinearLayout card = new LinearLayout(mActivity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(10 * dp), Math.round(12 * dp));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12 * dp);
        bg.setColor(active ? 0xFF232836 : 0xFF1A1D24);
        bg.setStroke(Math.round((active ? 1.5f : 1f) * dp), active ? ACCENT_COLOR : 0xFF2E3440);
        card.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(8 * dp);
        card.setLayoutParams(lp);

        LinearLayout textCol = new LinearLayout(mActivity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(mActivity);
        String rawTitle = session.getTitle();
        titleView.setText(!TextUtils.isEmpty(rawTitle) ? rawTitle : "Session " + index);
        titleView.setTextColor(active ? 0xFFFFFFFF : 0xFFD8DEE9);
        titleView.setTextSize(14f);
        titleView.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        titleView.setSingleLine(true);
        textCol.addView(titleView);

        String cwd = shortenHome(session.getCwd());
        if (!TextUtils.isEmpty(cwd)) {
            TextView cwdView = new TextView(mActivity);
            cwdView.setText(cwd);
            cwdView.setTextColor(active ? ACCENT_COLOR : 0xFF8B95A7);
            cwdView.setTextSize(11.5f);
            cwdView.setTypeface(android.graphics.Typeface.MONOSPACE);
            cwdView.setSingleLine(true);
            textCol.addView(cwdView);
        }

        card.addView(textCol);

        // Close button (×)
        TextView closeBtn = new TextView(mActivity);
        closeBtn.setText("×");
        closeBtn.setTextColor(0xFF9AA5CE);
        closeBtn.setTextSize(20f);
        closeBtn.setGravity(Gravity.CENTER);
        int btnSize = Math.round(32 * dp);
        closeBtn.setLayoutParams(new LinearLayout.LayoutParams(btnSize, btnSize));
        closeBtn.setOnClickListener(v -> {
            session.finishIfRunning();
            populateSessions();
        });
        card.addView(closeBtn);

        card.setOnClickListener(v -> {
            mSessionClient.setCurrentSession(session);
            mDialog.dismiss();
        });

        card.setOnLongClickListener(v -> {
            mDialog.dismiss();
            mSessionClient.renameSession(session);
            return true;
        });

        return card;
    }

    @Nullable
    private static String shortenHome(@Nullable String path) {
        if (TextUtils.isEmpty(path)) return null;
        String home = TermuxConstants.TERMUX_HOME_DIR_PATH;
        if (!TextUtils.isEmpty(home) && path.startsWith(home)) {
            return "~" + path.substring(home.length());
        }
        return path;
    }
}
