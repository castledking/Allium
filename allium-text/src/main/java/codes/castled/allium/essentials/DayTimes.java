package codes.castled.allium.essentials;

import java.util.Locale;
import java.util.OptionalLong;

/**
 * Times of day as typed after {@code /time set} and {@code /ptime}: names ({@code day}, {@code noon},
 * {@code sunset} and others), {@code 4pm} or {@code 4:30pm}, {@code 17:30}, or ticks such as
 * {@code 4000} and {@code 4000ticks}. Java 8, so every platform shares it.
 */
public final class DayTimes {
    public static final long DAY_TICKS = 24_000L;
    public static final long MAX_ADD_TICKS = 2_400_000L;

    private DayTimes() {}

    /** The tick of the day (0 to 23999) the text names, or empty when it names none. */
    public static OptionalLong parseTimeTicks(String raw) {
        if (raw == null || raw.trim().isEmpty()) return OptionalLong.empty();
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        Long named = named(lower);
        if (named != null) return OptionalLong.of(named);
        if (lower.endsWith("am") || lower.endsWith("pm")) return parseTwelveHourClock(lower);
        if (lower.contains(":")) return parseClock(lower);
        String digits = stripTicksSuffix(lower);
        if (digits.isEmpty() || !allDigits(digits)) return OptionalLong.empty();
        try {
            long ticks = Long.parseLong(digits);
            if (ticks < 0 || ticks > MAX_ADD_TICKS) return OptionalLong.empty();
            return OptionalLong.of(ticks % DAY_TICKS);
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    /** A tick count as "6000 ticks (12:00)": the tick of the day and its clock time. */
    public static String formatTime(long worldTime) {
        long normalized = ((worldTime % DAY_TICKS) + DAY_TICKS) % DAY_TICKS;
        long totalMinutes = Math.round(((normalized + 6000L) % DAY_TICKS) * 60.0d / 1000.0d) % (24L * 60L);
        long hour = totalMinutes / 60L;
        long minute = totalMinutes % 60L;
        return String.format(Locale.ROOT, "%d ticks (%02d:%02d)", normalized, hour, minute);
    }

    private static Long named(String lower) {
        switch (lower) {
            case "day": case "morning": return 1000L;
            case "noon": case "midday": return 6000L;
            case "afternoon": return 9000L;
            case "sunset": case "dusk": return 12000L;
            case "night": return 13000L;
            case "midnight": return 18000L;
            case "sunrise": case "dawn": return 23000L;
            default: return null;
        }
    }

    static String stripTicksSuffix(String lower) {
        if (lower.endsWith("ticks")) return lower.substring(0, lower.length() - 5);
        if (lower.endsWith("tick")) return lower.substring(0, lower.length() - 4);
        if (lower.endsWith("t")) return lower.substring(0, lower.length() - 1);
        return lower;
    }

    private static OptionalLong parseTwelveHourClock(String lower) {
        boolean pm = lower.endsWith("pm");
        String body = lower.substring(0, lower.length() - 2);
        if (body.isEmpty()) return OptionalLong.empty();
        int hours;
        int minutes = 0;
        try {
            if (body.contains(":")) {
                String[] parts = body.split(":", -1);
                if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()
                        || !allDigits(parts[0]) || !allDigits(parts[1])) return OptionalLong.empty();
                hours = Integer.parseInt(parts[0]);
                minutes = Integer.parseInt(parts[1]);
            } else {
                if (!allDigits(body)) return OptionalLong.empty();
                hours = Integer.parseInt(body);
            }
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
        if (hours < 1 || hours > 12 || minutes < 0 || minutes > 59) return OptionalLong.empty();
        int hour24 = (hours % 12) + (pm ? 12 : 0);
        return OptionalLong.of(fromClock(hour24, minutes));
    }

    private static OptionalLong parseClock(String raw) {
        String[] parts = raw.split(":", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()
                || !allDigits(parts[0]) || !allDigits(parts[1])) return OptionalLong.empty();
        try {
            int hours = Integer.parseInt(parts[0]);
            int minutes = Integer.parseInt(parts[1]);
            if (hours < 0 || hours > 23 || minutes < 0 || minutes > 59) return OptionalLong.empty();
            return OptionalLong.of(fromClock(hours, minutes));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    /** Minecraft's day starts at 6:00, tick 0. */
    private static long fromClock(int hour24, int minutes) {
        long ticksFromMidnight = hour24 * 1000L + Math.round((minutes * 1000.0d) / 60.0d);
        return ((ticksFromMidnight - 6000L) % DAY_TICKS + DAY_TICKS) % DAY_TICKS;
    }

    static boolean allDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }
}
