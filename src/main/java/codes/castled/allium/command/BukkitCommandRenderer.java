package codes.castled.allium.command;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.spec.CommandCompletionContext;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.module.KitsModule;
import codes.castled.allium.module.MailModule;
import codes.castled.allium.naming.PlayerNameService;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.portable.SilentActions;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Renders a platform-neutral {@link CommandSpec} and {@link SpecCommandHandler} into a Bukkit
 * {@link CommandExecutor} and {@link TabCompleter}.
 */
public final class BukkitCommandRenderer implements CommandExecutor, TabCompleter {

    private final PluginStart plugin;
    private final CommandFamilyPolicy policy;
    private final SpecCommandHandler handler;

    public BukkitCommandRenderer(
            PluginStart plugin,
            CommandFamilyPolicy policy,
            SpecCommandHandler handler
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public CommandSpec spec() {
        return handler.spec();
    }

    public SpecCommandHandler handler() {
        return handler;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args
    ) {
        BukkitCommandContext context = admit(sender, label, args);
        if (context != null) {
            handler.execute(context);
        }
        return true;
    }

    /**
     * Whether {@link #runConfirmed} can tell if this command took effect. Commands that finish
     * later, such as teleports and kits, cannot.
     */
    public boolean confirmsOutcome() {
        return handler instanceof SpecCommandHandler.Immediate
                || handler instanceof codes.castled.allium.command.essentials.TimeCommand
                || handler instanceof codes.castled.allium.command.essentials.WeatherCommand;
    }

    /**
     * Runs the command as typing it would and passes {@code done} whether it took effect, once. A
     * command refused before it runs (disabled, no permission, bad usage) passes false. Only for
     * commands that {@link #confirmsOutcome()}.
     */
    public void runConfirmed(CommandSender sender, String label, String[] args, Consumer<Boolean> done) {
        if (!confirmsOutcome()) {
            throw new IllegalStateException("/" + handler.spec().canonicalName() + " cannot report its outcome");
        }
        BukkitCommandContext context = admit(sender, label, args);
        if (context == null) {
            done.accept(false);
        } else if (handler instanceof codes.castled.allium.command.essentials.TimeCommand time) {
            time.executeForSign(context, done);
        } else if (handler instanceof codes.castled.allium.command.essentials.WeatherCommand weather) {
            weather.executeForSign(context, done);
        } else {
            done.accept(((SpecCommandHandler.Immediate) handler).executeWithResult(context));
        }
    }

    /**
     * The checks every run passes: the family is enabled, the sender may use it, the arguments
     * fit an alias, and {@code -s} is allowed. Each refusal is explained to the sender; null then.
     */
    private @Nullable BukkitCommandContext admit(CommandSender sender, String label, String[] args) {
        CommandSpec spec = handler.spec();
        var admission = policy.admission(spec, label, sender::hasPermission);
        if (admission == CommandFamilyPolicy.Admission.DISABLED) {
            plugin.getMessageManager().sendByKey(sender, spec.messageKeys().moduleDisabledKey());
            return null;
        }

        if (admission == CommandFamilyPolicy.Admission.NO_PERMISSION) {
            plugin.getMessageManager().sendByKey(
                    sender,
                    spec.messageKeys().noPermissionKey(),
                    "{cmd}", spec.canonicalName()
            );
            return null;
        }

        SpecCommandHandler.AliasTransform transform = handler.transformExecutionArgs(label, args);
        if (transform instanceof SpecCommandHandler.AliasTransform.InvalidUsage invalid) {
            CommandUsageCard.sendInvalid(plugin, sender, spec, label, invalid.usages());
            return null;
        }
        String[] effectiveArgs = transform instanceof SpecCommandHandler.AliasTransform.Pass pass ? pass.args() : args;
        boolean silent = false;
        if (SilentActions.accepts(spec.canonicalName())) {
            SilentActions.Parsed parsed = SilentActions.strip(spec.canonicalName(), effectiveArgs);
            if (parsed.silent() && !sender.hasPermission(SilentActions.PERMISSION)) {
                plugin.getMessageManager().send(sender, Messages.SILENT_NO_PERMISSION);
                return null;
            }
            effectiveArgs = parsed.args();
            silent = parsed.silent();
        }
        return new BukkitCommandContext(plugin, spec, sender, label, effectiveArgs, silent);
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args
    ) {
        CommandSpec spec = handler.spec();
        if (!SilentActions.accepts(spec.canonicalName())) {
            return completeArgs(sender, command, alias, args);
        }
        if (policy.admission(spec, alias, sender::hasPermission) != CommandFamilyPolicy.Admission.ALLOWED) {
            return List.of();
        }
        String[] stripped = SilentActions.stripForCompletion(args);
        String typed = stripped.length == 0 ? "" : stripped[stripped.length - 1];
        if (SilentActions.suggest(typed, sender.hasPermission(SilentActions.PERMISSION))) {
            return List.of(SilentActions.FLAG);
        }
        return completeArgs(sender, command, alias, stripped);
    }

    private @Nullable List<String> completeArgs(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        CommandSpec spec = handler.spec();
        if (policy.admission(spec, alias, sender::hasPermission) != CommandFamilyPolicy.Admission.ALLOWED) {
            return List.of();
        }

        var custom = handler.customCompletions(sender, alias, args);
        if (custom != null && custom.isPresent()) {
            return custom.get();
        }

        if (spec == CoreCommandSpecs.CLEARINVENTORY
                && handler instanceof codes.castled.allium.command.essentials.ClearInventoryCommand clear) {
            return clear.complete(sender, args);
        }
        if((spec.canonicalName().equals("give")&&args.length==2||spec.canonicalName().equals("i")&&args.length==1)&&sender.hasPermission("allium.give")&&plugin.getModuleManager().getModule("items") instanceof codes.castled.allium.module.ItemsModule items&&items.isEnabled())return items.complete(args[args.length-1]);
        if(java.util.Set.of("tp","tpo","tphere","there").contains(spec.canonicalName())&&args.length>0&&args[args.length-1].startsWith("@")){
            if(!sender.hasPermission(spec.basePermission()))return List.of();
            String prefix=args[args.length-1];
            if(!codes.castled.allium.teleport.TeleportTargets.selectors(sender)){
                return (spec.canonicalName().equals("tp")||spec.canonicalName().equals("tpo"))&&"@s".startsWith(prefix)?List.of("@s"):List.of();
            }
            return java.util.stream.Stream.of("@p","@r","@a","@s","@e").filter(v->v.startsWith(prefix)).filter(v->!v.equals("@a")||sender.hasPermission("allium.admin")||sender.hasPermission("allium.command.selector.all")).filter(v->!v.equals("@e")||sender.hasPermission("allium.admin")||sender.hasPermission("allium.command.selector.entities")).toList();
        }
        if(spec.canonicalName().equals("help")&&handler instanceof HelpCommand help)return help.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.TextFileCommand textFile)return textFile.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.InformCommand inform)return inform.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.tools.UnrestrainCommand unrestrain)return unrestrain.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.BroadcastCommand broadcast)return broadcast.complete(sender,args);
        if (handler instanceof codes.castled.allium.command.essentials.BlockToolCommand blockTool) return blockTool.complete(sender, args);
        if (handler instanceof codes.castled.allium.command.essentials.RemoveCommand remove) return remove.complete(sender, args);
        if (handler instanceof codes.castled.allium.command.essentials.CondenseCommand condense) return condense.complete(sender, args);
        if (args.length == 1 && handler instanceof codes.castled.allium.command.essentials.UnlimitedCommand unlimited) {
            return unlimited.complete(sender, args);
        }
        if(handler instanceof codes.castled.allium.command.essentials.SpawnMobCommand spawnMob)return spawnMob.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.GlowCommand glowCommand)return glowCommand.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.teleport.RtpCommand rtpCommand)return rtpCommand.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.teleport.SetTprCommand setTpr)return setTpr.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.worth.SellCommand sellCommand)return sellCommand.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.worth.WorthCommand worthCommand)return worthCommand.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.worth.SetWorthCommand setWorth)return setWorth.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.tools.VoucherCommand voucher)return voucher.complete(sender,alias,args);
        if(handler instanceof codes.castled.allium.command.essentials.RecipeCommand recipe)return recipe.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.PotionCommand potion)return potion.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.FireworkCommand firework)return firework.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.PlayerTimeCommand ptime)return ptime.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.essentials.PlayerWeatherCommand pweather)return pweather.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.moderation.ReportCommand report)return report.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.explosion.FireballCommand fireball)return fireball.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.explosion.NukeCommand nuke)return nuke.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.explosion.ExplodeCommand explode)return explode.complete(sender,args);
        if(handler instanceof codes.castled.allium.command.tools.PowerToolCommand powerToolCommand)return powerToolCommand.complete(sender,alias,args);
        if(handler instanceof codes.castled.allium.module.CreativeModule creativeManage)return creativeManage.complete(sender,args);
        if(spec.canonicalName().equals("world")&&args.length==1){
            if(!sender.hasPermission("allium.world"))return List.of();
            if(plugin.getModuleManager().getModule("teleport") instanceof codes.castled.allium.module.TeleportModule tp&&tp.isEnabled()&&tp.teleports()!=null){
                String prefix=args[0];
                return tp.teleports().accessibleWorlds(sender).stream()
                        .filter(n->codes.castled.allium.teleport.CoordinateArgs.startsWithIgnoreCase(n,prefix))
                        .limit(50).toList();
            }
            return List.of();
        }
        boolean tpSelfPosition=(spec.canonicalName().equals("tp")||spec.canonicalName().equals("tpo"))&&args.length>=2&&codes.castled.allium.teleport.CoordinateArgs.isCoordinate(args[0]);
        boolean tpTargetPosition=(spec.canonicalName().equals("tp")||spec.canonicalName().equals("tpo"))&&args.length>=3&&codes.castled.allium.teleport.CoordinateArgs.isCoordinate(args[1]);
        if(tpSelfPosition||tpTargetPosition||spec.canonicalName().equals("tppos")){
            if(spec.canonicalName().equals("tp")&&!sender.hasPermission("allium.tp.position"))return List.of();
            if(spec.canonicalName().equals("tpo")&&!sender.hasPermission("allium.tpo"))return List.of();
            if(spec.canonicalName().equals("tppos")&&!sender.hasPermission("allium.tppos"))return List.of();
            int offset=tpTargetPosition?1:0;
            int index=args.length-1-offset;String prefix=args.length==0?"":args[args.length-1];
            if(index<5)return "~".startsWith(prefix)?List.of("~"):List.of();
            if(index==5)return plugin.getServer().getWorlds().stream().map(org.bukkit.World::getName).filter(n->codes.castled.allium.teleport.CoordinateArgs.startsWithIgnoreCase(n,prefix)).sorted().limit(50).toList();
            return List.of();
        }
        if(spec.canonicalName().equals("allium")&&args.length>=2&&args[0].equalsIgnoreCase("creativemanager")){
            if(plugin.getModuleManager().getModule("creative") instanceof codes.castled.allium.module.CreativeModule creative&&creative.isEnabled())
                return creative.complete(sender,java.util.Arrays.copyOfRange(args,1,args.length));
            return List.of();
        }
        if(spec.canonicalName().equals("allium")&&args.length>=2&&(args[0].equalsIgnoreCase("addon")||args[0].equalsIgnoreCase("addons"))&&handler instanceof AlliumCommand alliumCommand){
            return alliumCommand.completeAddon(sender,java.util.Arrays.copyOfRange(args,1,args.length));
        }
        if(spec.canonicalName().equals("allium")&&args.length>=2&&args[0].equalsIgnoreCase("hide")){
            if(plugin.getModuleManager().getModule("hide") instanceof codes.castled.allium.module.HideModule hide&&hide.isEnabled())
                return hide.hide().complete(sender,java.util.Arrays.copyOfRange(args,1,args.length));
            return List.of();
        }
        if((spec.canonicalName().equals("channel")||spec.canonicalName().equals("nick"))&&plugin.getModuleManager()!=null){
            if(!sender.hasPermission(spec.basePermission()))return List.of();
            if(spec.canonicalName().equals("channel")&&sender instanceof Player p&&alias.substring(alias.lastIndexOf(':')+1).equals("channel")
                &&plugin.getModuleManager().getModule("chat") instanceof codes.castled.allium.module.ChatModule module&&module.isEnabled()){
                if(args.length<=1)return java.util.stream.Stream.of("join","leave").filter(v->args.length==0||v.startsWith(args[0])).toList();
                if(args.length==2)return module.chat().complete(p,args[1]);
                if(args.length==3)return java.util.stream.Stream.of("read","write").filter(v->v.startsWith(args[2])).toList();
                return List.of();
            }
            if(spec.canonicalName().equals("nick")&&args.length==1&&sender.hasPermission("allium.nick.others")){
                var names=plugin.getPlayerNames();return names==null?List.of():names.complete(sender,args[0],64);
            }
        }
        if(spec.canonicalName().equals("enchant")&&sender.hasPermission("allium.enchant")){
            Player target=sender instanceof Player p?p:null;String prefix=args.length==0?"":args[args.length-1];boolean nameArg=args.length<=1;
            if(args.length==2&&sender.hasPermission("allium.enchant.others")){Player named=plugin.getServer().getPlayerExact(args[0]);if(named!=null&&codes.castled.allium.naming.PlayerNameVisibility.canSee(sender,named)){target=named;nameArg=true;}}
            if(nameArg){var item=target==null?null:target.getInventory().getItemInMainHand();var existing=item==null||item.getItemMeta()==null?java.util.Set.<org.bukkit.enchantments.Enchantment>of():item.getItemMeta() instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta book?book.getStoredEnchants().keySet():item.getItemMeta().getEnchants().keySet();return codes.castled.allium.item.library.EnchantCompletions.names(item,prefix,existing);}
        }
        if(java.util.Set.of("tp","tphere","there").contains(spec.canonicalName())&&sender.hasPermission(spec.basePermission())&&codes.castled.allium.teleport.TeleportTargets.selectors(sender)&&args.length>0&&args[args.length-1].startsWith("@"))return java.util.stream.Stream.of("@p","@r","@s","@a","@e").filter(v->v.startsWith(args[args.length-1])).filter(v->!v.equals("@a")||sender.hasPermission("allium.command.selector.all")||sender.hasPermission("allium.admin")).filter(v->!v.equals("@e")||sender.hasPermission("allium.command.selector.entities")||sender.hasPermission("allium.admin")).toList();
        CommandCompletionContext completionContext = new CommandCompletionContext() {
            @Override
            public List<String> travelNames(boolean warps, String prefix) {
                if (!(sender instanceof Player player) || plugin.getModuleManager()==null
                        || !(plugin.getModuleManager().getModule("travel") instanceof codes.castled.allium.module.TravelModule module)
                        || !module.isEnabled())return List.of();
                return warps?module.travel().completeWarps(player,prefix):module.travel().completeHomes(player,prefix,spec.canonicalName());
            }

            @Override
            public List<String> kitNames(boolean allAdminKits, String prefix) {
                if (plugin.getModuleManager() == null
                        || !(plugin.getModuleManager().getModule("kits") instanceof KitsModule module)
                        || !module.isEnabled() || module.kits() == null) {
                    return List.of();
                }
                return module.kits().completeKits(sender, allAdminKits, prefix);
            }

            @Override
            public List<String> jailNames(String prefix) {
                if (plugin.getModuleManager() == null
                        || !(plugin.getModuleManager().getModule("moderation") instanceof codes.castled.allium.module.ModerationModule module)
                        || !module.isEnabled() || module.discipline() == null) return List.of();
                return module.discipline().completeJails(prefix);
            }

            @Override
            public boolean hasPermission(String permissionNode) {
                return permissionNode == null || permissionNode.isEmpty() || sender.hasPermission(permissionNode);
            }

            @Override
            public List<String> visibleOnlinePlayers() {
                return collectVisibleOnlinePlayers(plugin.getServer(), sender);
            }

            @Override
            public List<String> knownPlayers(String prefix) {
                PlayerNameService names = plugin.getPlayerNames();
                return names == null ? collectVisibleOnlinePlayers(plugin.getServer(), sender).stream()
                        .filter(name -> name.toLowerCase(java.util.Locale.ROOT).startsWith(prefix.toLowerCase(java.util.Locale.ROOT)))
                        .limit(PlayerNameService.COMPLETION_LIMIT).toList()
                        : names.complete(sender, prefix, PlayerNameService.COMPLETION_LIMIT);
            }

            @Override
            public List<String> mailIds(boolean claimableOnly) {
                if (!(sender instanceof Player player) || plugin.getModuleManager() == null
                        || !(plugin.getModuleManager().getModule("mail") instanceof MailModule mail)
                        || !mail.isEnabled() || mail.mail() == null) {
                    return List.of();
                }
                return mail.mail().completeMailbox(player, claimableOnly);
            }
        };

        SpecCommandHandler.AliasTransform completionTransform = handler.transformCompletionArgs(alias, args);
        if (completionTransform instanceof SpecCommandHandler.AliasTransform.NoCompletion) {
            return List.of();
        }
        String[] effectiveArgs = completionTransform instanceof SpecCommandHandler.AliasTransform.Pass pass
                ? pass.args()
                : args;
        List<String> out=spec.complete(completionContext,effectiveArgs);
        out = appendFuzzyOnlinePlayers(spec, completionContext, sender, effectiveArgs, out);
        if(spec.canonicalName().equals("tp")&&args.length==1&&"~".startsWith(args[0])&&sender.hasPermission("allium.tp.position")){
            out=new ArrayList<>(out);out.add("~");
        }
        return out;
    }

    private List<String> appendFuzzyOnlinePlayers(
            CommandSpec spec,
            CommandCompletionContext context,
            CommandSender sender,
            String[] args,
            List<String> existing
    ) {
        if (args.length == 0) return existing;
        String token = args[args.length - 1];
        if (token == null || token.isBlank() || token.startsWith("@")) return existing;
        var activeArgs = spec.arguments();
        var activeChildren = spec.children();
        int offset = 0;
        for (int i = 0; i < args.length - 1; i++) {
            String current = args[i];
            codes.castled.allium.command.spec.CommandNodeSpec matched = null;
            for (var child : activeChildren) {
                if (child.name().equalsIgnoreCase(current)
                        && (child.permissionNode() == null || child.permissionNode().isEmpty()
                        || context.hasPermission(child.permissionNode()))) {
                    matched = child;
                    break;
                }
            }
            if (matched == null) break;
            activeArgs = matched.arguments();
            activeChildren = matched.children();
            offset = i + 1;
        }
        int relative = (args.length - 1) - offset;
        if (relative < 0 || relative >= activeArgs.size()) return existing;
        var argSpec = activeArgs.get(relative);
        if (argSpec.permissionNode() != null && !argSpec.permissionNode().isEmpty()
                && !context.hasPermission(argSpec.permissionNode())) return existing;
        var suggestion = argSpec.suggestion();
        if (suggestion.requiredPermission() != null && !suggestion.requiredPermission().isEmpty()
                && !context.hasPermission(suggestion.requiredPermission())) return existing;
        var source = suggestion.source();
        if (source != codes.castled.allium.command.spec.SuggestionSource.ONLINE_PLAYERS
                && source != codes.castled.allium.command.spec.SuggestionSource.KNOWN_OR_ONLINE_PLAYERS) {
            return existing;
        }
        List<String> fuzzy = codes.castled.allium.naming.OnlinePlayerMatcher.tabComplete(plugin, sender, token);
        if (fuzzy.isEmpty()) return existing;
        List<String> merged = new ArrayList<>(existing);
        for (String name : fuzzy) {
            if (merged.stream().noneMatch(name::equalsIgnoreCase)) {
                merged.add(name);
            }
        }
        return merged;
    }

    public static List<String> collectVisibleOnlinePlayers(Server server, CommandSender sender) {
        if (server == null || server.getOnlinePlayers() == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (Player online : server.getOnlinePlayers()) {
            if (online == null) {
                continue;
            }
            if (!PlayerNameVisibility.canSee(sender, online)) {
                continue;
            }
            String name = online.getName();
            if (name != null && !name.isEmpty()) {
                names.add(name);
            }
        }
        names.sort(Comparator.comparing(s -> s.toLowerCase( java.util.Locale.ROOT)));
        return List.copyOf(names);
    }
}
