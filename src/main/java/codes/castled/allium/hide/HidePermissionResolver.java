package codes.castled.allium.hide;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.SpecCommandHandler;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Predicate;

/** Inspects public permission metadata; UNKNOWN delegates to the command's native enforcement. */
public final class HidePermissionResolver {
    public enum Source { BUKKIT, ALLIUM, PAPER_BASIC, BRIGADIER, NIGHTCORE, LUCKPERMS, REGISTERED, EFFECTIVE, OVERRIDE, HIDE_GROUP, ALT_GROUP, UNKNOWN }
    public record Decision(boolean allowed,Source source,String permission,String label) {}
    private final PluginStart plugin;
    private Registered registeredCache=Registered.EMPTY;
    private long registeredAt;
    public HidePermissionResolver(PluginStart plugin){this.plugin=plugin;}

    /**
     * The server's registered permission names, lower-cased, and, per plugin prefix ({@code owner.}),
     * those that name a command ({@code ...command...}), which is all {@link #candidates} reads. Built at
     * most once a second, so resolving a whole command list scans the permission registry once.
     */
    record Registered(Set<String> all,Map<String,List<String>> commandKeysByOwner){
        static final Registered EMPTY=new Registered(Set.of(),Map.of());
        static Registered of(Collection<? extends Permission> permissions){
            var all=new HashSet<String>();var byOwner=new HashMap<String,List<String>>();
            for(Permission permission:permissions){
                String name=permission.getName().toLowerCase(Locale.ROOT);all.add(name);
                int dot=name.indexOf('.');if(dot<=0||!name.contains(".command."))continue;
                byOwner.computeIfAbsent(name.substring(0,dot),k->new ArrayList<>()).add(name);
            }
            byOwner.replaceAll((k,v)->List.copyOf(v));
            return new Registered(Set.copyOf(all),Map.copyOf(byOwner));
        }
        List<String> commandKeys(String owner){return commandKeysByOwner.getOrDefault(owner,List.of());}
    }

    /**
     * What one run over many commands for one player shares (a {@code /help} list, the command tree sent
     * on join, a completion batch): the player's effective permissions and their LuckPerms data, each read
     * once instead of once per command. Use a batch on one thread for one operation, then drop it.
     */
    public static final class Batch{
        final Player player;private Set<String> effective;private LuckPermsView luckPerms;private boolean luckPermsRead;
        private final Predicate<String> altDenials;
        Batch(Player player,String altGroup){
            this.player=player;
            this.altDenials=BukkitAltCommandGroup.permissionDenials(player,altGroup);
        }
        boolean altDenies(String permission){return BukkitAltCommandGroup.blocksPermission(player,permission,altDenials);}
        Set<String> effective(){
            if(effective==null){var out=new HashSet<String>();for(var info:player.getEffectivePermissions())out.add(info.getPermission().toLowerCase(Locale.ROOT));effective=out;}
            return effective;
        }
    }
    public Batch batch(Player player){return batch(player,null);}
    Batch batch(Player player,String altGroup){return new Batch(player,altGroup);}
    /**
     * What a command class exposes, found once per class: tab completion asks for every suggestion,
     * and repeated reflection (and the exceptions of absent methods) made each keystroke expensive.
     */
    private record Shape(boolean paperBasic,boolean framework,boolean brigadier){}
    private static final ClassValue<Shape> SHAPES=new ClassValue<>(){
        @Override protected Shape computeValue(Class<?> type){
            boolean basic=false,brig=false;
            try{
                Class<?> api=Class.forName("io.papermc.paper.command.brigadier.BasicCommand",false,type.getClassLoader());
                for(Class<?> t=type;t!=null;t=t.getSuperclass())for(Field f:t.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers())&&api.isAssignableFrom(f.getType()))basic=true;
            }catch(ClassNotFoundException|LinkageError|RuntimeException absent){}
            for(Class<?> t=type;t!=null;t=t.getSuperclass())for(Field f:t.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers())&&hasSuper(f.getType(),"com.mojang.brigadier.tree.CommandNode"))brig=true;
            boolean framework;try{type.getMethod("getRoot");framework=true;}catch(NoSuchMethodException|LinkageError|RuntimeException absent){framework=false;}
            return new Shape(basic,framework,brig);
        }
    };
    /**
     * The part of {@code path} that {@link #resolve} can depend on, so one completion batch resolves
     * each distinct key once. A plain Bukkit permission depends on nothing past the root; owner
     * candidates use the first argument; Paper, framework and Brigadier trees walk every argument.
     */
    public String decisionKey(Command command,String path){
        String rawPath=HidePolicy.normalizePath(path),rawRoot=HidePolicy.rootOfPath(rawPath);
        String normalized=(command!=null&&(rawRoot.equalsIgnoreCase(command.getName())
                ||(rawRoot.startsWith("/")&&command.getName()!=null&&command.getName().startsWith("/"))))
                ?rawPath
                :HidePolicy.normalize(path);
        String root=HidePolicy.rootOfPath(normalized);
        if(command==null)return root;Shape shape=SHAPES.get(command.getClass());
        if(shape.paperBasic())return root;
        if(shape.framework())return normalized;
        var handler=alliumHandler(command);
        if(handler!=null)return handler.spec().children().isEmpty()?root:normalized;
        String permission=command.getPermission();if(permission!=null&&!permission.isBlank())return root;
        if(shape.brigadier())return normalized;
        String[] tokens=normalized.split(" ",3);return tokens.length>1?root+" "+tokens[1]:root;
    }
    public Decision resolve(Player player,String line,Map<String,Command> commands,Map<String,String> overrides){
        return resolve(batch(player),line,commands,overrides);
    }
    public Decision resolve(Batch batch,String line,Map<String,Command> commands,Map<String,String> overrides){
        Decision decision=resolveCommand(batch,line,commands,overrides);
        if(decision.allowed()&&batch.altDenies(decision.permission())){
            return new Decision(false,Source.ALT_GROUP,decision.permission(),decision.label());
        }
        return decision;
    }
    private Decision resolveCommand(Batch batch,String line,Map<String,Command> commands,Map<String,String> overrides){
        Player player=batch.player;
        String rawPath=HidePolicy.normalizePath(line),rawLabel=HidePolicy.rootOfPath(rawPath);
        String path,label;
        if(commands.containsKey(rawLabel)){
            path=rawPath;
            label=rawLabel;
        }else{
            path=HidePolicy.normalize(line);
            label=HidePolicy.rootOfPath(path);
        }
        Command command=commands.get(label);
        if(command==null)return new Decision(false,Source.UNKNOWN,null,label);
        String mapped = BukkitCommandPermissions.mappedPermission(command, label, overrides);
        String[] tokens=path.split(" ",256);List<String> args=Arrays.asList(tokens).subList(1,tokens.length);
        Decision d=paperBasic(player,command,label);if(d!=null)return reportMapping(d, player, mapped);
        d=framework(batch,command,label,args);if(d!=null)return reportMapping(d, player, mapped);
        String permission=command.getPermission();
        if(permission!=null&&!permission.isBlank()){
            if(!command.testPermissionSilent(player))return new Decision(false,Source.BUKKIT,permission,label);
        }else{
            permission=null;
            if(BukkitCommandPermissions.nativeTestDenies(command,player))return new Decision(false,Source.BUKKIT,mapped,label);
        }
        var handler=alliumHandler(command);
        if(handler!=null)return allium(batch,handler,label,args,permission,mapped);
        if(permission!=null)return new Decision(true,Source.BUKKIT,permission,label);
        d=brigadier(player,command,label,args);if(d!=null)return reportMapping(d, player, mapped);
        if(mapped!=null)return new Decision(player.hasPermission(mapped),Source.OVERRIDE,mapped,label);
        String owner=BukkitCommandOwners.ownerOf(command,label,commands);
        Registered index=registered();var registered=index.all();
        Set<String> effective=batch.effective();
        var candidates=candidates(owner,command,label,args,ownerKeys(index,owner));
        Decision luckPerms=luckPerms(batch,label,candidates,registered);if(luckPerms!=null)return luckPerms;
        for(String candidate:candidates){
            // A default-false broad wildcard does not identify a command's required node.
            if(candidate.endsWith(".*")&&!player.hasPermission(candidate))continue;
            if(registered.contains(candidate)||effective.contains(candidate))return new Decision(player.hasPermission(candidate),registered.contains(candidate)?Source.REGISTERED:Source.EFFECTIVE,candidate,label);
        }
        return new Decision(true,Source.UNKNOWN,null,label);
    }

    private static SpecCommandHandler alliumHandler(Command command) {
        return command instanceof PluginCommand registered
                && registered.getExecutor() instanceof BukkitCommandRenderer renderer ? renderer.handler() : null;
    }

    private static Decision allium(Batch batch, SpecCommandHandler handler, String label, List<String> args,
                                   String bukkitPermission, String mapped) {
        if (batch.altDenies(bukkitPermission)) {
            return new Decision(false, Source.ALT_GROUP, bukkitPermission, label);
        }
        String base = handler.spec().basePermission();
        if (base != null && !base.isBlank() && !base.equals(bukkitPermission)) {
            if (!batch.player.hasPermission(base)) return new Decision(false, Source.ALLIUM, base, label);
            if (batch.altDenies(base)) return new Decision(false, Source.ALT_GROUP, base, label);
        }
        String subcommand = handler.subcommandPermission(args.toArray(String[]::new));
        if (subcommand != null) {
            return new Decision(handler.hasSubcommandPermission(batch.player, subcommand), Source.ALLIUM, subcommand, label);
        }
        if (bukkitPermission != null) return new Decision(true, Source.BUKKIT, bukkitPermission, label);
        if (base != null && !base.isBlank()) return new Decision(true, Source.ALLIUM, base, label);
        if (mapped != null) return new Decision(batch.player.hasPermission(mapped), Source.OVERRIDE, mapped, label);
        return new Decision(true, Source.ALLIUM, null, label);
    }

    private static Decision reportMapping(Decision nativeDecision, Player player, String mapped) {
        if (mapped == null || nativeDecision.permission() != null && !nativeDecision.permission().isBlank()) return nativeDecision;
        // An unlabelled predicate still protects the command. The mapping supplies the node for Hide and its diagnostics.
        if (!nativeDecision.allowed()) return new Decision(false, nativeDecision.source(), mapped, nativeDecision.label());
        return new Decision(player.hasPermission(mapped), Source.OVERRIDE, mapped, nativeDecision.label());
    }
    /** The registered command permissions of {@code owner}: indexed by its first segment, scanned for a dotted name. */
    private static Collection<String> ownerKeys(Registered index,String owner){
        if(owner==null)return List.of();
        if(owner.indexOf('.')<0)return index.commandKeys(owner);
        String prefix=owner+".";var keys=new ArrayList<String>();for(String key:index.all())if(key.startsWith(prefix))keys.add(key);return keys;
    }
    private Registered registered(){
        long now=System.nanoTime();
        if(registeredAt==0||now-registeredAt>1_000_000_000L){registeredCache=Registered.of(plugin.getServer().getPluginManager().getPermissions());registeredAt=now;}
        return registeredCache;
    }
    /** Paper's BasicCommand field and methods, found once per command class (null parts: not one). */
    private record PaperAccess(Field basic,Method canUse,Method permission){
        static final PaperAccess NONE=new PaperAccess(null,null,null);
    }
    private static final ClassValue<PaperAccess> PAPER_ACCESS=new ClassValue<>(){
        @Override protected PaperAccess computeValue(Class<?> type){
            try{
                Class<?> api=Class.forName("io.papermc.paper.command.brigadier.BasicCommand",false,type.getClassLoader());
                for(Class<?> t=type;t!=null;t=t.getSuperclass())for(Field f:t.getDeclaredFields()){
                    if(Modifier.isStatic(f.getModifiers())||!api.isAssignableFrom(f.getType()))continue;
                    f.setAccessible(true);return new PaperAccess(f,api.getMethod("canUse",CommandSender.class),api.getMethod("permission"));
                }
            }catch(ReflectiveOperationException|LinkageError|RuntimeException absent){}
            return PaperAccess.NONE;
        }
    };
    private Decision paperBasic(Player p,Command command,String label){
        if(!SHAPES.get(command.getClass()).paperBasic())return null;
        PaperAccess access=PAPER_ACCESS.get(command.getClass());if(access.basic()==null)return null;
        try{
            Object basic=access.basic().get(command);if(basic==null)return null;
            return new Decision(Boolean.TRUE.equals(access.canUse().invoke(basic,p)),Source.PAPER_BASIC,(String)access.permission().invoke(basic),label);
        }catch(ReflectiveOperationException|LinkageError|RuntimeException unavailable){}return null;
    }
    private Decision framework(Batch batch,Command command,String label,List<String> args){
        if(!SHAPES.get(command.getClass()).framework())return null;
        Player p=batch.player;
        try{
            // NightCore exposes a public root/node API. Do not run executors or parse arbitrary arguments.

            Object node=call(command,"getRoot");String permission=null;boolean inspectable=false;
            for(int i=-1;node!=null&&i<args.size();i++){
                Object raw=call(node,"getPermission");
                if(raw instanceof String v&&!v.isBlank()){
                    permission=v;inspectable=true;
                    if(!p.hasPermission(v))return new Decision(false,Source.NIGHTCORE,v,label);
                    if(batch.altDenies(v))return new Decision(false,Source.ALT_GROUP,v,label);
                }
                if(!Boolean.TRUE.equals(invoke(node,"hasPermission",new Class<?>[]{CommandSender.class},p))||!Boolean.TRUE.equals(invoke(node,"canUse",new Class<?>[]{CommandSender.class},p)))return new Decision(false,Source.NIGHTCORE,permission,label);
                String next=i+1<args.size()?args.get(i+1):null;
                if(next==null){
                    if(args.isEmpty()&&optional(node,"getExecutor")!=null){
                        Object open=invoke(node,"getChild",new Class<?>[]{String.class},"open");
                        if(open!=null){Object v=call(open,"getPermission");if(v instanceof String key&&!key.isBlank())return new Decision(p.hasPermission(key)&&Boolean.TRUE.equals(invoke(open,"canUse",new Class<?>[]{CommandSender.class},p)),Source.NIGHTCORE,key,label);}
                    }break;
                }
                Object child=invoke(node,"getChild",new Class<?>[]{String.class},next);
                if(child==null){Object rawChildren=optional(node,"getChildren");if(rawChildren instanceof Collection<?> children&&children.size()==1)child=children.iterator().next();}
                node=child;
            }
            return inspectable?new Decision(true,Source.NIGHTCORE,permission,label):null;
        }catch(ReflectiveOperationException|LinkageError|RuntimeException unavailable){return null;}
    }
    /** The Brigadier node field and static {@code getListener(CommandSender)} of a command class, found once. */
    private record BrigadierAccess(Field node,Method listener){
        static final BrigadierAccess NONE=new BrigadierAccess(null,null);
    }
    private static final ClassValue<BrigadierAccess> BRIGADIER_ACCESS=new ClassValue<>(){
        @Override protected BrigadierAccess computeValue(Class<?> type){
            Field node=null;Method listener=null;
            try{
                for(Class<?> t=type;t!=null;t=t.getSuperclass()){
                    // As before the cache: the last match up the hierarchy wins.
                    for(Field f:t.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers())&&hasSuper(f.getType(),"com.mojang.brigadier.tree.CommandNode")){f.setAccessible(true);node=f;break;}
                    for(Method m:t.getDeclaredMethods())if(m.getName().equals("getListener")&&Modifier.isStatic(m.getModifiers())&&Arrays.equals(m.getParameterTypes(),new Class<?>[]{CommandSender.class})){m.setAccessible(true);listener=m;}
                }
            }catch(LinkageError|RuntimeException inaccessible){return BrigadierAccess.NONE;}
            return node==null||listener==null?BrigadierAccess.NONE:new BrigadierAccess(node,listener);
        }
    };
    @SuppressWarnings("unchecked") private Decision brigadier(Player p,Command command,String label,List<String> args){
        if(!SHAPES.get(command.getClass()).brigadier())return null;
        BrigadierAccess access=BRIGADIER_ACCESS.get(command.getClass());if(access.node()==null)return null;
        try{
            Object node=access.node().get(command),source=access.listener().invoke(null,p);
            if(node==null||source==null)return null;
            var visited=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
            for(int i=-1;node!=null&&i<args.size();i++){
                while(node!=null){if(!visited.add(node))return new Decision(false,Source.BRIGADIER,null,label);if(!((Predicate<Object>)call(node,"getRequirement")).test(source))return new Decision(false,Source.BRIGADIER,null,label);Object redirect=call(node,"getRedirect");if(redirect==null)break;node=redirect;}
                if(i+1>=args.size())break;node=invoke(node,"getChild",new Class<?>[]{String.class},args.get(i+1));
            }
            return new Decision(true,Source.BRIGADIER,null,label);
        }catch(ReflectiveOperationException|LinkageError|RuntimeException unavailable){return null;}
    }
    /**
     * LuckPerms' API, reached by reflection (Allium does not depend on it). The classes and methods are
     * looked up once per LuckPerms instance; a player's cached permission data once per batch.
     */
    private record LuckPermsApi(ClassLoader loader,Object api,Method adapter,Method permissionData,Method permissionMap,Method query,Method result){
        static volatile LuckPermsApi current;
        static LuckPermsApi of(org.bukkit.plugin.Plugin peer)throws ReflectiveOperationException{
            ClassLoader loader=peer.getClass().getClassLoader();LuckPermsApi known=current;
            if(known!=null&&known.loader==loader)return known;
            Class<?> provider=Class.forName("net.luckperms.api.LuckPermsProvider",false,loader);Object lp=provider.getMethod("get").invoke(null);
            Class<?> api=Class.forName("net.luckperms.api.LuckPerms",false,loader),adapter=Class.forName("net.luckperms.api.platform.PlayerAdapter",false,loader),data=Class.forName("net.luckperms.api.cacheddata.CachedPermissionData",false,loader),result=Class.forName("net.luckperms.api.cacheddata.Result",false,loader);
            Object playerAdapter=api.getMethod("getPlayerAdapter",Class.class).invoke(lp,Player.class);
            known=new LuckPermsApi(loader,playerAdapter,adapter.getMethod("getPermissionData",Object.class),null,data.getMethod("getPermissionMap"),data.getMethod("queryPermission",String.class),result.getMethod("result"));
            current=known;return known;
        }
    }
    /** One player's LuckPerms permission data for a batch. */
    private record LuckPermsView(LuckPermsApi api,Object cache,Map<?,?> map){}
    private LuckPermsView luckPermsView(Batch batch){
        if(batch.luckPermsRead)return batch.luckPerms;batch.luckPermsRead=true;
        try{
            var peer=plugin.getServer().getPluginManager().getPlugin("LuckPerms");if(peer==null||!peer.isEnabled())return null;
            LuckPermsApi api=LuckPermsApi.of(peer);Object cache=api.adapter().invoke(api.api(),batch.player);
            Object raw=api.permissionMap().invoke(cache);batch.luckPerms=new LuckPermsView(api,cache,raw instanceof Map<?,?> m?m:Map.of());
        }catch(ReflectiveOperationException|LinkageError|RuntimeException unavailable){batch.luckPerms=null;}
        return batch.luckPerms;
    }
    private Decision luckPerms(Batch batch,String label,List<String> candidates,Set<String> registered){
        LuckPermsView view=luckPermsView(batch);if(view==null)return null;
        try{
            for(String candidate:candidates){if(candidate.endsWith(".*")||!registered.contains(candidate)&&!view.map().containsKey(candidate))continue;
                Object query=view.api().query().invoke(view.cache(),candidate);String state=Objects.toString(view.api().result().invoke(query));
                if(!state.equals("UNDEFINED"))return new Decision(state.equals("TRUE"),Source.LUCKPERMS,candidate,label);
            }
        }catch(ReflectiveOperationException|LinkageError|RuntimeException unavailable){}return null;
    }
    private static boolean hasSuper(Class<?> type,String name){for(Class<?> c=type;c!=null;c=c.getSuperclass())if(c.getName().equals(name))return true;return false;}
    /** Test entry point: the candidates from the whole registered set. */
    static List<String> candidates(String owner,Command command,String label,List<String> args,Set<String> registered){
        if(owner==null)return List.of();
        String prefix=owner+".";var keys=new ArrayList<String>();for(String key:registered)if(key.startsWith(prefix))keys.add(key);
        return candidates(owner,command,label,args,(Collection<String>)keys);
    }
    /**
     * The permission nodes that may guard {@code label}, most specific first. {@code ownerKeys} holds the
     * registered permissions starting with {@code owner.}; only those that name a command matter.
     */
    static List<String> candidates(String owner,Command command,String label,List<String> args,Collection<String> ownerKeys){
        if(owner==null)return List.of();
        String root=stripLeadingSlash(HidePolicy.plainOfPath(label));
        var identities=new LinkedHashSet<String>();
        for(String alias:command.getAliases())identities.add(stripLeadingSlash(alias.toLowerCase(Locale.ROOT)));
        identities.add(root);
        identities.add(stripLeadingSlash(command.getName().toLowerCase(Locale.ROOT)));
        identities.remove("");
        var modules=new TreeSet<String>();String prefix=owner+".";var keys=new HashSet<String>();
        for(String key:ownerKeys){
            if(!key.startsWith(prefix))continue;
            keys.add(key);
            // "<owner>.command.<x>" names no module; only "<owner>.<module>.command.<x>" does.
            int at=key.indexOf(".command.",prefix.length()-1);if(at<prefix.length())continue;
            String module=key.substring(prefix.length(),at);if(identities.stream().anyMatch(v->module.equals(v)||module.endsWith("."+v)))modules.add(module);
        }
        var actions=new LinkedHashSet<String>();if(!args.isEmpty())actions.add(args.get(0));else {if(modules.stream().anyMatch(m->keys.contains(prefix+m+".command.open")))actions.add("open");actions.addAll(identities);}
        var out=new LinkedHashSet<String>();for(String action:actions){for(String module:modules)out.add(prefix+module+".command."+action);out.add(prefix+"command."+action);for(String module:modules)out.add(prefix+module+"."+action);out.add(prefix+action);}
        for(String id:identities)out.add(prefix+id);
        for(String module:modules)out.add(prefix+module+".command.*");out.add(prefix+"command.*");for(String module:modules)out.add(prefix+module+".*");out.add(prefix+"*");return List.copyOf(out);
    }
    private static String stripLeadingSlash(String value){return value==null?"":(value.startsWith("/")?value.substring(1):value);}
    private static Object optional(Object target,String method)throws ReflectiveOperationException{try{return call(target,method);}catch(NoSuchMethodException missing){return null;}}
    private static Object call(Object target,String method)throws ReflectiveOperationException{return invoke(target,method,new Class<?>[0]);}
    private static Object invoke(Object target,String method,Class<?>[] parameters,Object...args)throws ReflectiveOperationException{Method m=target.getClass().getMethod(method,parameters);m.setAccessible(true);return m.invoke(target,args);}
}
