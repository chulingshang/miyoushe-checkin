package com.example.miyoushecheckin;

final class ResinCache {
    private ResinCache() {}

    static boolean compatible(String uid, String region) {
        if (uid.length() != 9) return true;
        if (uid.startsWith("5")) return !"cn_gf01".equals(region);
        return !"cn_qd01".equals(region) || "123".indexOf(uid.charAt(0)) < 0;
    }

    static long remaining(int n, int max, long seconds, long elapsed) {
        if (elapsed < 0 || n < 0 || n > max || max <= 0) return -1;
        long full = (max - n) * 480L;
        long duration = seconds > full - 480 && seconds <= full && seconds > 0 ? seconds : full;
        return Math.max(0, duration - elapsed);
    }

    static int estimated(int max, long remaining) {
        return max - (int)((remaining + 479) / 480);
    }

    static boolean visible(boolean manual, String savedRegion, String region) {
        return manual || (region != null && !region.trim().isEmpty() && region.equals(savedRegion));
    }

    static boolean matches(String expected, String region, String gameUid, String roleId, String server) {
        return (gameUid.isEmpty() || expected.equals(gameUid))
            && (roleId.isEmpty() || expected.equals(roleId))
            && (server.isEmpty() || region.equals(server));
    }
}
