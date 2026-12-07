package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * {@code /checkperm [player] <permission>} and {@code /core perm}: whether an online player has a
 * permission, and where the value comes from. Read on the player's owning thread.
 */
public final class PermissionCheck {

    /** How many parent permissions are named. */
    static final int MAX_PARENTS = 5;

    /** Where the value comes from. */
    enum Source {
        /** A plugin's permission attachment sets it. */
        ATTACHMENT,
        /** LuckPerms has a value for it (its own data, a wildcard or its default map). */
        LUCKPERMS,
        /** Its registered default decides it. */
        DEFAULT,
        /** Nothing declares or sets it, so only ops have it. */
        UNREGISTERED
    }

    record Facts(String player, String permission, boolean value, Source source, @Nullable String attachedBy,
                 @Nullable String defaultValue, List<String> declaredBy, List<String> parents, List<String> groups, boolean op) {}

    private PermissionCheck() {
    }

    static Facts facts(Player player, String permission, PluginManager plugins) {
        String node = permission.toLowerCase(Locale.ROOT);
        boolean value = player.hasPermission(node);
        PermissionAttachmentInfo info = null;
        TreeSet<String> groups = new TreeSet<>();
        for (PermissionAttachmentInfo each : player.getEffectivePermissions()) {
            String name = each.getPermission().toLowerCase(Locale.ROOT);
            if (name.equals(node)) info = each;
            if (name.startsWith("group.") && name.length() > 6 && each.getValue()) groups.add(name.substring(6));
        }
        String attachedBy = info != null && info.getAttachment() != null && info.getAttachment().getPlugin() != null
                ? info.getAttachment().getPlugin().getName() : null;
        Permission registered = plugins.getPermission(node);
        Source source;
        if (attachedBy != null) source = Source.ATTACHMENT;
        else if (plugins.isPluginEnabled("LuckPerms") && player.isPermissionSet(node)) source = Source.LUCKPERMS;
        else if (registered != null) source = Source.DEFAULT;
        else source = Source.UNREGISTERED;

        List<String> declaredBy = new ArrayList<>();
        for (Plugin each : plugins.getPlugins()) {
            for (Permission declared : each.getDescription().getPermissions()) {
                if (declared.getName().equalsIgnoreCase(node)) {
                    declaredBy.add(each.getName());
                    break;
                }
            }
        }
        TreeSet<String> parents = new TreeSet<>();
        for (Permission parent : plugins.getPermissions()) {
            if (parent.getChildren().containsKey(node) && player.isPermissionSet(parent.getName()) && player.hasPermission(parent.getName())) {
                parents.add(parent.getName());
            }
        }
        return new Facts(player.getName(), node, value, source, attachedBy,
                registered == null ? null : defaultName(registered.getDefault()),
                List.copyOf(declaredBy), parents.stream().limit(MAX_PARENTS).toList(), List.copyOf(groups), player.isOp());
    }

    /** {@code op}, {@code not op}, {@code true} or {@code false}. */
    static String defaultName(PermissionDefault value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    /** The lines to send: the answer first, then where it comes from and who declares it. */
    static List<Line> lines(Facts facts) {
        List<Line> lines = new ArrayList<>();
        String player = facts.player(), permission = facts.permission();
        lines.add(new Line(facts.value() ? Messages.CHECK_PERM_HAS : Messages.CHECK_PERM_LACKS, "{player}", player, "{permission}", permission));
        switch (facts.source()) {
            case ATTACHMENT -> lines.add(new Line(Messages.CHECK_PERM_ATTACHMENT, "{plugin}", facts.attachedBy()));
            case LUCKPERMS -> lines.add(new Line(Messages.CHECK_PERM_LUCKPERMS, "{player}", player, "{permission}", permission));
            case DEFAULT -> lines.add(new Line(facts.op() ? Messages.CHECK_PERM_DEFAULT_OP : Messages.CHECK_PERM_DEFAULT,
                    "{default}", facts.defaultValue(), "{player}", player));
            case UNREGISTERED -> lines.add(new Line(Messages.CHECK_PERM_UNREGISTERED));
        }
        if (facts.defaultValue() != null) {
            lines.add(facts.declaredBy().isEmpty()
                    ? new Line(Messages.CHECK_PERM_REGISTERED, "{default}", facts.defaultValue())
                    : new Line(Messages.CHECK_PERM_DECLARED, "{plugins}", String.join(", ", facts.declaredBy()), "{default}", facts.defaultValue()));
        }
        if (!facts.parents().isEmpty()) lines.add(new Line(Messages.CHECK_PERM_PARENTS, "{parents}", String.join(", ", facts.parents())));
        if (!facts.groups().isEmpty()) lines.add(new Line(Messages.CHECK_PERM_GROUPS, "{groups}", String.join(", ", facts.groups())));
        return lines;
    }

    /** Sends {@code target}'s answer for {@code permission} to {@code sender}, reading it on the target's thread. */
    static void run(PluginStart plugin, org.bukkit.command.CommandSender sender, Player target, String permission) {
        codes.castled.allium.command.essentials.UtilitySupport.onTarget(plugin, sender, target, () -> {
            List<Line> lines = lines(facts(target, permission, plugin.getServer().getPluginManager()));
            codes.castled.allium.command.essentials.UtilitySupport.onOwner(plugin, sender, () -> Line.sendAll(plugin, sender, lines));
        });
    }
}
