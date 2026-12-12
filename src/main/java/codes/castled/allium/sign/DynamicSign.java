package codes.castled.allium.sign;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** The templates and playback settings stored on one sign face. */
record DynamicSign(UUID id, List<String> lines, int interval, int range, boolean individual) {
    static final int MAX_LINE = 220;
    static final int MAX_RANGE = 64;
    static final int MAX_INTERVAL = 300;

    DynamicSign {
        lines = List.copyOf(lines);
        if (lines.size() != 4 || lines.stream().anyMatch(line -> line.length() > MAX_LINE
                || line.codePoints().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Dynamic signs need four lines of up to " + MAX_LINE + " characters.");
        }
        if (interval < 1 || interval > MAX_INTERVAL || range < 1 || range > MAX_RANGE) {
            throw new IllegalArgumentException("Invalid dynamic sign interval or range.");
        }
    }

    static DynamicSign create() {
        return new DynamicSign(UUID.randomUUID(), List.of("", "", "", ""), 5, 24, true);
    }

    DynamicSign withLine(int index, String line) {
        List<String> updated = new ArrayList<>(lines);
        updated.set(index, line);
        return new DynamicSign(id, updated, interval, range, individual);
    }

    String encode() {
        String encoded = String.join("|", lines.stream().map(line -> Base64.getUrlEncoder()
                .encodeToString(line.getBytes(StandardCharsets.UTF_8))).toList());
        return id + "|" + interval + "|" + range + "|" + (individual ? "1" : "0") + "|" + encoded;
    }

    static DynamicSign decode(String data) {
        if (data == null || data.length() > 4096) return null;
        String[] parts = data.split("\\|", -1);
        if (parts.length != 8 || !(parts[3].equals("0") || parts[3].equals("1"))) return null;
        try {
            List<String> lines = new ArrayList<>(4);
            for (int i = 4; i < parts.length; i++) {
                lines.add(new String(Base64.getUrlDecoder().decode(parts[i]), StandardCharsets.UTF_8));
            }
            return new DynamicSign(UUID.fromString(parts[0]), lines, Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]), parts[3].equals("1"));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
