package com.eddyizm.tempus.ndlb;

/**
 * One-shot hand-off from anywhere in the app (the track menu's "DJ sets" / "Gigs" rows) to the
 * Discover tab's own pages, which own the search boxes.
 *
 * The Discover tab registers itself while its view exists. If it is alive (the user is on it) the
 * request runs at once; if it is not (the menu came from Home, Library or the player), the request
 * is remembered until the newly opened Discover view attaches and takes it.
 */
public final class NdlbDeepLink {
    public static final String PAGE_DJSETS = "djsets";
    public static final String PAGE_GIGS = "gigs";

    /** The Discover tab's side of the hand-off. */
    public interface Sink {
        void open(String page, String query);
    }

    private static volatile Sink sink;
    private static String pendingPage;
    private static String pendingQuery;

    private NdlbDeepLink() {
    }

    /** The Discover view exists now: take any request that was waiting for it. */
    public static synchronized void attach(Sink s) {
        if (s == null) return;
        sink = s;
        if (pendingPage != null) {
            String p = pendingPage;
            String q = pendingQuery;
            pendingPage = null;
            pendingQuery = null;
            s.open(p, q);
        }
    }

    public static synchronized void detach(Sink s) {
        if (s != null && sink == s) sink = null;
    }

    /**
     * Ask for a Discover page with a search query. Returns true when the Discover tab is on
     * screen and took it (nothing to navigate then); false when the caller has to open the tab.
     */
    public static synchronized boolean request(String page, String query) {
        if (page == null) return false;
        Sink s = sink;
        if (s != null) {
            s.open(page, query == null ? "" : query);
            return true;
        }
        pendingPage = page;
        pendingQuery = query == null ? "" : query;
        return false;
    }
}
