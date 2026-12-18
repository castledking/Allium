package codes.castled.allium.essentials;

import java.util.Locale;

/**
 * Pure filtering and cap helpers for {@code /clearinventory [player] [material] [maxCount]}.
 */
public final class InventoryClearFilter {

    public static final int UNLIMITED = Integer.MAX_VALUE;

    /** Slot-exclusion bits for {@code -o} (offhand), {@code -m} (main hand), {@code -h} (hotbar), {@code -a} (armor). */
    public static final int SLOT_MAIN_HAND = 1;
    public static final int SLOT_HOTBAR = 2;
    public static final int SLOT_ARMOR = 4;
    public static final int SLOT_OFFHAND = 8;

    /** Bukkit contents layout: 0-8 hotbar, 9-35 storage, 36-39 armor, 40 offhand. */
    public static final int SLOT_FIRST_ARMOR = 36;
    public static final int SLOT_LAST_ARMOR = 39;
    public static final int SLOT_OFFHAND_INDEX = 40;

    private InventoryClearFilter() {
    }

    public static Integer parseMaxCount(String raw) {
        if (raw == null || raw.codePoints().allMatch(Character::isWhitespace)) {
            return null;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= 1 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String normalizeMaterialToken(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("minecraft:")) {
            trimmed = trimmed.substring("minecraft:".length());
        }
        return trimmed.replace('-', '_');
    }

    public static boolean matchesMaterialKey(String candidateKey, String filterToken) {
        if (filterToken == null || filterToken.codePoints().allMatch(Character::isWhitespace)) {
            return true;
        }
        if (candidateKey == null || candidateKey.codePoints().allMatch(Character::isWhitespace)) {
            return false;
        }
        return normalizeMaterialToken(candidateKey).equals(normalizeMaterialToken(filterToken));
    }

    public static boolean isAllToken(String raw) {
        return raw != null && ("*".equals(raw.trim()) || "all".equalsIgnoreCase(raw.trim()));
    }

    /**
     * Whether an argument is an exclusion flag ({@code -omha} or {@code -diamond,netherite_ingot}).
     * The silent flag {@code -s} is not an exclusion; other handlers strip it beforehand.
     */
    public static boolean isExclusionToken(String arg) {
        return arg != null && arg.length() > 1 && arg.charAt(0) == '-' && !"-s".equalsIgnoreCase(arg);
    }

    /**
     * Whether an exclusion token names inventory slots only: every letter after the {@code -}
     * is one of {@code o} (offhand), {@code m} (main hand), {@code h} (hotbar), {@code a} (armor).
     * Anything else (including comma lists) is a material exclusion.
     */
    public static boolean isSlotExclusionToken(String arg) {
        if (!isExclusionToken(arg)) {
            return false;
        }
        String body = arg.substring(1);
        if (body.isEmpty() || body.indexOf(',') >= 0) {
            return false;
        }
        for (int i = 0; i < body.length(); i++) {
            if (slotBit(body.charAt(i)) == 0) {
                return false;
            }
        }
        return true;
    }

    /** The slot-exclusion bitmask a slot token ({@code -omha}) names; 0 when it names none. */
    public static int slotExclusionMask(String arg) {
        int mask = 0;
        if (arg != null && arg.length() > 1 && arg.charAt(0) == '-') {
            for (int i = 1; i < arg.length(); i++) {
                mask |= slotBit(arg.charAt(i));
            }
        }
        return mask;
    }

    /** The canonical slot letters for a mask, in {@code omha} order (for confirmations and logs). */
    public static String slotExclusionLetters(int mask) {
        StringBuilder letters = new StringBuilder(4);
        if ((mask & SLOT_OFFHAND) != 0) letters.append('o');
        if ((mask & SLOT_MAIN_HAND) != 0) letters.append('m');
        if ((mask & SLOT_HOTBAR) != 0) letters.append('h');
        if ((mask & SLOT_ARMOR) != 0) letters.append('a');
        return letters.toString();
    }

    /**
     * Whether {@code slot} is excluded by {@code mask}. The main hand is the player's currently
     * held hotbar slot ({@code heldSlot}); on the offline path, which has no held slot, callers
     * pass 0.
     */
    public static boolean isSlotExcluded(int mask, int slot, int heldSlot) {
        if (slot == heldSlot && (mask & SLOT_MAIN_HAND) != 0) {
            return true;
        }
        if (slot >= 0 && slot <= 8 && (mask & SLOT_HOTBAR) != 0) {
            return true;
        }
        if (slot >= SLOT_FIRST_ARMOR && slot <= SLOT_LAST_ARMOR && (mask & SLOT_ARMOR) != 0) {
            return true;
        }
        return slot == SLOT_OFFHAND_INDEX && (mask & SLOT_OFFHAND) != 0;
    }

    private static int slotBit(char letter) {
        switch (Character.toLowerCase(letter)) {
            case 'o':
                return SLOT_OFFHAND;
            case 'm':
                return SLOT_MAIN_HAND;
            case 'h':
                return SLOT_HOTBAR;
            case 'a':
                return SLOT_ARMOR;
            default:
                return 0;
        }
    }
}
