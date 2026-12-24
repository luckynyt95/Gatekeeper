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
 *  - LONG-PRESS PREVIEW / PEEK: long-pressing a Reel in
 *    Search/Explore (or a profile/DM grid) opens a small preview
 *    window where the Reel actually plays — that is watching
 *    Reels, so it blocks like the viewer. The preview state is
 *    recognised by structure, not one fragile ID: a preview/menu
 *    container plus playing-media signals (video surface,
 *    audio/mute control) flags. A plain post/photo preview
 *    (menu, but no playing media), story preview
 *    (reel_viewer_*), feed playback, and grid thumbnails never do.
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
                // Long-press preview/peek player (v1.10). The
                // thumbnail/grid guard in scan() keeps grid items
                // named e.g. clips_preview_thumbnail from flagging.
                "clips_preview", "reel_preview", "reels_preview",
                "clips_peek", "reels_peek", "peek_clips",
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
             "clipviewer", "clipspeek", "reelspeek", "peekclips"},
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

    // Long-press preview/peek dialog containers (v1.10). The
    // container alone proves nothing (post/photo previews use it
    // too); clips/reels media INSIDE it means a Reel is playing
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
    // Action-menu signals shown with the preview (Like / Share /
    // View profile / Repost). The menu alone proves nothing —
    // photo previews show it too — it only counts combined with
    // playing-media signals above.
    private static final String[] MENU_ID = {
            "context_menu", "preview_menu", "peek_menu",
            "media_menu", "action_menu", "options_menu",
            "menu_container", "menu_item", "view_profile",
            "repost",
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
             "profile_action_bar", "profile_top_bar"},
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
        Frame(Node node, int depth, boolean excluded,
              boolean preview) {
            this.node = node;
            this.depth = depth;
            this.excluded = excluded;
            this.preview = preview;
        }
    }

    /**
     * Scan a snapshot tree.
     *
     * @return 1 = inside Reels/Shorts, 0 = conclusively not,
     *         -1 = inconclusive (tree too small to judge; caller
     *         should keep its previous belief).
     */
    static int scan(int app, Node root) {
        return scan(app, root, false);
    }

    /**
     * @param previewWatch true shortly after a long-press inside
     *        Instagram: the small preview window is expected, so
     *        playing-media + action-menu structure in any window
     *        is enough even if the container IDs are unknown.
     */
    static int scan(int app, Node root, boolean previewWatch) {
        if (root == null) return -1;
        Set<String> mediumIds = new HashSet<>();
        int visited = 0;
        int visibleVisited = 0;
        boolean viewerStrong = false;  // viewer/player-specific
        boolean weakStrong = false;    // desc marker / selected tab
        boolean profileSurface = false;
        boolean storySurface = false;
        boolean previewContainer = false;
        boolean previewMenu = false;
        boolean audioControl = false;
        boolean videoSurface = false;
        boolean audioAttribution = false;
        Set<String> menuActions = new HashSet<>();
        // Signals from nodes not reported visible (the preview
        // card can sit under its action menu): only trusted
        // during a long-press preview watch.
        boolean anyAudio = false;
        boolean anyVideo = false;
        Set<String> anyMenuActions = new HashSet<>();
        ArrayDeque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(root, 0, false, false));
        while (!stack.isEmpty() && visited < MAX_NODES) {
            Frame f = stack.pop();
            visited++;
            String id = idSuffix(f.node.viewId);
            String cls = lettersOnly(f.node.className);
            String desc = f.node.contentDesc.toLowerCase(Locale.US).trim();

            boolean excluded = f.excluded
                    || containsAny(id, EXCLUDED_CONTAINER);

            if (app == Prefs.APP_INSTAGRAM) {
                if (containsAny(id, AUDIO_ID)
                        || desc.contains("mute")
                        || desc.contains("original audio")) {
                    anyAudio = true;
                }
                if (containsAny(id, VIDEO_ID)
                        || containsAny(cls, VIDEO_CLASS)) {
                    anyVideo = true;
                }
                for (String action : new String[]{"like", "share",
                        "view profile", "repost"}) {
                    if (desc.equals(action)) anyMenuActions.add(action);
                }
            }

            if (f.node.visible) {
                visibleVisited++;
                if (containsAny(id, PROFILE_ID[app])
                        || containsAny(cls, PROFILE_CLASS[app])) {
                    profileSurface = true;
                }
                // Stories exclusion is Instagram-only: YouTube has
                // no story surface, and its Shorts internals use
                // reel_* naming that must stay detectable.
                boolean story = app == Prefs.APP_INSTAGRAM
                        && (containsAny(id, STORY_ID)
                                || id.startsWith("story_")
                                || id.contains("_story_")
                                || desc.startsWith("story")
                                || desc.contains("view story"));
                if (story) storySurface = true;
                if (app == Prefs.APP_INSTAGRAM && !story) {
                    if (containsAny(id, PREVIEW_CONTAINER_ID)
                            || containsAny(cls,
                                    PREVIEW_CONTAINER_CLASS)) {
                        previewContainer = true;
                    }
                    if (containsAny(id, MENU_ID)
                            || desc.equals("view profile")
                            || desc.equals("repost")) {
                        previewMenu = true;
                    }
                    for (String action : new String[]{"like",
                            "share", "view profile", "repost"}) {
                        if (desc.equals(action)) {
                            menuActions.add(action);
                            previewMenu = true;
                        }
                    }
                    if (desc.contains("original audio")
                            || id.contains("audio_attribution")
                            || id.contains("music_attribution")
                            || id.contains("audio_track")) {
                        audioAttribution = true;
                    }
                    if (containsAny(id, AUDIO_ID)
                            || desc.contains("mute")
                            || desc.contains("original audio")) {
                        audioControl = true;
                    }
                    if (containsAny(id, VIDEO_ID)
                            || containsAny(cls, VIDEO_CLASS)) {
                        videoSurface = true;
                    }
                }
                if (!story) {
                    boolean descMarker = app == Prefs.APP_INSTAGRAM
                            ? desc.contains("reels player")
                                    || desc.startsWith("reel by")
                            : desc.contains("shorts player")
                                    || desc.contains("shorts video");
                    boolean thumbnail = containsAny(id, THUMBNAIL_ID);
                    // Long-press preview combo (v1.10, IG only):
                    // a preview/peek container holding clips/reels
                    // media = a Reel playing in the small window.
                    // Photo/post previews carry no clips markers
                    // and stay allowed; thumbnails never count.
                    boolean previewReel = app == Prefs.APP_INSTAGRAM
                            && f.preview && !thumbnail
                            && (containsAny(id, MEDIUM_ID[app])
                                    || descMarker);
                    if (previewReel
                            || (!thumbnail
                                    && (containsAny(id, STRONG_ID[app])
                                            || containsAny(cls,
                                                    STRONG_CLASS[app])))) {
                        viewerStrong = true;
                    } else if (descMarker
                            || (f.node.selected
                                    && isSelectedShortFormTab(app, id, desc))) {
                        weakStrong = true;
                    }
                    if (!excluded && !id.isEmpty()
                            && containsAny(id, MEDIUM_ID[app])) {
                        mediumIds.add(id);
                    }
                }
            }
            boolean preview = f.preview
                    || containsAny(id, PREVIEW_CONTAINER_ID)
                    || containsAny(cls, PREVIEW_CONTAINER_CLASS);
            if (f.depth < MAX_DEPTH) {
                for (int i = f.node.children.size() - 1; i >= 0; i--) {
                    stack.push(new Frame(f.node.children.get(i),
                            f.depth + 1, excluded, preview));
                }
            }
        }
        // The actual full-screen viewer/player flags anywhere,
        // including opened from a profile/channel grid.
        if (viewerStrong) return 1;
        // Long-press preview playing a Reel: preview/menu
        // structure combined with playing-media signals. This
        // flags even in a small preview window tree and even
        // with a profile header behind it. Photo previews (menu
        // without playing media), feed playback (playing media
        // without preview/menu structure), and story previews
        // never flag here.
        if (app == Prefs.APP_INSTAGRAM) {
            boolean playing = audioControl || videoSurface;
            // Screenshot state: preview card (original-audio
            // attribution + mute) with the Like / Share / View
            // profile / Repost menu. Two menu actions plus audio
            // attribution is that state even when container IDs
            // are unknown; it requires the watch or a preview
            // container so feed posts (like/share + audio) and
            // stories never flag.
            boolean menuState = menuActions.size() >= 2
                    && (audioAttribution || audioControl)
                    && (previewWatch || previewContainer);
            boolean previewPlaying =
                    (previewContainer && playing
                            && (previewMenu || audioControl
                                    || previewWatch))
                    || (previewMenu && audioControl
                            && (videoSurface || previewWatch))
                    || (previewWatch && previewMenu && playing)
                    || (previewWatch && audioControl && videoSurface)
                    || menuState
                    || (previewWatch && anyMenuActions.size() >= 2
                            && anyAudio && (anyVideo || previewMenu));
            if (previewPlaying && (!storySurface || menuState)) {
                return 1;
            }
        }
        // Browsing a profile/channel never flags on weak evidence:
        // its grid, tabs and thumbnails are full of clips/shorts
        // markers that are entry points, not the viewer (v4.1 —
        // profiles were unreachable in Message/Story + Post/create sessions).
        if (profileSurface) return 0;
        if (weakStrong || mediumIds.size() >= 3) return 1;
        return visibleVisited >= MIN_CONCLUSIVE_NODES ? 0 : -1;
    }
}
