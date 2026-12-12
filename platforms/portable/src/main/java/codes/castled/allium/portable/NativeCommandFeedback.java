package codes.castled.allium.portable;

import java.util.function.UnaryOperator;

/** Allium language messages for successful Minecraft teleport and world weather commands. */
public final class NativeCommandFeedback {
    private NativeCommandFeedback() {}

    public static String format(NativeConfig config, String key, String[] args, String actor, String world,
                                UnaryOperator<String> expand) {
        switch (key) {
            case "commands.teleport.success.entity.single":
                if (args.length != 2) return null;
                if (args[0].equals(actor)) {
                    return message(config, expand, "teleport.success", "{prefix} &aTeleported to &f{target}&a.",
                            "{target}", args[1]);
                }
                if (args[1].equals(actor)) {
                    return message(config, expand, "teleport.here-success", "{prefix} &aTeleported &f{player} &ato you.",
                            "{player}", args[0]);
                }
                return message(config, expand, "teleport.moved", "{prefix} &aTeleported &f{player} &ato &f{target}&a.",
                        "{player}", args[0], "{target}", args[1]);
            case "commands.teleport.success.entity.multiple":
                if (args.length != 2) return null;
                return message(config, expand, "teleport.entities-to-target",
                        "{prefix} &aTeleported &f{count} &aentities to &f{target}&a.",
                        "{count}", args[0], "{target}", args[1]);
            case "commands.teleport.success.location.single":
                if (args.length != 4) return null;
                return args[0].equals(actor)
                        ? message(config, expand, "teleport.position-success",
                                "{prefix} &aTeleported to &f{x}, {y}, {z}&a in &f{world}&a.",
                                "{x}", args[1], "{y}", args[2], "{z}", args[3], "{world}", world)
                        : message(config, expand, "teleport.there-sent",
                                "{prefix} &aSent &f{player} &ato &f{x}, {y}, {z}&a in &f{world}&a.",
                                "{player}", args[0], "{x}", args[1], "{y}", args[2], "{z}", args[3], "{world}", world);
            case "commands.teleport.success.location.multiple":
                if (args.length != 4) return null;
                return message(config, expand, "teleport.entities-to-position",
                        "{prefix} &aTeleported &f{count} &aentities to &f{x}, {y}, {z}&a in &f{world}&a.",
                        "{count}", args[0], "{x}", args[1], "{y}", args[2], "{z}", args[3], "{world}", world);
            case "commands.weather.set.clear":
            case "commands.weather.set.rain":
            case "commands.weather.set.thunder":
                return message(config, expand, "utility.weather-set", "{prefix} &aWeather set to &f{weather} &ain &f{world}&a.",
                        "{weather}", key.substring("commands.weather.set.".length()), "{world}", world);
            default:
                return null;
        }
    }

    private static String message(NativeConfig config, UnaryOperator<String> expand,
                                  String key, String fallback, String... variables) {
        return config.messageExpanded(key, fallback, expand, variables).text;
    }
}
