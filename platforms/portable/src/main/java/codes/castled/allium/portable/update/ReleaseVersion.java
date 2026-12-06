package codes.castled.allium.portable.update;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A release version such as {@code 1.1.0}, {@code v1.1.0}, {@code 1.1.0-beta.2} or a mod version
 * such as {@code 1.0.4+mc1.14-26.3-fabric}. Build metadata after {@code +} is ignored. A version with
 * a pre-release part ({@code -beta.2}, or trailing letters such as {@code 0.2.20a}) sorts before the
 * same version without one, and pre-release parts compare as in Semantic Versioning.
 */
public final class ReleaseVersion implements Comparable<ReleaseVersion> {

    private final int[] numbers;
    private final String pre;
    private final String text;

    private ReleaseVersion(int[] numbers, String pre, String text) {
        this.numbers = numbers;
        this.pre = pre;
        this.text = text;
    }

    /** Parses a version, or returns {@code null} when it has no leading number. */
    public static ReleaseVersion parse(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.startsWith("v") || value.startsWith("V")) value = value.substring(1);
        int plus = value.indexOf('+');
        if (plus >= 0) value = value.substring(0, plus);
        if (value.isEmpty() || !Character.isDigit(value.charAt(0))) return null;
        String core = value;
        String pre = "";
        int dash = value.indexOf('-');
        if (dash >= 0) {
            core = value.substring(0, dash);
            pre = value.substring(dash + 1);
        }
        String[] parts = core.split("\\.", -1);
        if (parts.length > 4) return null;
        int[] numbers = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            int end = 0;
            while (end < part.length() && Character.isDigit(part.charAt(end))) end++;
            if (end == 0 || end > 9) return null;
            numbers[i] = Integer.parseInt(part.substring(0, end));
            if (end < part.length()) {
                // Trailing letters, as in the pre-recode 0.2.20a, only on the last number.
                if (i != parts.length - 1) return null;
                String letters = part.substring(end);
                for (int j = 0; j < letters.length(); j++) if (!Character.isLetter(letters.charAt(j))) return null;
                pre = pre.isEmpty() ? letters : letters + "." + pre;
            }
        }
        StringBuilder canonical = new StringBuilder();
        for (int i = 0; i < numbers.length; i++) {
            if (i > 0) canonical.append('.');
            canonical.append(numbers[i]);
        }
        if (!pre.isEmpty()) canonical.append('-').append(pre);
        return new ReleaseVersion(numbers, pre.toLowerCase(Locale.ROOT), canonical.toString());
    }

    public boolean isPrerelease() {
        return !pre.isEmpty();
    }

    /** {@code major.minor}, used to tell feature releases apart from patches. */
    public String minorKey() {
        return number(0) + "." + number(1);
    }

    public int number(int index) {
        return index < numbers.length ? numbers[index] : 0;
    }

    public boolean isNewerThan(ReleaseVersion other) {
        return other == null || compareTo(other) > 0;
    }

    @Override
    public int compareTo(ReleaseVersion other) {
        int length = Math.max(numbers.length, other.numbers.length);
        for (int i = 0; i < length; i++) {
            int compare = Integer.compare(number(i), other.number(i));
            if (compare != 0) return compare;
        }
        if (pre.isEmpty() || other.pre.isEmpty()) {
            return Boolean.compare(pre.isEmpty(), other.pre.isEmpty());
        }
        List<String> mine = split(pre);
        List<String> theirs = split(other.pre);
        for (int i = 0; i < Math.min(mine.size(), theirs.size()); i++) {
            String a = mine.get(i);
            String b = theirs.get(i);
            boolean aNumber = isNumber(a);
            boolean bNumber = isNumber(b);
            int compare;
            if (aNumber && bNumber) compare = Long.compare(Long.parseLong(a), Long.parseLong(b));
            else if (aNumber) compare = -1;
            else if (bNumber) compare = 1;
            else compare = a.compareTo(b);
            if (compare != 0) return compare;
        }
        return Integer.compare(mine.size(), theirs.size());
    }

    private static List<String> split(String pre) {
        List<String> out = new ArrayList<String>();
        for (String part : pre.split("\\.")) if (!part.isEmpty()) out.add(part);
        return out;
    }

    private static boolean isNumber(String part) {
        if (part.isEmpty() || part.length() > 18) return false;
        for (int i = 0; i < part.length(); i++) if (!Character.isDigit(part.charAt(i))) return false;
        return true;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ReleaseVersion && compareTo((ReleaseVersion) other) == 0;
    }

    @Override
    public int hashCode() {
        int hash = pre.hashCode();
        int length = numbers.length;
        while (length > 0 && numbers[length - 1] == 0) length--;
        for (int i = 0; i < length; i++) hash = hash * 31 + numbers[i];
        return hash;
    }

    @Override
    public String toString() {
        return text;
    }
}
