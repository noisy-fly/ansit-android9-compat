package ltd.tgwgroup.ansit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LegacyTouchDetector {
    private static final Pattern LINE = Pattern.compile("^\\[\\s*(\\d+)\\.(\\d+)\\]\\s+EV_(ABS|SYN)\\s+(\\S+)\\s+(\\S+).*$");

    private final int minX;
    private final int maxX;
    private final int minY;
    private final int maxY;
    private final double maxYFraction;
    private final boolean[] slots = new boolean[32];
    private int slot;
    private int contacts;
    private int primary = -1;
    private int x = -1;
    private int y = -1;
    private long downAt;
    private boolean candidate;
    private boolean validated;

    LegacyTouchDetector(int minX, int maxX, int minY, int maxY, int statusBarHeight, int screenHeight) {
        if (maxX <= minX || maxY <= minY || statusBarHeight <= 0 || screenHeight <= 0) {
            throw new IllegalArgumentException();
        }
        this.minX = minX;
        this.maxX = maxX;
        this.minY = minY;
        this.maxY = maxY;
        this.maxYFraction = Math.min(0.08, (double) statusBarHeight / (double) screenHeight);
    }

    boolean accept(String line) {
        Matcher match = LINE.matcher(line);
        if (!match.matches()) return false;
        try {
            String fraction = (match.group(2) + "000").substring(0, 3);
            long now = Long.parseLong(match.group(1)) * 1000L + Integer.parseInt(fraction);
            String code = match.group(4);
            String value = match.group(5);
            if ("ABS_MT_SLOT".equals(code)) {
                slot = (int) Long.parseLong(value, 16);
                if (slot < 0 || slot >= slots.length) {
                    candidate = false;
                    slot = -1;
                }
            } else if ("ABS_MT_TRACKING_ID".equals(code) && slot >= 0) {
                long id = Long.parseLong(value, 16);
                if (id == 0xffffffffL) {
                    if (!slots[slot]) return false;
                    boolean matched = slot == primary
                            && candidate
                            && validated
                            && contacts == 1
                            && x >= 0
                            && y >= 0
                            && now >= downAt
                            && (now - downAt) >= 3000L
                            && (now - downAt) <= 15000L;
                    slots[slot] = false;
                    contacts--;
                    if (slot == primary) {
                        primary = -1;
                        candidate = false;
                        validated = false;
                        x = -1;
                        y = -1;
                    }
                    return matched;
                } else {
                    if (!slots[slot]) {
                        slots[slot] = true;
                        contacts++;
                    }
                    if (contacts == 1) {
                        primary = slot;
                        downAt = now;
                        x = -1;
                        y = -1;
                        candidate = true;
                        validated = false;
                    } else {
                        candidate = false;
                    }
                }
            } else if (slot == primary && "ABS_MT_POSITION_X".equals(code)) {
                x = (int) Long.parseLong(value, 16);
            } else if (slot == primary && "ABS_MT_POSITION_Y".equals(code)) {
                y = (int) Long.parseLong(value, 16);
            } else if ("SYN_REPORT".equals(code) && candidate && x >= 0 && y >= 0) {
                double px = (double) (x - minX) / (double) (maxX - minX);
                double py = (double) (y - minY) / (double) (maxY - minY);
                if (px >= 0.84 && px <= 0.98 && py >= 0.0 && py <= maxYFraction) {
                    validated = true;
                } else {
                    candidate = false;
                }
            } else if ("SYN_DROPPED".equals(code)) {
                candidate = false;
            }
        } catch (RuntimeException malformed) {
            candidate = false;
        }
        return false;
    }
}
