package codes.castled.allium.brigadier;

/** A note's signer as shown: {@code &} colour codes become section signs. */
final class NativeChequeText {
    private NativeChequeText() {}

    static String colour(String signer) {
        if (signer == null) return "";
        StringBuilder out = new StringBuilder(signer.length());
        for (int i = 0; i < signer.length(); i++) {
            char c = signer.charAt(i);
            if (c == '&' && i + 1 < signer.length() && "0123456789abcdefklmnorABCDEFKLMNOR".indexOf(signer.charAt(i + 1)) >= 0) {
                out.append('§').append(Character.toLowerCase(signer.charAt(++i)));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
