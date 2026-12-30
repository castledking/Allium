package codes.castled.allium.hide;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.PluginStart;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.server.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import static codes.castled.allium.hide.BukkitHideGroupEdits.groupPath;

/** Server-thread authorization plus immutable packet-thread snapshots. No disk work in command listeners. */
public final class HideService implements Listener,AutoCloseable {
    public static final String BYPASS="allium.hide.bypass",ADMIN="allium.hide.admin";
    private static final List<String> GROUP_MODES = List.of("whitelist", "blacklist");
    private static final String WORLD_EDIT_POSITION_PERMISSION = "worldedit.selection.pos";
    private enum GroupDecision { ALLOWED, HIDDEN, ALT_DENIED }

    private record CommandLabels(Map<String,List<String>> aliases, Set<String> worldEditPositions) {}

    public record Viewer(HideSettings settings,List<HidePolicy.Group> groups,boolean bypass,Map<String,List<String>> labels,
                         long refreshed,HidePolicy.Group altGroup,Set<String> feedbackRoots,
                         Set<String> worldEditPositions,boolean canSetWorldEditPosition) {
        boolean bypassesCompletionFilters() {
            return bypass && altGroup == null;
        }

        Viewer withFeedbackRoots(Set<String> roots) {
            return new Viewer(settings,groups,bypass,labels,refreshed,altGroup,roots,worldEditPositions,canSetWorldEditPosition);
        }
    }
    private final PluginStart plugin;
    private final HideGroups groups;
    private final HidePermissionResolver permissions;
    private final HideDebug debug;
    private final ThreadPoolExecutor io;
    private final Path file;
    private final ConcurrentHashMap<UUID,Viewer> viewers=new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Player> poll=new ConcurrentLinkedQueue<>(),refresh=new ConcurrentLinkedQueue<>();
    private final Set<UUID> pollTracked=ConcurrentHashMap.newKeySet(),pollInFlight=ConcurrentHashMap.newKeySet(),refreshQueued=ConcurrentHashMap.newKeySet();
    private volatile HideSettings settings;
    private volatile boolean closed;
    private volatile Map<String,Command> commands=Map.of();
    private volatile CommandLabels labels=new CommandLabels(Map.of(),Set.of());
    private TaskHandle timer=TaskHandle.NONE;
    private volatile HidePacketHooks packets;
    private volatile GlyphPackets glyphPackets;
    private volatile YamlConfiguration config;
    private final AtomicBoolean updating=new AtomicBoolean();
    public HideService(PluginStart plugin){this.plugin=plugin;groups=new HideGroups(plugin);permissions=new HidePermissionResolver(plugin);debug=new HideDebug(()->{var log=plugin.logger();return log!=null&&log.debugging(codes.castled.allium.util.AlliumLogger.HIDE);},line->plugin.logger().debug(codes.castled.allium.util.AlliumLogger.HIDE,line));io=plugin.getScheduler().boundedPool("Allium-Hide-Config",1,32);file=ConfigLayout.featureFile(plugin.getDataFolder().toPath(), "hide.yml");}
    public void enable(){
        if(!Files.exists(file))plugin.saveResource(ConfigLayout.path("hide.yml"),false);
        try{config=read();settings=prepare(config,plugin.getConfig());normalize();}catch(Exception invalid){
            plugin.logger().warning("Invalid hide.yml; non-bypass command access is blocked until a valid reload.");
            config=new YamlConfiguration();config.set("settings.enabled",true);config.set("groups.default.whitelist",true);settings=HideSettings.read(config,Map.of());
        }
        var access=CommandMapBridge.inspectPlatformAccess(plugin.getServer(),plugin.logger()::warning);
        if(access!=null&&access.knownCommands()!=null)commands=CommandMapBridge.readableCommands(access.knownCommands(),plugin.logger()::warning);
        refreshLabels();
        plugin.getServer().getPluginManager().registerEvents(this,codes.castled.allium.PluginStart.bukkitPlugin(plugin));installPackets();
        for(Player player:List.copyOf(plugin.getServer().getOnlinePlayers())){enqueuePoll(player);refreshOnOwner(player,true,()->{});}
        timer=plugin.getScheduler().repeatOnServer(()->{if(closed)return false;tick();return true;},50,50);
        logCapability();
    }
    private void normalize()throws IOException{if(!config.contains("settings.use-allium-permission-resolver"))config.set("settings.use-allium-permission-resolver",true);codes.castled.allium.config.YamlFiles.normalize(file,config);}
    public HideSettings settings(){return settings;}
    public Viewer viewer(UUID id){return viewers.get(id);}
    private HideSettings prepare(YamlConfiguration c,ConfigurationSection rootConfig){
        var root=c.getConfigurationSection("groups");Set<String> names=root==null?Set.of():root.getKeys(false).stream().map(v->v.toLowerCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
        HideSettings read=HideSettings.read(c,groups.parents(names),BukkitAltCommandGroup.enabledName(rootConfig));
        HideSettings kept=read.keepingVisible(this::ownsLabel);
        if(kept!=read){var dropped=new ArrayList<>(read.unsafe());dropped.removeAll(kept.unsafe());
            plugin.logger().info("hide.yml unsafe-commands-list names Allium's own "+dropped+"; those stay in the command list sent to players.");}
        return kept;
    }
    /** Whether a plain label is Allium's command (by name or alias) in the server's command map. */
    private boolean ownsLabel(String label){
        try{var command=plugin.getServer().getPluginCommand(label);return command!=null&&command.getPlugin()==plugin;}
        catch(RuntimeException unavailable){return false;}
    }
    private YamlConfiguration read()throws IOException,org.bukkit.configuration.InvalidConfigurationException{if(Files.size(file)>1_048_576)throw new IOException("hide.yml exceeds 1 MiB");var c=new YamlConfiguration();c.load(file.toFile());return c;}
    /** Every observer of a policy change queues a resend, except the event already sending the tree. */
    private Viewer refresh(Player p,boolean update){
        HideSettings active = settings;
        String altName = active.altGroup();
        Set<String> memberships = groups.memberships(p, active.policy().groupNames(), altName);
        HidePolicy.Group altGroup = altName != null && memberships.contains(altName)
                ? active.policy().findGroup(altName) : null;
        if (altGroup != null) {
            memberships = new LinkedHashSet<>(memberships);
            memberships.remove(altName);
        }
        var selected = new ArrayList<>(active.policy().select(memberships));
        if (altGroup != null && !selected.contains(altGroup)) selected.add(altGroup);
        boolean bypass = p.hasPermission(BYPASS);
        if(bypass)selected.add(new HidePolicy.Group("bypass",true,List.of("*"),List.of(),List.of("*")));
        CommandLabels registered = labels;
        Set<String> worldEditPositions = registered.worldEditPositions();
        boolean canSetWorldEditPosition = worldEditPositions.isEmpty() || p.hasPermission(WORLD_EDIT_POSITION_PERMISSION);
        UUID id = p.getUniqueId();
        Viewer old = viewers.get(id);
        boolean changed = old == null || old.settings() != active || old.bypass() != bypass
                || !old.groups().equals(selected) || !Objects.equals(old.altGroup(), altGroup)
                || old.canSetWorldEditPosition() != canSetWorldEditPosition || !old.worldEditPositions().equals(worldEditPositions);
        Set<String> shown = changed ? Set.of() : old.feedbackRoots();
        Viewer next = new Viewer(active,List.copyOf(selected),bypass,registered.aliases(),System.currentTimeMillis(),altGroup,
                shown,worldEditPositions,canSetWorldEditPosition);
        viewers.put(id,next);
        if (update && changed) queueRefresh(p);
        return next;
    }
    private void enqueuePoll(Player p){if(pollTracked.add(p.getUniqueId()))poll.add(p);}
    private void queueRefresh(Player p){if(refreshQueued.add(p.getUniqueId()))refresh.add(p);}
    void tick(){
        long now=System.currentTimeMillis();
        for(int n=Math.min(8,poll.size());n>0;n--){
            Player p=poll.poll();if(p==null)break;
            UUID id=p.getUniqueId();
            if(!pollTracked.contains(id)||!isCurrent(p)){pollTracked.remove(id);continue;}
            poll.add(p);
            var cached=viewers.get(id);
            if((cached==null||now-cached.refreshed()>=2000)&&pollInFlight.add(id)){
                refreshOnOwner(p,true,()->pollInFlight.remove(id));
            }
        }
        for(int n=4;n>0;n--){
            Player p=refresh.poll();if(p==null)break;
            refreshQueued.remove(p.getUniqueId());
            updateCommandsOnOwner(p);
        }
    }
    private void refreshOnOwner(Player p,boolean update,Runnable after){
        if(!BukkitServerThread.isFolia()||plugin.getScheduler()==null){
            try{if(!closed&&isCurrent(p))refresh(p,update);}finally{after.run();}
            return;
        }
        var owner=BukkitServerThread.entity(plugin,p);
        if(owner.isServerThread()){
            try{if(!closed&&isCurrent(p))refresh(p,update);}finally{after.run();}
            return;
        }
        TaskHandle handle=plugin.getScheduler().runOn(owner,()->{
            try{if(!closed&&isCurrent(p))refresh(p,update);}finally{after.run();}
        },after,0L);
        if(handle==TaskHandle.NONE)after.run();
    }
    private void updateCommandsOnOwner(Player p){
        if(!BukkitServerThread.isFolia()||plugin.getScheduler()==null){
            if(!closed&&isCurrent(p))p.updateCommands();
            return;
        }
        var owner=BukkitServerThread.entity(plugin,p);
        if(owner.isServerThread()){
            if(!closed&&isCurrent(p))p.updateCommands();
            return;
        }
        plugin.getScheduler().runOn(owner,()->{if(!closed&&isCurrent(p))p.updateCommands();},()->{},0L);
    }
    private boolean isCurrent(Player p){
        if(!p.isOnline())return false;
        Player current=plugin.getServer().getPlayer(p.getUniqueId());
        return current==null||current==p;
    }
    private void installPackets(){
        if(packets!=null)return;
        try{if(plugin.getServer().getPluginManager().isPluginEnabled("packetevents")||plugin.getServer().getPluginManager().isPluginEnabled("PacketEvents")){packets=new HidePackets(this,plugin);glyphPackets=new GlyphPackets();}}
        catch(LinkageError|RuntimeException unavailable){plugin.logger().warning("Hide packet filtering unavailable; scoped completion roots are withheld from client trees.");}
    }
    private void logCapability(){if(settings.enabled())plugin.logger().info("Hide execution/root filtering enabled; packet filtering="+(packets!=null)+". Native command permissions remain authoritative.");}
    public Set<String> scopedRoots(Viewer v){
        if(v==null||v.bypassesCompletionFilters()||!v.settings().enabled())return Set.of();var out=new LinkedHashSet<String>();
        for(var group:v.groups())for(String path:group.completions())if(path.contains(" ")){String r=HidePolicy.rootOfPath(path);out.add(r);out.add(HidePolicy.plainOfPath(r));}
        return Set.copyOf(out);
    }
    private void refreshLabels(){
        var aliases = new HashMap<String,List<String>>();
        var worldEditPositions = new HashSet<String>();
        for (var entry : commands.entrySet()) {
            Command command = entry.getValue();
            if (!(command instanceof PluginIdentifiableCommand identifiable)) continue;
            String owner = identifiable.getPlugin().getName().toLowerCase(Locale.ROOT);
            String label = entry.getKey();
            aliases.put(label,List.of(owner+":"+HidePolicy.plainOfPath(label),owner+":"+command.getName().toLowerCase(Locale.ROOT)));
            if ((owner.equals("worldedit") || owner.equals("fastasyncworldedit"))
                    && WORLD_EDIT_POSITION_PERMISSION.equals(command.getPermission())) {
                worldEditPositions.add(label);
            }
        }
        labels = new CommandLabels(Map.copyOf(aliases),Set.copyOf(worldEditPositions));
    }
    private List<String> variants(String path){
        var out=new ArrayList<String>();path=HidePolicy.normalizePath(path);out.add(path);String label=HidePolicy.rootOfPath(path),args=path.substring(label.length());Command command=commands.get(label);
        if(command instanceof PluginIdentifiableCommand pc){String owner=pc.getPlugin().getName().toLowerCase(Locale.ROOT);out.add(owner+":"+HidePolicy.plainOfPath(label)+args);out.add(owner+":"+command.getName().toLowerCase(Locale.ROOT)+args);}
        return out;
    }
    private boolean groupAllows(Viewer v,String path,boolean completion){
        return groupDecision(v,variants(path),completion) == GroupDecision.ALLOWED;
    }

    private static boolean rankBlacklistDenies(Viewer v,List<String> paths,boolean completion) {
        for (var group : v.groups()) {
            if (group != v.altGroup() && !group.whitelist()
                    && paths.stream().anyMatch(path -> !group.allowsNormalized(path,completion))) return true;
        }
        return false;
    }

    private static GroupDecision groupDecision(Viewer v,List<String> paths,boolean completion) {
        HidePolicy.Group alt = v.altGroup();
        if (alt != null && !alt.whitelist()) {
            List<String> rules = completion ? alt.completions() : alt.commands();
            if (paths.stream().anyMatch(path -> HidePolicy.matchesNormalized(rules,path,false))) {
                return GroupDecision.ALT_DENIED;
            }
        }
        if (rankBlacklistDenies(v,paths,completion)) return GroupDecision.HIDDEN;

        boolean hasRankWhitelist = false;
        for (var group : v.groups()) {
            if (!group.whitelist()) continue;
            if (group != alt) hasRankWhitelist = true;
            if (paths.stream().anyMatch(path -> group.allowsNormalized(path,completion))) return GroupDecision.ALLOWED;
        }
        return hasRankWhitelist ? GroupDecision.HIDDEN : GroupDecision.ALLOWED;
    }

    private static boolean passesCompletionFilters(Viewer v,String root) {
        HideSettings s = v.settings();
        if (!s.namespacedVisible(root,v.bypass())) return false;
        if (v.bypassesCompletionFilters()) return true;
        if (s.removeUnsafe() && s.unsafe().contains(root)) return false;
        return !s.filterSuggestions() || s.suggestionPrefixes().stream().noneMatch(root::startsWith);
    }
    /** Pure snapshot check used by Netty packet listeners, without Bukkit permission/provider calls. */
    public static boolean packetVisible(Viewer v,String path){
        if(v==null)return false;HideSettings s=v.settings();if(!s.enabled())return true;
        String normalized=HidePolicy.normalizePath(path),root=HidePolicy.rootOfPath(normalized);
        if(!passesCompletionFilters(v,root))return false;
        if(v.feedbackRoots().contains(root))return normalized.equals(root);
        if(!v.canSetWorldEditPosition()&&v.worldEditPositions().contains(root))return false;
        if(v.bypassesCompletionFilters())return true;
        String suffix=normalized.substring(root.length());
        var variants=new ArrayList<String>();variants.add(normalized);for(String label:v.labels().getOrDefault(root,List.of()))variants.add(label+suffix);
        return groupDecision(v,variants,true) == GroupDecision.ALLOWED;
    }

    /** A slash-shaped WorldEdit literal is identifiable even when the response has no known input range. */
    static boolean unmatchedSuggestionVisible(Viewer viewer,String candidate) {
        String label = HidePolicy.normalizePath(candidate);
        if (label.indexOf('/') < 0) return true;
        if (label.startsWith("//")) label = HidePolicy.normalize(label);
        return !viewer.worldEditPositions().contains(label) || packetVisible(viewer,label);
    }
    private boolean visible(Player p,Viewer v,String path){return visible(p,v,path,null,null);}
    private boolean visible(Player p,Viewer v,String path,Map<String,Boolean> memo){return visible(p,v,path,memo,null);}
    /**
     * {@code memo} (per batch) reuses one resolver decision for arguments that cannot change it, and
     * {@code batch} shares the player's permission lookups across every label checked in one go.
     */
    private boolean visible(Player p,Viewer v,String path,Map<String,Boolean> memo,HidePermissionResolver.Batch batch){
        if(!v.settings().enabled())return true;
        String normalized=HidePolicy.normalizePath(path),root=HidePolicy.rootOfPath(normalized);
        if(!passesCompletionFilters(v,root))return false;
        if(v.feedbackRoots().contains(root))return normalized.equals(root);
        if(!v.bypassesCompletionFilters()){
            if(!groupAllows(v,normalized,true))return false;
        }
        if(!v.settings().useResolver()||commands.isEmpty())return true;
        if(v.bypass()&&!commands.containsKey(root))return true;
        HidePermissionResolver.Batch shared=batch!=null?batch:permissionBatch(p,v);
        if(memo==null)return permissions.resolve(shared,normalized,commands,v.settings().permissionOverrides()).allowed();
        String key=permissions.decisionKey(commands.get(root),normalized);
        Boolean known=memo.get(key);if(known!=null)return known;
        boolean allowed=permissions.resolve(shared,normalized,commands,v.settings().permissionOverrides()).allowed();memo.put(key,allowed);return allowed;
    }
    private GroupDecision executionRules(Viewer v,String line) {
        if (!v.settings().enabled()) return GroupDecision.ALLOWED;
        if (v.bypass() && v.settings().blockNamespacedForBypass() && HidePolicy.rootOfPath(line).contains(":")) {
            return GroupDecision.HIDDEN;
        }
        return groupDecision(v,variants(line),false);
    }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void command(PlayerCommandPreprocessEvent event){
        if(closed||!settings.enabled())return;
        Player p=event.getPlayer();String line=HidePolicy.normalize(event.getMessage());Viewer v=refresh(p,true);
        GroupDecision rules = executionRules(v,line);
        if (rules != GroupDecision.ALLOWED) {
            event.setCancelled(true);
            debug.refused(p.getName(), line, rules == GroupDecision.ALT_DENIED ? "their alt group does not allow it" : "a hide group rule does not allow it");
            if (rules == GroupDecision.ALT_DENIED) refuse(p,line);
            else unknown(p,line);
            return;
        }
        if(!v.settings().enabled()||!v.settings().useResolver())return;
        // A player who bypasses Hide is never checked, but while Hide's debug lines are on, the commands they
        // run are still looked up, so staff testing commands find the ones without a permission.
        boolean bypass=v.bypassesCompletionFilters();
        if(bypass&&!debug.on())return;
        var decision=permissions.resolve(permissionBatch(p,v),line,commands,v.settings().permissionOverrides());
        if(debug.on()&&(decision.permission()==null||decision.permission().isBlank())){
            Command command=commands.get(decision.label());
            if(command!=null)debug.unnamed(v.settings(),p.getName(),decision,BukkitCommandOwners.ownerOf(command,decision.label(),commands));
        }
        if(!bypass&&!decision.allowed()){
            event.setCancelled(true);debug.refused(p.getName(),line,HideDebug.deniedBy(decision));refuse(p,line);
        }
    }
    private HidePermissionResolver.Batch permissionBatch(Player player, Viewer viewer) {
        HidePolicy.Group alt = viewer.altGroup();
        return permissions.batch(player, alt == null || !viewer.settings().enabled() || !viewer.settings().useResolver()
                ? null : alt.name());
    }
    private void refuse(Player player,String line) {
        String root = HidePolicy.rootOfPath(line);
        if (commands.containsKey(root)) plugin.getMessageManager().send(player,Messages.HIDE_NO_PERMISSION,"{cmd}",root);
        else unknown(player,line);
    }

    private HidePermissionResolver.Decision resolveCommand(Player player,Viewer viewer,String line) {
        GroupDecision rules = executionRules(viewer,line);
        if (rules == GroupDecision.ALLOWED) {
            return permissions.resolve(permissionBatch(player,viewer),line,commands,viewer.settings().permissionOverrides());
        }
        var source = rules == GroupDecision.ALT_DENIED ? HidePermissionResolver.Source.ALT_GROUP
                : HidePermissionResolver.Source.HIDE_GROUP;
        String label = HidePolicy.rootOfPath(line);
        String mapped = BukkitCommandPermissions.mappedPermission(commands.get(label), label, viewer.settings().permissionOverrides());
        return new HidePermissionResolver.Decision(false, source, mapped, label);
    }
    public record HelpEntry(String path,String owner,String description,String usage,String permission) {
        public HelpEntry(String path,String owner,String description){this(path,owner,description,"/"+path,"");}
        public static HelpEntry of(PluginStart plugin,String path,Command command,String resolvedPermission){
            String owner=command instanceof PluginIdentifiableCommand pc?pc.getPlugin().getName():"Minecraft";
            String desc=Objects.toString(command.getDescription(),"").trim();
            String usage=normalizeUsage(command.getUsage(),path);
            String perm=resolvedPermission!=null&&!resolvedPermission.isBlank()?resolvedPermission.trim():Objects.toString(command.getPermission(),"").trim();
            if(plugin!=null&&plugin.getCommandManager()!=null&&owner.equalsIgnoreCase(plugin.getName())){
                String root=HidePolicy.root(path);
                var specOpt=plugin.getCommandManager().getFamilyPolicy().findSpec(root);
                if(specOpt.isPresent()){
                    var spec=specOpt.get();
                    if(desc.isBlank()&&spec.description()!=null)desc=spec.description().trim();
                    if((usage.isBlank()||usage.equals("/"+path))&&spec.selfUsage()!=null&&!spec.selfUsage().isBlank())usage=spec.selfUsage().trim();
                    if(perm.isBlank()&&spec.basePermission()!=null)perm=spec.basePermission().trim();
                }
            }
            if(usage.isBlank())usage="/"+path;
            return new HelpEntry(path,owner,desc,usage,perm);
        }
        public static String normalizeUsage(String raw,String path){
            if(raw==null||raw.isBlank())return "/"+path;
            String line=raw.lines().map(String::trim).filter(l->!l.isEmpty()).findFirst().orElse("");
            if(line.isEmpty())return "/"+path;
            String expanded=line.replaceAll("(?i)<command>",java.util.regex.Matcher.quoteReplacement(path));
            return expanded.startsWith("/")?expanded:"/"+expanded;
        }
    }
    public List<HelpEntry> helpEntries(CommandSender sender){
        Viewer v=sender instanceof Player p?refresh(p,true):null;
        // One batch for the whole list: the player's permissions and LuckPerms data are read once.
        HidePermissionResolver.Batch batch=sender instanceof Player p?permissionBatch(p,v):null;
        var out=new TreeMap<String,HelpEntry>();
        for(var entry:commands.entrySet()){
            String root=entry.getKey();if(root.contains(":"))continue;Command command=entry.getValue();
            if(disabledCommand(root,command))continue;
            var candidates=new LinkedHashSet<String>();candidates.add(root);
            if(v!=null&&v.settings().enabled()){
                List<String> labels=null;
                for(var group:v.groups())for(String rule:group.completions()){
                    if(!rule.contains(" ")||rule.contains("*"))continue;
                    String ruleRoot=HidePolicy.rootOfPath(rule);if(labels==null)labels=variants(root);
                    if(ruleRoot.equals(root)||labels.contains(ruleRoot))candidates.add(root+rule.substring(rule.indexOf(' ')));
                }
            }
            for(String path:candidates){
                if(v!=null&&v.settings().enabled()&&(!packetVisible(v,path)||!groupAllows(v,path,false)))continue;
                String resolvedPerm=null;boolean allowed;
                if(v!=null&&v.settings().enabled()){
                    if(!v.settings().useResolver()){allowed=true;}
                    else{var decision=permissions.resolve(batch,path,commands,v.settings().permissionOverrides());allowed=decision.allowed();resolvedPerm=decision.permission();}
                }else{allowed=command.testPermissionSilent(sender);}
                if(allowed)out.put(path,HelpEntry.of(plugin,path,command,resolvedPerm));
            }
        }
        return List.copyOf(out.values());
    }
    private boolean disabledCommand(String root, Command command) {
        return plugin != null && plugin.getCommandManager() != null && command instanceof PluginIdentifiableCommand pc
                && pc.getPlugin().getName().equalsIgnoreCase(plugin.getName())
                && plugin.getCommandManager().getFamilyPolicy().isDisabled(root);
    }
    private void unknown(Player player,String line){
        String root=HidePolicy.rootOfPath(line);String suggestion=root.contains(":")?null:closest(root,helpEntries(player).stream().map(HelpEntry::path).toList());
        plugin.getMessageManager().send(player,suggestion==null?Messages.HIDE_UNKNOWN:Messages.HIDE_SUGGESTION,"{cmd}",root,"{suggestion}",Objects.toString(suggestion,""));
    }
    static String closest(String input,List<String> allowed){
        return HidePolicyEngine.closest(input,allowed);
    }

    private Set<String> feedbackRoots(Viewer viewer,Collection<String> offered,HidePermissionResolver.Batch batch) {
        if (viewer.altGroup() == null || viewer.settings().altFeedbackRoots().isEmpty()) return Set.of();
        var roots = new LinkedHashSet<String>();
        Set<String> offeredRoots = new HashSet<>(offered);
        for (String root : viewer.settings().altFeedbackRoots()) {
            if (!commands.containsKey(root) || !passesCompletionFilters(viewer,root)
                    || rankBlacklistDenies(viewer,variants(root),true)) continue;
            if (!offeredRoots.contains(root) || executionRules(viewer,root) == GroupDecision.ALT_DENIED
                    || viewer.settings().useResolver()
                    && !permissions.resolve(batch,root,commands,viewer.settings().permissionOverrides()).allowed()) {
                roots.add(root);
            }
        }
        return Collections.unmodifiableSet(roots);
    }

    @EventHandler(priority=EventPriority.HIGHEST) public void roots(PlayerCommandSendEvent event){
        if(closed)return;
        refreshLabels();
        Player player=event.getPlayer();
        Viewer current=refresh(player,false);
        if(!current.settings().enabled())return;
        // The whole command list is one batch: permission lookups once, one decision per distinct key.
        var memo=new HashMap<String,Boolean>();var batch=permissionBatch(player,current);
        Viewer viewer=current.withFeedbackRoots(feedbackRoots(current,event.getCommands(),batch));
        viewers.replace(player.getUniqueId(),current,viewer);
        Set<String> scoped=scopedRoots(viewer);
        event.getCommands().removeIf(label->!visible(player,viewer,label,memo,batch)
                ||packets==null&&scoped.contains(HidePolicy.plainOfPath(label))&&!viewer.feedbackRoots().contains(label));
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void completions(TabCompleteEvent event){
        if(closed||!settings.enabled()||!(event.getSender() instanceof Player p)||!event.getBuffer().startsWith("/"))return;
        Viewer v=event.isAsynchronous()?viewers.get(p.getUniqueId()):refresh(p,true);String buffer=event.getBuffer();
        var memo=new HashMap<String,Boolean>();var batch=event.isAsynchronous()?null:permissionBatch(p,v);
        event.setCompletions(event.getCompletions().stream().filter(value->{String path=HidePolicy.suggestionPath(buffer,value,-1);return event.isAsynchronous()?packetVisible(v,path):visible(p,v,path,memo,batch);}).toList());
    }
    @EventHandler public void joined(PlayerJoinEvent event){enqueuePoll(event.getPlayer());refresh(event.getPlayer(),true);}
    @EventHandler public void quit(PlayerQuitEvent event){UUID id=event.getPlayer().getUniqueId();viewers.remove(id);pollTracked.remove(id);pollInFlight.remove(id);refreshQueued.remove(id);HidePacketHooks currentPackets=packets;if(currentPackets!=null)currentPackets.forget(id);}
    @EventHandler public void pluginEnabled(PluginEnableEvent event){refreshLabels();if(event.getPlugin().getName().equalsIgnoreCase("packetevents")){installPackets();for(Player p:List.copyOf(plugin.getServer().getOnlinePlayers()))queueRefresh(p);}}
    @EventHandler public void pluginDisabled(PluginDisableEvent event){if(event.getPlugin().getName().equalsIgnoreCase("packetevents")&&packets!=null){packets.close();packets=null;if(glyphPackets!=null){glyphPackets.close();glyphPackets=null;}for(Player p:List.copyOf(plugin.getServer().getOnlinePlayers()))queueRefresh(p);}}
    /**
     * Reads and validates {@code hide.yml} without mutating live hide state or scheduling async work.
     * Used by {@code /allium reload} so invalid hide settings reject the reload before any changes publish.
     */
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload()
            throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        return prepareReload(plugin.getConfig());
    }
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(ConfigurationSection rootConfig)
            throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        if (updating.get()) {
            throw new IllegalStateException("another hide reload or edit is currently in progress");
        }
        YamlConfiguration next = read();
        HideSettings prepared = prepare(next,rootConfig);
        return codes.castled.allium.config.ReloadCoordinator.Prepared.of(() -> {
            if (closed) return;
            config = next;
            settings = prepared;
            refreshLabels();
            for (Player p : List.copyOf(plugin.getServer().getOnlinePlayers())) {
                refreshOnOwner(p, true, () -> {});
            }
            logCapability();
        });
    }
    public void reload(){update(null,null);}
    private void update(CommandSender actor,Consumer<YamlConfiguration> edit){
        updateWithMessage(actor, edit == null ? null : config -> {
            edit.accept(config);
            return Messages.HIDE_UPDATED;
        });
    }
    private void updateWithMessage(CommandSender actor, Function<YamlConfiguration, Messages> edit) {
        if(!updating.compareAndSet(false,true)){if(actor!=null)send(actor,Messages.HIDE_BUSY);return;}
        try{io.execute(()->{
            try{YamlConfiguration next=read();Messages success=edit==null?Messages.HIDE_RELOADED:edit.apply(next);
                plugin.getScheduler().runOnServer(()->{
                    if(closed){updating.set(false);return;}
                    try{HideSettings prepared=prepare(next,plugin.getConfig());
                        io.execute(()->{try{
                            if(edit!=null)save(next);
                            plugin.getScheduler().runOnServer(()->{
                                if(closed){updating.set(false);return;}
                                String oldHint = settings.enabled() ? settings.hint() : "";
                                String newHint = prepared.enabled() ? prepared.hint() : "";
                                config=next;settings=prepared;refreshLabels();updating.set(false);
                                for(Player p:List.copyOf(plugin.getServer().getOnlinePlayers()))refreshOnOwner(p,true,()->{});
                                logCapability();
                                if (!Objects.equals(oldHint, newHint)) {
                                    plugin.refreshResourcePack(line -> {
                                        if (actor != null) UtilitySupport.onOwner(plugin, actor, () -> {
                                            if (!closed) codes.castled.allium.text.TextSender.send(actor, line);
                                        });
                                    });
                                }
                                if(actor!=null){send(actor,success);audit(actor,"applied");}
                            });
                        }catch(Exception failure){failed(actor,failure);}});
                    }catch(Exception invalid){updating.set(false);plugin.logger().warning("Hide reload refused: "+invalid.getMessage());if(actor!=null)send(actor,Messages.HIDE_FAILED);}
                });
            }catch(Exception invalid){failed(actor,invalid);}
        });}catch(RejectedExecutionException busy){updating.set(false);if(actor!=null)send(actor,Messages.HIDE_BUSY);}
    }
    private void failed(CommandSender actor,Exception failure){plugin.logger().warning("Hide update failed: "+failure.getClass().getSimpleName());plugin.getScheduler().runOnServer(()->{if(closed){updating.set(false);return;}updating.set(false);if(actor!=null)send(actor,Messages.HIDE_FAILED);});}
    private void save(YamlConfiguration next)throws IOException{
        byte[] before=Files.readAllBytes(file);Path temp=Files.createTempFile(file.getParent(),".allium-hide-",".tmp");
        try{Files.writeString(temp,next.saveToString(),java.nio.charset.StandardCharsets.UTF_8);Files.write(file.resolveSibling("hide.yml.before-edit"),before);Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally{Files.deleteIfExists(temp);}
    }
    private String yesNo(boolean value){return plugin.getMessageManager().resolve(value?Messages.INFO_YES:Messages.INFO_NO);}
    private void send(CommandSender to,Messages key,String... args){
        UtilitySupport.onOwner(plugin,to,()->{if(!closed&&(!(to instanceof Player p)||p.isOnline()))plugin.getMessageManager().send(to,key,args);});
    }
    private HideAdmin.Output report(CommandSender actor) {
        return (key, fallback, args) -> plugin.getMessageManager().send(actor, Messages.fromKey(key), args);
    }

    private void userInfo(CommandSender actor, Player target) {
        Viewer viewer = refresh(target, true);
        HideSettings active = viewer.settings();
        // The synthetic wildcard used for bypass is not a group the player belongs to.
        var selected = viewer.groups().stream().filter(g -> active.policy().findGroup(g.name()) == g).toList();
        var batch = permissionBatch(target, viewer);
        Set<String> available = HideAdmin.availableCommands(commands.keySet(), active.enabled() ? selected : List.of(), path -> {
            String root = HidePolicy.rootOfPath(path);
            Command command = commands.get(root);
            if (command == null || disabledCommand(root, command) || executionRules(viewer, path) != GroupDecision.ALLOWED) {
                return false;
            }
            if (!active.enabled() || !active.useResolver() || viewer.bypassesCompletionFilters()) {
                return command.testPermissionSilent(target);
            }
            return permissions.resolve(batch, path, commands, active.permissionOverrides()).allowed();
        });
        String name = target.getName();
        UtilitySupport.onOwner(plugin, actor, () -> {
            if (!closed) HideAdmin.userInfo(name, selected, yesNo(active.enabled()), yesNo(viewer.bypass()), available,
                    plugin.getMessageManager().resolve(Messages.INFO_NONE), report(actor));
        });
    }

    public void admin(CommandSender actor,String[] args){admin(actor,args,usage->UtilitySupport.onOwner(plugin,actor,()->plugin.getMessageManager().send(actor,Messages.INVALID_ARGS,"{usage}",usage)));}
    /** {@code usage} shows the usage card for the narrowest form that was wrong ({@code /allium hide group}). */
    public void admin(CommandSender actor,String[] args,java.util.function.Consumer<String> usage){
        if(!actor.hasPermission(ADMIN)){send(actor,Messages.NO_PERMISSION);return;}
        try{
            if(args.length==0||args[0].equals("status")){send(actor,Messages.HIDE_STATUS,"{enabled}",yesNo(settings.enabled()),"{groups}",settings.policy().groupNames().isEmpty()?plugin.getMessageManager().resolve(Messages.INFO_NONE):String.join(", ",settings.policy().groupNames()),"{filter}",yesNo(packets!=null));return;}
            if(args[0].equals("reload")&&args.length==1){update(actor,null);return;}
            if(args[0].equals("enabled")&&args.length==2&&Set.of("true","false").contains(args[1])){boolean on=Boolean.parseBoolean(args[1]);audit(actor,"enabled");update(actor,c->c.set("settings.enabled",on));return;}
            boolean info = args[0].equals("user") && args.length == 3 && args[2].equals("info");
            if (info || args[0].equals("resolve") && args.length >= 3) {
                Player target = plugin.getServer().getPlayerExact(args[1]);
                if (target == null || !PlayerNameVisibility.canSeeTarget(actor, target)) {
                    send(actor, Messages.CHAT_PLAYER_NOT_FOUND);
                    return;
                }
                String line = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                UtilitySupport.onTarget(plugin, actor, target, () -> {
                    if (info) {
                        userInfo(actor, target);
                        return;
                    }
                    var d = resolveCommand(target, refresh(target, true), HidePolicy.normalize(line));
                    send(actor, Messages.HIDE_PERMISSION, "{player}", target.getName(), "{command}", "/" + d.label(),
                            "{source}", d.source().name().toLowerCase(Locale.ROOT).replace('_', ' '),
                            "{permission}", d.permission() == null ? plugin.getMessageManager().resolve(Messages.INFO_NONE) : d.permission(),
                            "{allowed}", yesNo(d.allowed()));
                }, () -> send(actor, Messages.CHAT_PLAYER_NOT_FOUND));
                return;
            }
            if (args[0].equals("fix") && args.length == 3) {
                String label = HidePolicy.root(args[1]);
                audit(actor, "permission-map");
                update(actor, c -> BukkitCommandPermissions.setMapping(c, label, args[2]));
                return;
            }
            if (args[0].equals("unfix") && args.length == 2) {
                String label = HidePolicy.root(args[1]);
                audit(actor, "permission-unmap");
                update(actor, c -> BukkitCommandPermissions.setMapping(c, label, null));
                return;
            }
            if (args[0].equals("creategroup") && (args.length == 2 || args.length == 3 && GROUP_MODES.contains(args[2]))) {
                createGroup(actor, args[1], args.length == 2 || args[2].equals("whitelist"));
                return;
            }
            if (args[0].equals("removegroup") && args.length == 2) {
                String name = args[1];
                audit(actor, "group-delete");
                update(actor, c -> BukkitHideGroupEdits.removeGroup(c, name));
                return;
            }
            if(args[0].equals("group")){groupAdmin(actor,Arrays.copyOfRange(args,1,args.length),usage);return;}
        }catch(IllegalArgumentException invalid){send(actor,Messages.HIDE_FAILED);return;}
        if (!closed) {
            boolean known = Set.of("enabled", "resolve", "user", "fix", "unfix", "creategroup", "removegroup").contains(args[0]);
            usage.accept(known ? "/allium hide " + args[0] : "/allium hide");
        }
    }
    private void createGroup(CommandSender actor, String name, boolean whitelist) {
        audit(actor, "group-create");
        update(actor, c -> BukkitHideGroupEdits.createGroup(c, name, whitelist));
    }
    private void groupAdmin(CommandSender actor,String[] args,java.util.function.Consumer<String> usage){
        if(args.length<2){usage.accept("/allium hide group");return;}String name=args[0].toLowerCase(Locale.ROOT),action=args[1];
        if(!name.matches("[a-z0-9_-]{1,64}"))throw new IllegalArgumentException("group name");
        if (action.equals("create") && args.length == 3 && GROUP_MODES.contains(args[2])) {
            createGroup(actor, name, args[2].equals("whitelist"));
            return;
        }
        var definition = settings.policy().definition(name);
        if (definition == null) throw new IllegalArgumentException("unknown group");
        if (action.equals("list") && args.length == 2) {
            HideAdmin.listGroup(definition, plugin.getMessageManager().resolve(Messages.INFO_NONE), report(actor));
            return;
        }
        if(action.equals("whitelist")&&args.length==3&&Set.of("true","false").contains(args[2])){audit(actor,"group-mode");update(actor,c->c.set(groupPath(c,name)+".whitelist",Boolean.parseBoolean(args[2])));return;}
        if (action.equals("inherit") && args.length == 3) {
            audit(actor, "group-inherit");
            update(actor, c -> BukkitHideGroupEdits.addParent(c, name, args[2]));
            return;
        }
        if(action.equals("inherit")&&args.length==4&&Set.of("commands","tabcompletes").contains(args[2])){audit(actor,"group-inherit");update(actor,c->c.set(groupPath(c,name)+".inherits."+args[2],Arrays.stream(args[3].split(",")).filter(v->!v.isBlank()).toList()));return;}
        if(!Set.of("add","remove","check").contains(action)||args.length<3){usage.accept("/allium hide group");return;}
        boolean defaultScope = !args[2].startsWith("-");
        int start=2;String flag="-tc";if(!defaultScope){flag=args[start++];if(!Set.of("-c","-t","-tc","-ct").contains(flag))throw new IllegalArgumentException("scope");}
        if(start>=args.length)throw new IllegalArgumentException("rule missing");List<String> rules=Arrays.stream(String.join(" ",Arrays.copyOfRange(args,start,args.length)).split(",")).map(HidePolicy::normalize).toList();
        var scopes=flag.equals("-c")?List.of("commands"):flag.equals("-t")?List.of("tabcompletes"):List.of("commands","tabcompletes");
        if(action.equals("check")){var g=settings.policy().select(List.of(name)).get(0);for(String rule:rules)send(actor,Messages.HIDE_CHECK,"{group}",name,"{rule}",rule,"{command}",yesNo(g.allowsNormalized(rule,false)),"{tab}",yesNo(g.allowsNormalized(rule,true)));return;}
        audit(actor, "group-" + action);
        updateWithMessage(actor, c -> BukkitHideGroupEdits.changeRules(c, name, scopes, rules, action.equals("add"), defaultScope)
                ? Messages.HIDE_ADDED_FOLLOWING_COMMANDS : Messages.HIDE_UPDATED);
    }
    private void audit(CommandSender actor,String action){plugin.logger().info("Hide settings action="+action+" actor="+(actor instanceof Player p?p.getUniqueId():"CONSOLE"));}
    public List<String> complete(CommandSender actor,String[] args){
        if(!actor.hasPermission(ADMIN))return List.of();String prefix=args.length==0?"":args[args.length-1].toLowerCase(Locale.ROOT);Collection<String> values=List.of();
        if(args.length<=1)values=List.of("status","reload","enabled","group","user","resolve","fix","unfix","creategroup","removegroup");
        else if (args[0].equals("creategroup") && args.length == 3) values = GROUP_MODES;
        else if (args[0].equals("removegroup") && args.length == 2) values = settings.policy().groupNames();
        else if (args[0].equals("group")) {
            if (args.length == 2) values = settings.policy().groupNames();
            else if (args.length == 3) values = List.of("create", "list", "add", "remove", "check", "whitelist", "inherit");
            else if (args[2].equals("add") || args[2].equals("remove")) {
                return HideAdmin.completeRules(settings.policy().definition(args[1]), args[2].equals("add"),
                        String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
            }
            else if (args.length == 4) values = switch (args[2]) {
                case "create" -> GROUP_MODES;
                case "inherit" -> BukkitHideGroupEdits.inheritanceTargets(settings.policy().groupNames(), args[1]);
                case "whitelist" -> List.of("true", "false");
                case "check" -> List.of("-c", "-t", "-tc");
                default -> List.of();
            };
            else if (args.length == 5 && args[2].equals("inherit") && Set.of("commands", "tabcompletes").contains(args[3])) {
                values = settings.policy().groupNames().stream().filter(group -> !group.equalsIgnoreCase(args[1])).toList();
            }
        }
        else if(args[0].equals("enabled"))values=List.of("true","false");
        else if ((args[0].equals("resolve") || args[0].equals("user")) && args.length == 2) {
            values = plugin.getServer().getOnlinePlayers().stream().filter(p -> PlayerNameVisibility.canSeeTarget(actor, p))
                    .map(Player::getName).toList();
        }
        else if (args[0].equals("user") && args.length == 3) values = List.of("info");
        else if(Set.of("fix","unfix").contains(args[0])&&args.length==2)values=commands.keySet();
        return values.stream().filter(v->v.toLowerCase(Locale.ROOT).startsWith(prefix)).sorted().limit(128).toList();
    }
    @Override public void close(){closed=true;timer.cancel();HandlerList.unregisterAll(this);HidePacketHooks currentPackets=packets;packets=null;if(currentPackets!=null)currentPackets.close();if(glyphPackets!=null){glyphPackets.close();glyphPackets=null;}io.shutdown();viewers.clear();poll.clear();pollTracked.clear();pollInFlight.clear();refresh.clear();refreshQueued.clear();}
}
