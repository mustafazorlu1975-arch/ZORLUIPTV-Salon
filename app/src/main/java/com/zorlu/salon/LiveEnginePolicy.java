package com.zorlu.salon;

final class LiveEnginePolicy {
    static boolean uhd(String title) {
        return title != null && title.matches("(?isu).*\\b(4\\s*k|uhd|2160p?|ultra\\s*hd)\\b.*");
    }
    static boolean vlcFirst(boolean allowed, int decoder, int manual, int learned, String title) {
        if (!allowed || decoder != 1) return false;
        if (manual >= 0) return manual == 0;
        if (learned >= 0) return learned == 0;
        return !uhd(title);
    }
}
