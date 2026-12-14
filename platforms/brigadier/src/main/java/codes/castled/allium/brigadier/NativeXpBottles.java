package codes.castled.allium.brigadier;

import codes.castled.allium.xp.Experience;
import codes.castled.allium.xp.XpBottles;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * Redeeming the XP bottles {@code /xpbottle} makes ({@link NativeXpBottleCommands}), as on Paper. A
 * bottle carries Paper's {@code allium:xp_voucher_amount} and {@code allium:xp_voucher_signer} keys
 * under {@code PublicBukkitValues}, so bottles move between Paper and native servers. Kept apart from
 * the command, which needs the item library some adapters leave out.
 */
public final class NativeXpBottles {
    private static final Pattern AMOUNT = Pattern.compile("\"?allium:" + XpBottles.KEY_AMOUNT + "\"?\\s*:\\s*(-?\\d+)");

    private NativeXpBottles() {}

    /**
     * Redeems a used experience bottle whose item data ({@code rawData}, in /give syntax) is one of
     * Allium's: true when it was, so the throw must be cancelled. {@code consumeOne} takes one bottle
     * from the stack before the experience is added, so a failure cannot duplicate it.
     */
    public static <S, P> boolean redeem(NativePlatform<S, P> platform, S source, P player, String rawData, Runnable consumeOne) {
        Integer amount = amountIn(rawData);
        if (amount == null) return false;
        if (amount <= 0) return true;
        Experience.State before = platform.experience(player);
        if (before == null) return false;
        if (before.total() >= Experience.MAX_POINTS) {
            say(platform, source, "utility.xpbottle-max-xp", "{prefix} &cYour experience is already at the maximum limit.");
            return true;
        }
        consumeOne.run();
        platform.setExperience(player, Experience.fromTotal(Math.min(Experience.MAX_POINTS, before.total() + amount)));
        platform.playSound(player, "minecraft:entity.experience_orb.pickup", 1F, 1.15F);
        say(platform, source, "utility.xpbottle-redeemed", "{prefix} &aRedeemed &f{points} XP&a.", "{points}", Integer.toString(amount));
        return true;
    }

    /** The XP an Allium bottle's item data holds, or null when it is not one. */
    static Integer amountIn(String rawData) {
        if (rawData == null || rawData.isEmpty()) return null;
        Matcher matcher = AMOUNT.matcher(rawData);
        if (!matcher.find()) return null;
        try {
            return Integer.valueOf(matcher.group(1));
        } catch (NumberFormatException tooLarge) {
            return null;
        }
    }

}
