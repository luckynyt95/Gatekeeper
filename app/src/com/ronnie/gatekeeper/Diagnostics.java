package com.ronnie.gatekeeper;

import java.util.Locale;

/**
 * Structural diagnostic capture formatting. Only view-resource
 * names, class names, visibility/selected state, rounded bounds
 * fractions and whitelisted control descriptions are recorded.
 * Text content, names, captions and messages are never recorded:
 * any description outside the whitelist is dropped entirely.
 */
final class Diagnostics {

    static final String FILE_NAME = "gatekeeper-diagnostics.txt";
    static final long CAPTURE_MS = 10L * 60_000L;
    static final int MAX_CAPTURES = 48;
    static final long MAX_FILE_BYTES = 1_500_000L;

    private static final String[] DESC_EXACT = {
            "like", "comment", "share", "repost", "report",
            "view profile", "mute", "unmute", "home", "search",
            "explore", "reels", "profile", "create", "messages",
            "search and explore", "more options",
    };
    private static final String[] DESC_CONTAINS = {
            "original audio", "reels player", "shorts player",
            "view story", "search instagram",
    };

    private Diagnostics() {}

    /** Canonical whitelisted description, or "" if not structural. */
    static String sanitizeDesc(String raw) {
        if (raw == null) return "";
        String d = raw.toLowerCase(Locale.US).trim();
        for (String e : DESC_EXACT) {
            if (d.equals(e) || d.equals(e + " button")) return e;
        }
        for (String c : DESC_CONTAINS) if (d.contains(c)) return c;
        if (d.startsWith("reel by")) return "reel by";
        if (d.startsWith("story")) return "story";
        return "";
    }

    private static String idSuffix(String viewId) {
        if (viewId == null) return "";
        String s = viewId.toLowerCase(Locale.US);
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    private static String simpleClass(String cls) {
        if (cls == null) return "";
        int dot = cls.lastIndexOf('.');
        return dot >= 0 ? cls.substring(dot + 1) : cls;
    }

    /** Stable signature for de-duplicating repeated captures. */
    static String signature(ShortFormDetector.Node root) {
        StringBuilder b = new StringBuilder();
        signatureInto(root, 0, b);
        return Integer.toHexString(b.toString().hashCode())
                + ":" + b.length();
    }

    private static void signatureInto(ShortFormDetector.Node n,
                                      int depth, StringBuilder b) {
        if (n == null || depth > ShortFormDetector.MAX_DEPTH) return;
        b.append(idSuffix(n.viewId)).append('|')
                .append(simpleClass(n.className)).append('|')
                .append(n.visible ? 'v' : '-')
                .append(n.selected ? 's' : '-').append('|')
                .append(sanitizeDesc(n.contentDesc)).append('|')
                .append(Math.round(n.wFrac * 20)).append(',')
                .append(Math.round(n.hFrac * 20)).append(',')
                .append(Math.round(n.topFrac * 20)).append(';');
        for (ShortFormDetector.Node c : n.children) {
            signatureInto(c, depth + 1, b);
        }
    }

    static String formatCapture(String appName, int verdict,
                                boolean smallWindow, long relMs,
                                ShortFormDetector.Node root) {
        StringBuilder b = new StringBuilder();
        b.append("\n=== capture t+").append(relMs / 1000).append("s app=")
                .append(appName)
                .append(" window=").append(smallWindow ? "small" : "full")
                .append(" verdict=").append(verdict)
                .append(" sig=").append(signature(root))
                .append(" ===\n");
        formatInto(root, 0, b);
        return b.toString();
    }

    private static void formatInto(ShortFormDetector.Node n, int depth,
                                   StringBuilder b) {
        if (n == null || depth > ShortFormDetector.MAX_DEPTH) return;
        for (int i = 0; i < depth; i++) b.append("  ");
        b.append(idSuffix(n.viewId).isEmpty() ? "-" : idSuffix(n.viewId))
                .append(" ").append(simpleClass(n.className).isEmpty()
                        ? "-" : simpleClass(n.className))
                .append(n.visible ? " vis" : " hid")
                .append(n.selected ? " sel" : "");
        if (n.wFrac >= 0) {
            b.append(String.format(Locale.US,
                    " w=%.2f h=%.2f top=%.2f",
                    n.wFrac, n.hFrac, n.topFrac));
        }
        String desc = sanitizeDesc(n.contentDesc);
        if (!desc.isEmpty()) b.append(" desc=\"").append(desc).append('"');
        b.append('\n');
        for (ShortFormDetector.Node c : n.children) {
            formatInto(c, depth + 1, b);
        }
    }

    static String header(String versionName, int versionCode,
                         String brand, String model, int sdk) {
        return "Gatekeeper diagnostics\n"
                + "version=" + versionName + " (" + versionCode + ")\n"
                + "device=" + brand + " " + model + " sdk=" + sdk + "\n"
                + "Structural markers only: view names, class names, "
                + "visibility, bounds and whitelisted control "
                + "descriptions. No text, names, captions or "
                + "messages are recorded.\n";
    }
}
