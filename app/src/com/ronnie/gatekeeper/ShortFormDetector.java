package com.ronnie.gatekeeper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure marker-matching for "is the user inside Reels/Shorts right
 * now?", fed a lightweight snapshot of the guarded app's view
 * structure (view IDs, class names, visibility, selected state,
 * and content descriptions that mention reels/shorts/clips —
 * never text content).
 *
 * v3.5 detection, informed by how working Reels/Shorts blockers
 * do it (RealFeed, Scrolless, HALT, Brainrot):
 *  - FLAG_REPORT_VIEW_IDS must be set on the service or
 *    viewIdResourceName is always null and nothing is detected.
 *    (That flag was missing before v3.5 — the detector was blind.)
 *  - ONLY VISIBLE nodes count. Instagram/YouTube keep previous
 *    tab fragments alive in the hierarchy, so the same clips_*
 *    IDs exist in the feed and DMs; visibility is the signal.
 *  - STRONG markers are viewer/player-specific IDs
 *    (clips_viewer_view_pager, reel_player_page_container, ...).
 *    One visible hit = inside.
 *  - TAB-SELECTED: the Reels/Shorts bottom-nav tab in selected
 *    state means that tab is the current surface.
 *  - MEDIUM markers are generic clips/reel/shorts IDs: 3+
 *    distinct, visible, outside tray/shelf/nav containers.
 *  - Instagram STORIES use reel_viewer_* IDs — those are
 *    explicitly excluded so stories never flag.
 *  - PROFILE / CHANNEL surfaces never flag (v4.1): a profile
 *    page is full of clips_* grid/tab markers and its own
 *    Reels tab can be the selected one, which false-flagged
 *    profiles in Message/Story + Post/create sessions and made profiles
 *    unreachable. Only viewer/player-specific markers flag
 *    there — i.e. actually opening a Reel from the profile
 *    grid still blocks, browsing the profile never does.
 *  - PREVIEW / PEEK: the small preview window where a Reel
 *    actually plays is watching Reels, so it blocks like the
 *    viewer. Detection is state-based, never gesture-based:
 *    a long-press only triggers a scan, it is never evidence.
 *    The preview state itself must be present — either a
 *    separate small window holding playing media (video surface
 *    + audio/mute), or a preview container subtree holding
 *    clips media / playing media. Signals pooled across a
 *    full-screen feed (like/share, mute, audio attribution,
 *    video surface, menu IDs from different posts) never flag:
 *    feed/search/profile browsing is not the viewer.
 *
 * Instagram/YouTube UI updates can rename IDs, so the lists are
 * deliberately broad and easy to extend. Gate-level budgets remain
 * the enforcement backbone if detection ever goes blind.
 */
final class ShortFormDetector {

    /** Snapshot node: structure only, no text content, ever. */
    static final class Node {
        final String viewId;      // resource name or ""
        final String className;   // or ""
        final String contentDesc; // only kept if it mentions short-form
        final boolean visible;    // isVisibleToUser at snapshot time
        final boolean selected;   // isSelected (bottom-nav tab state)
        boolean focused;          // isFocused (search input)
        // Bounds as fractions of the screen (-1 = unknown).
        // The long-press preview is an inset card inside a
        // full-screen window: its playing surface is narrower
        // than the screen and offset from the top, unlike
        // full-bleed feed video. Geometry is state, not gesture.
        float wFrac = -1, hFrac = -1, topFrac = -1;
        final List<Node> children = new ArrayList<>();

        Node(String viewId, String className, String contentDesc) {
            this(viewId, className, contentDesc, true, false);
        }

        Node(String viewId, String className, String contentDesc,
             boolean visible, boolean selected) {
            this.viewId = viewId == null ? "" : viewId;
            this.className = className == null ? "" : className;
            this.contentDesc = contentDesc == null ? "" : contentDesc;
            this.visible = visible;
            this.selected = selected;
        }

        Node add(Node child) { children.add(child); return this; }
    }

    /** Scan outcome plus Search-surface geometry for the cover. */
    static final class Result {
        final int verdict;        // 1 inside, 0 not, -1 unknown
        final boolean searchGrid; // Explore grid: cover it
        final boolean searchSurface;
        final boolean searchResults;
        final boolean searchFocused;
        final boolean allowedSurface; // profile/feed/post/DM/...
        final boolean searchResultsContent; // results grid of posts/Reels
        final float coverTopFrac; // 0 = full cover; >0 = below IDs
        final float searchBarBottomFrac; // -1 unknown
        final float navTopFrac;          // -1 unknown
        Result(int verdict, boolean searchGrid,
               float searchBarBottomFrac, float navTopFrac) {
            this(verdict, searchGrid, false, false, false, false,
                    searchBarBottomFrac, navTopFrac);
        }
        Result(int verdict, boolean searchGrid,
               boolean searchSurface, boolean searchResults,
               boolean searchFocused, float searchBarBottomFrac,
               float navTopFrac) {
            this(verdict, searchGrid, searchSurface, searchResults,
                    searchFocused, false, searchBarBottomFrac,
                    navTopFrac);
        }
        Result(int verdict, boolean searchGrid,
               boolean searchSurface, boolean searchResults,
               boolean searchFocused, boolean allowedSurface,
               boolean searchResultsContent, float coverTopFrac,
               float searchBarBottomFrac, float navTopFrac) {
            this.verdict = verdict;
            this.searchGrid = searchGrid;
            this.searchSurface = searchSurface;
            this.searchResults = searchResults;
            this.searchFocused = searchFocused;
            this.allowedSurface = allowedSurface;
            this.searchResultsContent = searchResultsContent;
            this.coverTopFrac = coverTopFrac;
            this.searchBarBottomFrac = searchBarBottomFrac;
            this.navTopFrac = navTopFrac;
        }
        Result(int verdict, boolean searchGrid,
               boolean searchSurface, boolean searchResults,
               boolean searchFocused, boolean allowedSurface,
               float searchBarBottomFrac, float navTopFrac) {
            this.verdict = verdict;
            this.searchGrid = searchGrid;
            this.searchSurface = searchSurface;
            this.searchResults = searchResults;
            this.searchFocused = searchFocused;
            this.allowedSurface = allowedSurface;
            this.searchResultsContent = false;
            this.coverTopFrac = 0f;
            this.searchBarBottomFrac = searchBarBottomFrac;
            this.navTopFrac = navTopFrac;
        }
    }

    static final int MAX_NODES = 1100;
    static final int MAX_DEPTH = 24;
    /** Below this many visible nodes a scan proves nothing. */
    static final int MIN_CONCLUSIVE_NODES = 12;

    // Viewer/player-specific ID fragments. One visible hit = inside.
    private static final String[][] STRONG_ID = {
            {   // Instagram Reels (Clips) viewer
                "clips_viewer", "clip_viewer", "reels_viewer",
                "clips_video_container", "clips_viewer_media",
                "clips_swipe_refresh", "reels_viewer_root",
                "clips_pager", "reels_pager", "clips_swipe",
                // Preview/peek IDs are NOT strong on their own:
                // they are handled as preview-container state in
                // scan(), so feed/grid lookalikes cannot flag.
                // NOTE: clips_action/caption/music/profile/like/
                // comment/share/toolbar/header/controls/progress/
                // overlay are deliberately NOT strong: variants of
                // them appear on profile grids and post surfaces.
                // They still count as medium evidence (3+ distinct).
            },
            {   // YouTube Shorts player
                "reel_player_page_container", "shorts_player",
                "shorts_video_cell", "shorts_container",
                "shorts_pager", "shorts_recycler", "reel_player",
                "reel_recycler", "shorts_video",
                "shorts_scrubber", "shorts_watch", "reel_watch",
                // shorts_action/caption/toolbar/header/like/
                // comment/share/controls/overlay likewise demoted
                // to medium: channel grids carry lookalikes.
            },
    };

    // Class-name fragments (letters only, lowercased) that only the
    // viewer/player surfaces use.
    private static final String[][] STRONG_CLASS = {
            {"clipsviewer", "reelsviewer", "clipsfragment",
             "clipviewer"},
            {"shortsplayer", "reelplayer", "shortsfragment",
             "reelwatchfragment", "shortswatch"},
    };

    // Generic short-form ID fragments: need 3+ distinct visible,
    // outside excluded containers.
    private static final String[][] MEDIUM_ID = {
            {"clips", "reels"},
            {"shorts", "reel"},
    };

    // Containers whose short-form children are entry points, not the
    // viewer: nav bars, tabs, feed trays, home/watch shelves.
    private static final String[] EXCLUDED_CONTAINER = {
            "tray", "shelf", "bottom_bar", "bottombar", "tab_bar",
            "navigation", "entry", "header_carousel", "carousel",
            "grid", "thumbnail", "preview", "search_results",
            "explore", "direct_inbox", "inbox",
            "profile", "channel",
    };

    // Preview/peek dialog containers. The container alone proves
    // nothing (post/photo previews use it too); clips/reels media
    // or playing media INSIDE its subtree means a Reel is playing
    // in the small window. "preview" also stays in
    // EXCLUDED_CONTAINER so grid thumbnails under it never count
    // as medium evidence — only the combo below flags.
    private static final String[] PREVIEW_CONTAINER_ID = {
            "preview", "peek", "contextual", "media_context",
            "context_menu", "preview_menu", "peek_menu",
    };
    private static final String[] PREVIEW_CONTAINER_CLASS = {
            "peek", "previewdialog", "mediapreview", "previewview",
            "contextmenu", "contextualpreview",
    };
    // Playing-media signals inside a preview. A photo preview has
    // none of these; a playing Reel has a video surface and an
    // audio/mute control.
    private static final String[] AUDIO_ID = {
            "mute", "audio", "sound_on", "sound_off", "volume",
    };
    private static final String[] VIDEO_ID = {
            "video_container", "video_player", "media_video",
            "video_view", "player_container", "video_surface",
    };
    private static final String[] VIDEO_CLASS = {
            "surfaceview", "textureview", "videoview",
            "exoplayer", "playerview",
    };
    // Grid/entry-point lookalikes that must never flag, even
    // inside a preview container or with a preview-flavoured ID.
    private static final String[] THUMBNAIL_ID = {
            "thumbnail", "grid", "view_count", "play_count",
    };

    // Instagram Stories live under reel_viewer_* / story_* — never
    // short-form. A node matching these is ignored entirely.
    private static final String[] STORY_ID = {
            "reel_viewer", "story_viewer", "stories_viewer",
            "story_tray", "stories_tray",
    };

    // Browsing surfaces (feed / search / explore / home): full of
    // short-form entry points and playing feed videos. Weak and
    // medium evidence is suppressed there; only the actual
    // viewer/player or a real preview state flags.
    private static final String[][] BROWSE_ID = {
            {"feed_timeline", "feed_container", "feed_list",
             "home_feed", "following_feed", "feed_fragment",
             "search_results", "explore_grid", "explore_container",
             "explore_fragment", "discover_grid", "search_fragment"},
            {"home_container", "browse_container", "search_results",
             "watch_container", "home_fragment", "browse_fragment"},
    };
    // Ancestors that make a nested "preview" a feed/grid item,
    // not the preview surface.
    private static final String[] BROWSE_ANCESTOR = {
            "feed", "timeline", "search_results", "explore",
            "grid", "thumbnail", "tray", "shelf", "profile",
            "channel", "direct_inbox", "inbox",
    };

    // Search/Explore SURFACE (not the bottom-nav tab, whose
    // icon is visible on every main surface): a visible search
    // bar / results / explore grid means browsing. Search never
    // blocks: viewer, tab and medium evidence are all suppressed
    // there; only a real preview state over it flags.
    private static final String[] SEARCH_SURFACE_ID = {
            "search_bar", "search_edit", "search_input",
            "search_results", "search_fragment", "search_container",
            "search_header", "action_bar_search", "explore_grid",
            "explore_container", "explore_fragment", "discover_grid",
            "discover_container", "explore_header",
    };
    private static final String[] SEARCH_SURFACE_CLASS = {
            "searchfragment", "explorefragment", "discoverfragment",
            "searchactivity", "exploreactivity",
    };
    // Positive Explore-tab evidence. The Search bottom-nav tab
    // stays SELECTED while a profile/post opened from search is
    // on screen, so selected-tab alone must never mean Explore:
    // that is exactly how profiles got covered. Explore needs
    // its own grid/container, or a top search bar + selected
    // tab + grid cells, and no allowed-surface veto below.
    private static final String[] EXPLORE_ID = {
            "explore_grid", "explore_container", "explore_fragment",
            "explore_header", "discover_grid", "discover_container",
            "discover_fragment", "search_explore", "explore_recycler",
            "explore_list",
    };
    private static final String[] EXPLORE_CLASS = {
            "explorefragment", "discoverfragment",
            "exploreactivity", "discoveractivity",
    };
    // Allowed surfaces that veto the Search cover outright, even
    // with stale search/explore markers or a selected Search tab
    // still in the tree: profile, post detail, feed, DMs, create.
    // Opening a Reel from any of them still flags via the viewer
    // / preview rules, which run before this veto.
    private static final String[] ALLOWED_SURFACE_ID = {
            "direct_inbox", "direct_thread", "direct_container",
            "inbox_container", "thread_container",
            "creation_container", "camera_container",
            "gallery_container", "media_creation",
            "post_detail", "media_detail", "comment_composer",
            "comments_container", "comment_container",
            "feed_timeline", "feed_container", "feed_fragment",
            "home_feed",
    };
    private static final String[] ALLOWED_SURFACE_CLASS = {
            "directinbox", "directthread", "creationfragment",
            "camerafragment", "galleryfragment", "feedfragment",
            "commentsfragment", "mediadetail",
    };
    // Ancestors that make a viewer marker a stale/entry fragment
    // (inside the Explore grid, a grid, tray or shelf), not the
    // opened viewer. Profile/feed ancestors are NOT here: a Reel
    // opened from a profile must still flag.
    private static final String[] STALE_VIEWER_ANCESTOR = {
            "explore", "search_results", "grid", "thumbnail",
            "tray", "shelf",
    };
    // Bottom-nav tabs: present while browsing the feed, absent
    // under a preview card. Used only to tell a feed post from
    // a preview card with the same action icons.
    private static final String[] NAV_TAB_DESC = {
            "home", "search", "reels", "profile", "create",
    };
    private static final String[] NAV_CONTAINER_ID = {
            "bottom_bar", "bottombar", "tab_bar", "navigation_bar",
    };
    // Preview action-menu items (content descriptions).
    private static final String[] MENU_ACTION = {
            "like", "comment", "repost", "share", "report",
            "view profile",
    };

    // Profile (IG) / channel (YT) surface markers. A visible hit
    // means he is browsing a profile/channel: weak evidence
    // (medium IDs, selected Reels/Shorts tab, descriptions) is
    // suppressed there; only viewer/player markers flag.
    private static final String[][] PROFILE_ID = {
            {"profile_header", "profile_tab", "profile_grid",
             "profile_media", "profile_avatar", "profile_picture",
             "profile_username", "profile_bio", "profile_follow",
             "follow_button", "following_button", "edit_profile",
             "profile_stats", "profile_highlights", "user_profile",
             "profile_container", "profile_fragment",
             "profile_action_bar", "profile_top_bar",
             "profile_name", "profile_title", "profile_info",
             "profile_detail", "profile_content",
             "profile_recycler", "profile_list", "profile_page",
             "profile_screen", "user_detail", "account_detail",
             "followers_count", "following_count", "posts_count",
             "media_count", "highlight_tray", "story_highlights",
             "bio_text", "username_text", "header_avatar"},
            {"channel_header", "channel_tab", "channel_name",
             "channel_avatar", "channel_grid", "channel_container",
             "channel_fragment", "channel_banner", "channel_about",
             "subscribe_button", "channel_action_bar"},
    };
    private static final String[][] PROFILE_CLASS = {
            {"profilefragment", "userprofile", "profileactivity"},
            {"channelfragment", "channelactivity", "browsechannel"},
    };

    private ShortFormDetector() {}

    /** Viewer/player-specific marker; snapshot can stop early. */
    static boolean isStrongMarker(int app, String viewId,
                                  String className) {
        String id = idSuffix(viewId == null ? "" : viewId);
        if (containsAny(id, THUMBNAIL_ID)) return false;
        if (app == Prefs.APP_INSTAGRAM
                && containsAny(id, STORY_ID)) return false;
        return containsAny(id, STRONG_ID[app])
                || containsAny(lettersOnly(
                        className == null ? "" : className),
                        STRONG_CLASS[app]);
    }

    private static String idSuffix(String viewId) {
        String s = viewId.toLowerCase(Locale.US);
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    private static String lettersOnly(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (c >= 'a' && c <= 'z') b.append(c);
        }
        return b.toString();
    }

    private static boolean containsAny(String s, String[] fragments) {
        for (String f : fragments) if (s.contains(f)) return true;
        return false;
    }

    /**
     * Bottom-nav tab in selected state = that surface is current.
     * Instagram: clips_tab / "Reels" tab. YouTube: Shorts pivot/tab.
     */
    private static boolean isSelectedShortFormTab(int app, String id,
                                                 String desc) {
        // ID-based only: a selected node whose description is
        // merely "Reels"/"Shorts" is just as likely the profile /
        // channel tab, which must never flag (v4.1).
        if (app == 0) { // Instagram
            return id.contains("clips_tab") || id.contains("reels_tab");
        }
        return id.contains("shorts")
                && (id.contains("tab") || id.contains("pivot")
                        || id.contains("bottom"));
    }

    private static final class Frame {
        final Node node;
        final int depth;
        final boolean excluded;
        final boolean preview; // inside a preview/peek container
        final boolean browse;  // inside a feed/grid/profile ancestor
        final boolean staleViewer; // inside grid/explore/tray ancestor
        final boolean ancestorVisible;
        Frame(Node node, int depth, boolean excluded,
              boolean preview, boolean browse) {
            this(node, depth, excluded, preview, browse, true, false);
        }
        Frame(Node node, int depth, boolean excluded,
              boolean preview, boolean browse,
              boolean ancestorVisible) {
            this(node, depth, excluded, preview, browse,
                    ancestorVisible, false);
        }
        Frame(Node node, int depth, boolean excluded,
              boolean preview, boolean browse,
              boolean ancestorVisible, boolean staleViewer) {
            this.node = node;
            this.depth = depth;
            this.excluded = excluded;
            this.preview = preview;
            this.browse = browse;
            this.ancestorVisible = ancestorVisible;
            this.staleViewer = staleViewer;
        }
    }

    /**
     * Scan a full-screen window snapshot.
     *
     * @return 1 = inside Reels/Shorts, 0 = conclusively not,
     *         -1 = inconclusive (tree too small to judge; caller
     *         should keep its previous belief).
     */
    static int scan(int app, Node root) {
        return scan(app, root, false);
    }

    /**
     * State-based scan. {@code smallWindow} means this snapshot is
     * a separate window materially smaller than the screen — the
     * preview surface. Playing media (video surface + audio/mute)
     * inside such a window is the preview state and flags. In a
     * full-screen window the same signals are ordinary feed
     * playback and never flag on their own; only viewer/player
     * markers, a preview-container subtree, the selected
     * Reels/Shorts tab, or 3+ medium markers outside browsing
     * surfaces flag there. No gesture or timing input exists in
     * this API: a long-press can only trigger a scan, never
     * lower the evidence bar.
     */
    static int scan(int app, Node root, boolean smallWindow) {
        return scanResult(app, root, smallWindow).verdict;
    }

    static Result scanResult(int app, Node root, boolean smallWindow) {
        if (root == null) return new Result(-1, false, -1, -1);
        Set<String> mediumIds = new HashSet<>();
        int visited = 0;
        int visibleVisited = 0;
        boolean viewerStrong = false;
        boolean tabSelected = false;
        boolean profileSurface = false;
        boolean browseSurface = false;
        boolean searchSurface = false;
        boolean searchResults = false;
        boolean searchFocused = false;
        boolean searchTabSelected = false;
        boolean exploreEvidence = false;
        boolean searchBarEvidence = false;
        boolean gridCellEvidence = false;
        boolean allowedSurface = false;
        boolean strongAllowedSurface = false;
        boolean resultsContentEvidence = false;
        float resultsContentTopFrac = -1;
        boolean viewerStrongReal = false;
        float searchBarBottomFrac = -1;
        float navTopFrac = -1;
        boolean navContainer = false;
        Set<String> navTabs = new HashSet<>();
        boolean storySurface = false;
        boolean storyViewer = false; // actually watching a story
        // Preview-container subtree state (full-screen windows).
        boolean previewClips = false;
        boolean previewClipsId = false;
        boolean previewVideo = false;
        boolean previewAudio = false;
        // Small-window state: nodes in a preview window can be
        // reported not-visible under its action menu, so playing
        // signals count regardless of visibility there — and
        // only there. A full-screen feed never gets this.
        boolean winVideo = false;
        boolean winAudio = false;
        // Full-screen preview-card state (inset card + menu).
        boolean cardVideo = false;
        boolean playingSurface = false;
        boolean audioAny = false;
        Set<String> menuActions = new HashSet<>();
        ArrayDeque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(root, 0, false, false, false));
        while (!stack.isEmpty() && visited < MAX_NODES) {
            Frame f = stack.pop();
            visited++;
            String id = idSuffix(f.node.viewId);
            String cls = lettersOnly(f.node.className);
            String desc = f.node.contentDesc.toLowerCase(Locale.US).trim();

            boolean excluded = f.excluded
                    || containsAny(id, EXCLUDED_CONTAINER);
            boolean browseAncestor = f.browse
                    || containsAny(id, BROWSE_ANCESTOR);
            boolean staleViewerAncestor = f.staleViewer
                    || containsAny(id, STALE_VIEWER_ANCESTOR);
            // A preview CONTAINER holds the preview; a leaf
            // thumbnail whose ID merely contains "preview"
            // (grid image_preview cells) is an entry point.
            boolean previewLeaf = cls.endsWith("imageview")
                    || cls.endsWith("textview")
                    || cls.endsWith("button")
                    || containsAny(id, THUMBNAIL_ID)
                    || id.contains("image_preview");
            boolean previewContainerNode =
                    app == Prefs.APP_INSTAGRAM && !previewLeaf
                            && (containsAny(id, PREVIEW_CONTAINER_ID)
                                    || containsAny(cls,
                                            PREVIEW_CONTAINER_CLASS));
            // A preview container nested inside the feed/grid is a
            // feed item, not the preview surface.
            boolean previewHere = f.preview
                    || (previewContainerNode && !f.browse);

            if (app == Prefs.APP_INSTAGRAM && smallWindow) {
                if (containsAny(id, VIDEO_ID)
                        || containsAny(cls, VIDEO_CLASS)) {
                    winVideo = true;
                }
                if (containsAny(id, AUDIO_ID)
                        || desc.contains("mute")
                        || desc.contains("original audio")) {
                    winAudio = true;
                }
                if (containsAny(id, STORY_ID)
                        || id.startsWith("story_")
                        || id.contains("_story_")) {
                    storySurface = true;
                }
            }

            // Effective visibility: Instagram keeps stale tab
            // fragments alive whose children still report
            // isVisibleToUser under a hidden ancestor (proven by
            // on-device captures). Those are not on screen and
            // must never flag Search/feed, nor suppress a real
            // preview. Small-window playing signals above keep
            // their exception: that window itself is the surface.
            boolean effVisible = f.node.visible && f.ancestorVisible;
            if (effVisible) {
                visibleVisited++;
                // Bottom-nav tabs sit on every main surface: a
                // profile_tab in the nav is NOT a profile page.
                // Counting it vetoed the Search cover outright.
                boolean navTab = id.equals("feed_tab")
                        || id.equals("search_tab")
                        || id.equals("clips_tab")
                        || id.equals("profile_tab")
                        || id.equals("direct_tab");
                if (!navTab
                        && (containsAny(id, PROFILE_ID[app])
                                || containsAny(cls,
                                        PROFILE_CLASS[app]))) {
                    profileSurface = true;
                }
                if (containsAny(id, BROWSE_ID[app])) {
                    browseSurface = true;
                }
                if (app == Prefs.APP_INSTAGRAM) {
                    if (!navTab && (profileSurface
                            || desc.equals("followers")
                            || desc.equals("edit profile")
                            || desc.equals("share profile")
                            || containsAny(id, ALLOWED_SURFACE_ID)
                            || containsAny(cls,
                                    ALLOWED_SURFACE_CLASS))) {
                        allowedSurface = true;
                        strongAllowedSurface = true;
                    } else if (desc.equals("follow")
                            || desc.equals("following")) {
                        // Weak only: the search-results account
                        // row has a Following button too, and its
                        // Reel/post grid below must stay covered.
                        allowedSurface = true;
                    }
                    if (containsAny(id, EXPLORE_ID)
                            || containsAny(cls, EXPLORE_CLASS)) {
                        exploreEvidence = true;
                    }
                    if (id.contains("image_preview")
                            || id.contains("grid_card")
                            || id.contains("grid_item")
                            || id.contains("grid_cell")
                            || id.contains("media_grid")) {
                        gridCellEvidence = true;
                    }
                    // Large content thumbnails below the search
                    // tabs/account row: the submitted-results
                    // ("For you") post/Reel grid. Small avatars
                    // and account rows never match this geometry.
                    boolean largeThumb = cls.endsWith("imageview")
                            && f.node.wFrac >= 0.28f
                            && f.node.hFrac >= 0.12f
                            && f.node.topFrac >= 0.15f;
                    if (largeThumb || (gridCellEvidence
                            && f.node.topFrac >= 0.15f
                            && f.node.hFrac >= 0.08f)) {
                        resultsContentEvidence = true;
                        if (f.node.topFrac > 0
                                && (resultsContentTopFrac < 0
                                        || f.node.topFrac
                                                < resultsContentTopFrac)) {
                            resultsContentTopFrac = f.node.topFrac;
                        }
                    }
                }
                if (app == Prefs.APP_INSTAGRAM
                        && (containsAny(id, SEARCH_SURFACE_ID)
                                || containsAny(cls,
                                        SEARCH_SURFACE_CLASS)
                                || (cls.contains("edittext")
                                        && desc.contains("search")))) {
                    // Raw marker only. The real Search/Explore
                    // surface is decided after the walk: a profile
                    // opened from search keeps the Search tab
                    // selected and may keep stale search markers,
                    // and must never be covered.
                    browseSurface = true;
                    if (id.contains("search_bar")
                            || id.contains("search_edit")
                            || id.contains("search_input")
                            || id.contains("action_bar_search")
                            || id.contains("search_header")
                            || (cls.contains("edittext")
                                    && desc.contains("search"))) {
                        searchBarEvidence = true;
                    }
                }
                if (app == Prefs.APP_INSTAGRAM) {
                    if (id.contains("search_results")
                            || id.contains("search_result_list")
                            || id.contains("search_suggestions")
                            || id.contains("recent_search")) {
                        searchResults = true;
                    }
                    boolean searchInput = id.contains("search_bar")
                            || id.contains("search_edit")
                            || id.contains("search_input")
                            || id.contains("action_bar_search")
                            || (cls.contains("edittext")
                                    && desc.contains("search"));
                    if (searchInput && f.node.focused) {
                        searchFocused = true;
                    }
                    if (searchInput && f.node.topFrac >= 0
                            && f.node.topFrac < 0.30f
                            && f.node.hFrac > 0
                            && f.node.hFrac < 0.20f) {
                        searchBarBottomFrac = Math.max(
                                searchBarBottomFrac,
                                f.node.topFrac + f.node.hFrac);
                    }
                    if ((id.equals("search_tab")
                            || desc.equals("search and explore"))
                            && f.node.selected) {
                        // Selected alone proves nothing: it stays
                        // selected under profiles/posts opened
                        // from search.
                        searchTabSelected = true;
                        browseSurface = true;
                    }
                    if ((containsAny(id, NAV_CONTAINER_ID)
                            || id.equals("feed_tab")
                            || id.equals("clips_tab")
                            || id.equals("search_tab")
                            || id.equals("profile_tab"))
                            && f.node.topFrac > 0.70f) {
                        navTopFrac = navTopFrac < 0
                                ? f.node.topFrac
                                : Math.min(navTopFrac, f.node.topFrac);
                    }
                }
                if (containsAny(id, NAV_CONTAINER_ID)) {
                    navContainer = true;
                }
                // Bottom-nav tab IDs are present on feed/search/
                // profile and covered/absent under a preview card.
                if (id.equals("feed_tab") || id.equals("clips_tab")
                        || id.equals("search_tab")
                        || id.equals("profile_tab")
                        || id.equals("direct_tab")) {
                    navTabs.add(id);
                }
                for (String t : NAV_TAB_DESC) {
                    if (desc.equals(t)) navTabs.add(t);
                }
                if (desc.equals("search and explore")) {
                    navTabs.add("search");
                }
                if (app == Prefs.APP_INSTAGRAM) {
                    for (String m : MENU_ACTION) {
                        if (desc.equals(m)
                                || desc.equals(m + " button")) {
                            menuActions.add(m);
                        }
                        // Action-bar icons may carry the signal in
                        // their view ID instead of a description.
                        if (!m.contains(" ") && id.contains(m)
                                && (id.contains("button")
                                        || id.contains("action")
                                        || id.contains("icon")
                                        || id.contains("_bar"))) {
                            menuActions.add(m);
                        }
                    }
                    if (containsAny(id, AUDIO_ID)
                            || desc.contains("mute")
                            || desc.contains("original audio")) {
                        audioAny = true;
                    }
                    boolean videoNode = containsAny(id, VIDEO_ID)
                            || containsAny(cls, VIDEO_CLASS)
                            || ((id.contains("media")
                                    || id.contains("clips")
                                    || id.contains("preview"))
                                    && f.node.wFrac >= 0.5f
                                    && f.node.hFrac >= 0.25f);
                    if (videoNode) playingSurface = true;
                    // Preview-card geometry, all variants: a
                    // large playing surface that is inset from
                    // the screen edges (full-width cards with a
                    // header/action bar included), near the top.
                    // Feed video is full-bleed with the bottom
                    // nav present; the nav check below separates
                    // the two when geometry alone cannot.
                    float w = f.node.wFrac, h = f.node.hFrac;
                    float top = f.node.topFrac;
                    // Compose-rendered preview surfaces can be a
                    // generic View with no ID/class signal. A
                    // large inset non-image surface is a card
                    // candidate; the menu+audio+no-nav combo
                    // below still decides, so a photo card (image
                    // surface, no audio) never flags.
                    boolean genericCardSurface = !videoNode
                            && !cls.endsWith("imageview")
                            && !cls.endsWith("textview")
                            && !cls.endsWith("button")
                            && !id.contains("image")
                            && !id.contains("photo")
                            && w >= 0.60f && h >= 0.40f;
                    if ((videoNode || genericCardSurface)
                            && w >= 0.60f && w <= 1.0f
                            && h >= 0.40f && h <= 0.92f
                            && top >= 0.015f && top <= 0.18f
                            && top + h <= 0.99f
                            && (w < 0.995f || top > 0.015f
                                    || top + h < 0.985f)) {
                        cardVideo = true;
                    }
                }
                boolean story = app == Prefs.APP_INSTAGRAM
                        && (containsAny(id, STORY_ID)
                                || id.startsWith("story_")
                                || id.contains("_story_")
                                || desc.startsWith("story")
                                || desc.contains("view story"));
                if (story) storySurface = true;
                if (app == Prefs.APP_INSTAGRAM
                        && (id.contains("reel_viewer")
                                || id.contains("story_viewer")
                                || id.contains("stories_viewer"))) {
                    storyViewer = true;
                }
                if (!story) {
                    boolean thumbnail = containsAny(id, THUMBNAIL_ID);
                    boolean descMarker = app == Prefs.APP_INSTAGRAM
                            ? desc.contains("reels player")
                                    || desc.startsWith("reel by")
                            : desc.contains("shorts player")
                                    || desc.contains("shorts video");
                    if (app == Prefs.APP_INSTAGRAM && previewHere
                            && !thumbnail) {
                        if (containsAny(id, MEDIUM_ID[app])) {
                            previewClips = true;
                            previewClipsId = true;
                        } else if (descMarker) {
                            previewClips = true;
                        }
                        if (containsAny(id, VIDEO_ID)
                                || containsAny(cls, VIDEO_CLASS)) {
                            previewVideo = true;
                        }
                        if (containsAny(id, AUDIO_ID)
                                || desc.contains("mute")
                                || desc.contains("original audio")) {
                            previewAudio = true;
                        }
                    }
                    if (!thumbnail
                            && (containsAny(id, STRONG_ID[app])
                                    || containsAny(cls,
                                            STRONG_CLASS[app]))) {
                        viewerStrong = true;
                        // A viewer marker nested in the Explore
                        // grid / a grid / tray is a stale fragment
                        // or entry point. Anywhere else (incl.
                        // opened from a profile) it is the viewer.
                        if (!staleViewerAncestor
                                && !containsAny(id,
                                        STALE_VIEWER_ANCESTOR)) {
                            viewerStrongReal = true;
                        }
                    }
                    if (f.node.selected
                            && isSelectedShortFormTab(app, id, desc)) {
                        tabSelected = true;
                    }
                    // Description markers alone never flag: "reel
                    // by ..." headers and Shorts shelf items carry
                    // them in the feed/home. They only count as
                    // preview-subtree evidence above.
                    if (!excluded && !id.isEmpty()
                            && containsAny(id, MEDIUM_ID[app])) {
                        mediumIds.add(id);
                    }
                }
            }
            if (f.depth < MAX_DEPTH) {
                for (int i = f.node.children.size() - 1; i >= 0; i--) {
                    stack.push(new Frame(f.node.children.get(i),
                            f.depth + 1, excluded, previewHere,
                            browseAncestor,
                            f.ancestorVisible && f.node.visible,
                            staleViewerAncestor));
                }
            }
        }
        // Decide the real Search/Explore surface now that every
        // marker is known. Allowed surfaces (profile/post/feed/
        // DM/create/story) veto it outright; Explore needs its
        // own evidence, never just a selected Search tab.
        if (storyViewer) {
            allowedSurface = true;
            strongAllowedSurface = true;
        }
        boolean searchResultsContent = false;
        float coverTopFrac = 0f;
        if (app == Prefs.APP_INSTAGRAM) {
            // Submitted search results showing a post/Reel grid
            // ("For you"): cover the content, keep IDs visible.
            // Account-only results (Accounts tab, suggestions)
            // have no content grid and stay fully usable.
            searchResultsContent = searchResults
                    && !searchFocused
                    && (resultsContentEvidence || gridCellEvidence)
                    && !strongAllowedSurface;
            if (searchResultsContent) {
                float top = resultsContentTopFrac > 0
                        ? resultsContentTopFrac - 0.01f : 0.25f;
                coverTopFrac = Math.max(0.16f,
                        Math.min(0.45f, top));
            }
            boolean exploreTab = !strongAllowedSurface
                    && (exploreEvidence
                            || searchResultsContent
                            || (searchBarEvidence
                                    && searchTabSelected)
                            || (searchTabSelected
                                    && gridCellEvidence)
                            || (searchBarEvidence
                                    && gridCellEvidence)
                            || (searchBarEvidence
                                    && searchResults)
                            || (searchBarEvidence
                                    && searchFocused));
            searchSurface = exploreTab;
            if (searchSurface) browseSurface = true;
        }
        // Watching a story is never blocked. The story viewer
        // surface (reel_viewer_*/story_viewer) wins over every
        // other signal in its tree; a story TRAY behind a Reel
        // preview is not story viewing and does not suppress it.
        if (storyViewer) {
            return result(visibleVisited >= MIN_CONCLUSIVE_NODES ? 0 : -1,
                    searchSurface, searchResults, searchFocused,
                    searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
        }
        if (app == Prefs.APP_INSTAGRAM) {
            // Preview surface present as its own small window with
            // media playing in it.
            if (smallWindow && winVideo && winAudio) return result(1,
                    searchSurface, searchResults, searchFocused,
                    searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
            // Preview surface present as a container subtree in a
            // full-screen window, holding clips media or playing
            // media. Photo previews (no playing media, no clips)
            // and feed items (browse ancestor) never reach here.
            if (previewClipsId || (previewClips && previewVideo)
                    || (previewVideo && previewAudio)) {
                return result(1, searchSurface, searchResults,
                        searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
            }
            // Preview action-menu variant: Like/Comment/Repost/
            // Share/Report list over a playing surface. Report
            // and Repost together only appear in that menu, so
            // this flags over search, feed and profile alike.
            // A photo preview has no playing surface.
            if ((playingSurface || (cardVideo && audioAny))
                    && menuActions.size() >= 4
                    && menuActions.contains("report")
                    && menuActions.contains("repost")) {
                return result(1, searchSurface, searchResults,
                        searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
            }
            // Preview action-bar variant: inset playing card +
            // Like/Comment/Share/Repost bar + audio, with no
            // bottom nav (the card covers it). Feed posts carry
            // the same icons but the bottom nav is present.
            boolean bottomNav = navContainer || navTabs.size() >= 3;
            if (cardVideo && menuActions.size() >= 3
                    && audioAny && !bottomNav) {
                return result(1, searchSurface, searchResults,
                        searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
            }
        }
        // The actual opened viewer/player flags anywhere,
        // including from a profile or Search. Only viewer
        // markers nested in a grid/explore/tray ancestor are
        // stale fragments; those never reach viewerStrongReal.
        if (viewerStrongReal) return result(1, searchSurface,
                searchResults, searchFocused, searchBarBottomFrac,
                navTopFrac, allowedSurface,
                searchResultsContent, coverTopFrac);
        // Search/Explore grid itself never gets the Reels popup
        // (it gets the Search cover in non-scrolling sessions);
        // stale fragments and grid markers are suppressed there.
        if (searchSurface) {
            return result(visibleVisited >= MIN_CONCLUSIVE_NODES ? 0 : -1,
                    searchSurface, searchResults, searchFocused,
                    searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
        }
        if (viewerStrong && !profileSurface && !browseSurface
                && !allowedSurface) {
            return result(1, searchSurface, searchResults,
                    searchFocused, searchBarBottomFrac, navTopFrac,
                    allowedSurface, searchResultsContent,
                    coverTopFrac);
        }
        // Browsing a profile/channel/feed/search surface never
        // flags on medium evidence or a selected tab: on a
        // profile the selected Reels tab is the profile's own
        // tab, and grids/trays/shelves/feed posts are entry
        // points, not the viewer.
        if (profileSurface || browseSurface || storySurface) {
            return result(visibleVisited >= MIN_CONCLUSIVE_NODES ? 0 : -1,
                    searchSurface, searchResults, searchFocused,
                    searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
        }
        if (tabSelected) return result(1, searchSurface,
                searchResults, searchFocused, searchBarBottomFrac,
                navTopFrac, allowedSurface,
                searchResultsContent, coverTopFrac);
        if (mediumIds.size() >= 3) return result(1, searchSurface,
                searchResults, searchFocused, searchBarBottomFrac,
                navTopFrac, allowedSurface,
                searchResultsContent, coverTopFrac);
        if (visibleVisited >= MIN_CONCLUSIVE_NODES) {
            return result(0, searchSurface, searchResults,
                    searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
        }
        // A completely scanned small window with a few visible
        // nodes and no playing media is conclusively not a
        // playing preview (e.g. a photo preview / share sheet).
        if (smallWindow && visited < MAX_NODES
                && visibleVisited >= 3) {
            return result(0, searchSurface, searchResults,
                    searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
        }
        return result(-1, searchSurface, searchResults,
                searchFocused, searchBarBottomFrac, navTopFrac, allowedSurface,
                    searchResultsContent, coverTopFrac);
    }

    private static Result result(int verdict, boolean searchSurface,
                                 boolean searchResults,
                                 boolean searchFocused,
                                 float searchBarBottomFrac,
                                 float navTopFrac,
                                 boolean allowedSurface,
                                 boolean searchResultsContent,
                                 float coverTopFrac) {
        // Cover the Explore grid and the submitted-results
        // content grid. Typing and account-only results stay
        // fully usable, allowed surfaces are never covered, and
        // a short-form verdict always wins over the cover. The
        // weak allowed signal (a Following button on the
        // results account row) must not exempt that grid; the
        // strong veto already kept real profiles out of
        // searchSurface above.
        boolean grid = verdict == 0 && searchSurface
                && !searchFocused
                && (!searchResults || searchResultsContent);
        return new Result(verdict, grid, searchSurface,
                searchResults, searchFocused, allowedSurface,
                searchResultsContent,
                grid ? coverTopFrac : 0f,
                searchBarBottomFrac, navTopFrac);
    }
}
