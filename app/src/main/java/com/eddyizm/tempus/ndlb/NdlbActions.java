package com.eddyizm.tempus.ndlb;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.eddyizm.tempus.R;

/**
 * The row-action glyphs every ndlb screen shares: the round golden play button, the small grey
 * download icon and the grey preview play/pause.
 *
 * The owner sets these by eye (2026-12-20/21: "golden play button", "simple gray play button",
 * "simple download icon"), so they live in ONE place: the Discover rows, the Downloads tab and the
 * Remixes dialog all call these, and a change here moves all three. (Two copies drifted apart once
 * already on this fork — the audit rule is one helper, no duplicates.)
 */
public final class NdlbActions {
    private static final int GOLD_TOP = 0xFFF6D365;
    private static final int GOLD_BOT = 0xFFD99A1E;
    private static final int GOLD_INK = 0xFF241A00;
    /** Neutral grey for the download icon and the preview play/pause (the gold ▶ is the accent). */
    public static final int NEUTRAL_INK = 0xFF9AA0A6;

    private NdlbActions() {
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** Round golden play button background: the desktop library play button's gradient. */
    private static GradientDrawable goldBg(Context ctx) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{GOLD_TOP, GOLD_BOT});
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(dp(ctx, 1), GOLD_BOT);
        int s = dp(ctx, 28);
        g.setSize(s, s);
        return g;
    }

    /**
     * Paint an action TextView as the golden round play button.
     *
     * The triangle is the app's own ic_play vector tinted dark: the "▶" character renders as a
     * colour emoji on Android (blue square) and sat on the gold circle like a sticker. setBounds +
     * setCompoundDrawables (not ...WithIntrinsicBounds) is what honours the 14dp size.
     */
    public static void goldPlay(Context ctx, TextView act) {
        act.setTag("action");
        act.setBackground(goldBg(ctx));
        act.setAlpha(1f);
        act.setText("");
        act.setGravity(Gravity.CENTER);
        Drawable d = ctx.getDrawable(R.drawable.ic_play);
        if (d != null) {
            int s = dp(ctx, 14);
            d = d.mutate();
            d.setTint(GOLD_INK);
            d.setBounds(0, 0, s, s);
        }
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(d, null, null, null);
        act.setMinWidth(dp(ctx, 32));
        act.setMinHeight(dp(ctx, 32));
        act.setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4));
        act.setContentDescription(ctx.getString(R.string.ndlb_play));
    }

    /** ic_download in neutral grey, 22dp. */
    public static Drawable dlDrawable(Context ctx) {
        return glyph(ctx, R.drawable.ic_download, 22, NEUTRAL_INK);
    }

    /** The Fetch action as a small grey download icon instead of the word. */
    public static void dlIcon(Context ctx, TextView act) {
        act.setTag("action");
        act.setBackground(null);
        act.setAlpha(1f);
        act.setEnabled(true);
        act.setText("");
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(dlDrawable(ctx), null, null, null);
        act.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 4), dp(ctx, 6));
        act.setContentDescription(ctx.getString(R.string.ndlb_fetch));
    }

    /**
     * The 3-dot overflow that opens the app's track menu (SongBottomSheetDialog: instant mix, play
     * next, add to queue, rate, download, playlists, go to album/artist, and the fork's Remixes /
     * DJ sets / Gigs rows). It sits to the RIGHT of the golden play button on every ndlb row that
     * is in the library (owner, 2026-12-22: "we want that menu openable everywhere we have golden
     * play button ... sit there on right of it").
     */
    public static TextView menuButton(Context ctx, @Nullable final String songId,
                                      final String artist, final String title) {
        TextView m = new TextView(ctx);
        m.setTag("action");
        m.setBackground(null);
        m.setEnabled(true);
        m.setAlpha(1f);
        m.setText("");
        m.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        m.setCompoundDrawables(glyph(ctx, R.drawable.ic_more_vert, 20, NEUTRAL_INK), null, null, null);
        m.setPadding(dp(ctx, 6), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
        m.setContentDescription(ctx.getString(R.string.ndlb_track_menu));
        m.setOnClickListener(v -> NdlbPlay.openMenu(ctx, songId, artist, title));
        return m;
    }

    /**
     * A small grey refresh glyph for a section header (a manual reload: the rail's "More like …"
     * header calls it to force a fresh fetch).
     */
    public static void reloadButton(Context ctx, TextView act) {
        act.setTag("action");
        act.setEnabled(true);
        act.setAlpha(1f);
        act.setText("");
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(glyph(ctx, R.drawable.ic_refresh, 18, NEUTRAL_INK), null, null, null);
        act.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 4), dp(ctx, 6));
        act.setContentDescription(ctx.getString(R.string.ndlb_refresh));
    }

    /** The preview toggle at rest: a simple grey play triangle. */
    public static void previewPlay(Context ctx, TextView act) {
        act.setTag("action");
        act.setEnabled(true);
        act.setAlpha(1f);
        act.setText("");
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(glyph(ctx, R.drawable.ic_play, 20, NEUTRAL_INK), null, null, null);
        act.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
        act.setContentDescription(ctx.getString(R.string.ndlb_preview));
    }

    /** While its preview sounds: the same grey, a pause glyph. */
    public static void previewPause(Context ctx, TextView act) {
        act.setTag("action");
        act.setEnabled(true);
        act.setAlpha(1f);
        act.setText("");
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(glyph(ctx, R.drawable.ic_pause, 20, NEUTRAL_INK), null, null, null);
        act.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
        act.setContentDescription(ctx.getString(R.string.ndlb_preview_stop));
    }

    /** A vector tinted + bounded to the given dp box (setCompoundDrawables honours the bounds). */
    private static Drawable glyph(Context ctx, int res, int sizeDp, int tint) {
        Drawable d = ctx.getDrawable(res);
        if (d != null) {
            int s = dp(ctx, sizeDp);
            d = d.mutate();
            d.setTint(tint);
            d.setBounds(0, 0, s, s);
        }
        return d;
    }

    /** In flight, no word yet (the POST has not answered): the icon + "…", dimmed. */
    public static void fetching(Context ctx, TextView act) {
        fetching(ctx, act, null);
    }

    /**
     * In flight: the download icon stays and the LANE'S OWN STATUS WORD sits beside it — queued /
     * searching / downloading — dimmed. One renderer for every screen that shows a row for the
     * track (NdlbFetches drives it), so the same job reads the same on the charts, the artist page
     * and the Remixes dialog, and coming back to a screen shows the live state, not a fresh button.
     */
    public static void fetching(Context ctx, TextView act, @Nullable String status) {
        act.setTag("action");
        act.setEnabled(false);
        act.setAlpha(0.5f);
        act.setTextSize(12f);
        act.setMaxLines(1);
        act.setEllipsize(TextUtils.TruncateAt.END);
        String label = fetchLabel(ctx, status);
        act.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        act.setCompoundDrawables(glyph(ctx, R.drawable.ic_download, 18, NEUTRAL_INK), null, null, null);
        act.setText(label);
        act.setContentDescription(label);
    }

    /** "queued" -> "Queued…"; the lane's own word, so the row says what is really happening. */
    public static String fetchLabel(Context ctx, @Nullable String status) {
        if (status == null || status.isEmpty()) return ctx.getString(R.string.ndlb_state_fetching);
        switch (status) {
            case "queued":
                return ctx.getString(R.string.ndlb_state_queued);
            case "searching":
                return ctx.getString(R.string.ndlb_state_searching);
            case "downloading":
                return ctx.getString(R.string.ndlb_state_downloading);
            default:
                return status.substring(0, 1).toUpperCase(java.util.Locale.US)
                        + status.substring(1) + "…";
        }
    }

    /** Back to the download icon (fetch failed, timed out or the job vanished). */
    public static void resetDl(Context ctx, TextView act) {
        dlIcon(ctx, act);
    }
}
