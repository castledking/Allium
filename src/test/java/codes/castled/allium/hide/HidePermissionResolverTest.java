package codes.castled.allium.hide;
import codes.castled.allium.PluginStart;
import codes.castled.allium.command.AlliumCommand;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandFamilyPolicy;
import codes.castled.allium.restart.AutoRestart;
import org.bukkit.Server;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.bukkit.permissions.Permission;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class HidePermissionResolverTest {
 public static final class PublicNode {String permission;Map<String,PublicNode> children=new HashMap<>();Object executor;PublicNode(String p){permission=p;}public String getPermission(){return permission;}public boolean hasPermission(CommandSender s){return permission==null||s.hasPermission(permission);}public boolean canUse(CommandSender s){return true;}public PublicNode getChild(String key){return children.get(key);}public Collection<PublicNode> getChildren(){return children.values();}public Object getExecutor(){return executor;}}
 public static final class FrameworkCommand extends Command {PublicNode root;FrameworkCommand(PublicNode root){super("shop");this.root=root;}public PublicNode getRoot(){return root;}public boolean execute(CommandSender s,String l,String[] a){throw new AssertionError("resolver must not execute");}}
 @Test void publicFrameworkTreeChecksLiteralPermissionsWithoutExecuting(){var f=fixture();var root=new PublicNode(null);root.children.put("open",new PublicNode("shop.open"));root.children.put("admin",new PublicNode("shop.admin"));var c=new FrameworkCommand(root);var d=f.resolver.resolve(f.player,"shop admin",Map.of("shop",c),Map.of());assertFalse(d.allowed());assertEquals(HidePermissionResolver.Source.NIGHTCORE,d.source());when(f.player.hasPermission("shop.open")).thenReturn(true);assertTrue(f.resolver.resolve(f.player,"shop open",Map.of("shop",c),Map.of()).allowed());}
 @Test void frameworkDefaultOpenIsOnlyAssumedForExistingRootExecutor(){var f=fixture();var root=new PublicNode(null);root.children.put("open",new PublicNode("shop.open"));root.executor=new Object();var c=new FrameworkCommand(root);assertFalse(f.resolver.resolve(f.player,"shop",Map.of("shop",c),Map.of()).allowed());when(f.player.hasPermission("shop.open")).thenReturn(true);assertTrue(f.resolver.resolve(f.player,"shop",Map.of("shop",c),Map.of()).allowed());}

 record Fixture(HidePermissionResolver resolver,Player player,PluginManager manager){}
 Fixture fixture(){var p=mock(PluginStart.class);var s=mock(Server.class);var m=mock(PluginManager.class);when(p.getServer()).thenReturn(s);when(s.getPluginManager()).thenReturn(m);when(m.getPermissions()).thenReturn(Set.of());var player=mock(Player.class);when(player.getEffectivePermissions()).thenReturn(Set.of());return new Fixture(new HidePermissionResolver(p),player,m);}
 @Test void explicitNativePermissionWinsOverManualOverride(){var f=fixture();var c=mock(Command.class);when(c.getPermission()).thenReturn("real.node");when(c.testPermissionSilent(f.player)).thenReturn(false);var d=f.resolver.resolve(f.player,"test",Map.of("test",c),Map.of("test","fake.allowed"));assertFalse(d.allowed());assertEquals(HidePermissionResolver.Source.BUKKIT,d.source());}
 @Test void unknownExistingCommandDefersButMissingCommandRefuses(){var f=fixture();var c=mock(Command.class);when(c.getName()).thenReturn("test");var d=f.resolver.resolve(f.player,"test",Map.of("test",c),Map.of());assertTrue(d.allowed());assertEquals(HidePermissionResolver.Source.UNKNOWN,d.source());assertFalse(f.resolver.resolve(f.player,"forged:test",Map.of("test",c),Map.of()).allowed());}
 @Test void overridesOnlyUnknownAndNeverGrantWithoutTheirPermission(){var f=fixture();var c=mock(Command.class);when(c.getName()).thenReturn("test");var commands=Map.of("test",c);assertFalse(f.resolver.resolve(f.player,"test",commands,Map.of("test","custom.required")).allowed());when(f.player.hasPermission("custom.required")).thenReturn(true);var d=f.resolver.resolve(f.player,"test",commands,Map.of("test","custom.required"));assertTrue(d.allowed());assertEquals(HidePermissionResolver.Source.OVERRIDE,d.source());}

 @Test void autorestartUsesThePermissionsOfItsRegisteredHandlerAcrossAliases() {
  var f = fixture();
  var handler = new AutoRestart(mock(PluginStart.class));
  var restart = rendered(handler);
  var commands = Map.<String, Command>of("ar", restart, "autorestart", restart, "allium:ar", restart);
  for (String path : List.of("/ar now", "/allium:ar delay 30s", "/autorestart now --dry-run")) {
   var denied = f.resolver.resolve(f.player, path, commands, Map.of());
   assertFalse(denied.allowed(), path);
   assertEquals(HidePermissionResolver.Source.ALLIUM, denied.source());
   assertEquals("allium.autorestart.now", denied.permission(), path);
  }
  assertTrue(f.resolver.resolve(f.player, "/ar", commands, Map.of()).allowed());
  when(f.player.hasPermission("allium.autorestart.vote.yes")).thenReturn(true);
  assertTrue(f.resolver.resolve(f.player, "/ar vote yes", commands, Map.of()).allowed());
  var start = f.resolver.resolve(f.player, "/ar vote start", commands, Map.of());
  assertFalse(start.allowed());
  assertEquals("allium.autorestart.vote", start.permission());
  assertNotEquals(f.resolver.decisionKey(restart, "/ar vote start"), f.resolver.decisionKey(restart, "/ar vote yes"));

  when(f.player.hasPermission("allium.autorestart.now")).thenReturn(true);
  assertTrue(f.resolver.resolve(f.player, "/ar now", commands, Map.of()).allowed());
  when(f.player.hasPermission("allium.admin")).thenReturn(true);
  var status = f.resolver.resolve(f.player, "/ar status", commands, Map.of());
  assertTrue(status.allowed());
  assertEquals("allium.autorestart.time", status.permission());
 }

 @Test void nestedActionsUseTheMostSpecificPermissionAndOnlyTheBoundExecutor() {
  var f = fixture();
  var allium = rendered(new AlliumCommand(mock(PluginStart.class)));
  var foreign = mock(PluginCommand.class);
  when(foreign.getName()).thenReturn("core");
  var commands = Map.<String, Command>of("core", foreign, "allium:core", allium);

  when(f.player.hasPermission("allium.update.download")).thenReturn(true);
  var download = f.resolver.resolve(f.player, "/allium:core updates download", commands, Map.of());
  assertTrue(download.allowed());
  assertEquals("allium.update.download", download.permission());
  assertFalse(f.resolver.resolve(f.player, "/allium:core update status", commands, Map.of()).allowed());
  var version = f.resolver.resolve(f.player, "/allium:core version", commands, Map.of());
  assertTrue(version.allowed());
  assertNull(version.permission());
  assertEquals(HidePermissionResolver.Source.ALLIUM, version.source());
  var foreignCommand = f.resolver.resolve(f.player, "/core update status", commands, Map.of());
  assertEquals(HidePermissionResolver.Source.UNKNOWN, foreignCommand.source());
 }

 private static PluginCommand rendered(SpecCommandHandler handler) {
  var command = mock(PluginCommand.class);
  when(command.getName()).thenReturn(handler.spec().canonicalName());
  var renderer = new BukkitCommandRenderer(mock(PluginStart.class), new CommandFamilyPolicy(), handler);
  when(command.getExecutor()).thenReturn(renderer);
  return command;
 }

 @Test void moduleCommandCandidatesPreferSpecificActionAndIgnoreDeniedWildcard(){var f=fixture();var owner=mock(org.bukkit.plugin.Plugin.class);when(owner.getName()).thenReturn("Nights");var c=mock(Command.class,withSettings().extraInterfaces(PluginIdentifiableCommand.class));when(((PluginIdentifiableCommand)c).getPlugin()).thenReturn(owner);when(c.getName()).thenReturn("shop");when(c.getAliases()).thenReturn(List.of("store"));when(f.manager.getPermissions()).thenReturn(Set.of(new Permission("nights.shop.command.open"),new Permission("nights.*")));var d=f.resolver.resolve(f.player,"store",Map.of("store",c),Map.of());assertEquals("nights.shop.command.open",d.permission());assertFalse(d.allowed());assertEquals(HidePermissionResolver.Source.REGISTERED,d.source());}
 @Test void broadDefaultFalseWildcardAloneIsNotACommandRequirement(){var f=fixture();var owner=mock(org.bukkit.plugin.Plugin.class);when(owner.getName()).thenReturn("Nights");var c=mock(Command.class,withSettings().extraInterfaces(PluginIdentifiableCommand.class));when(((PluginIdentifiableCommand)c).getPlugin()).thenReturn(owner);when(c.getName()).thenReturn("shop");when(c.getAliases()).thenReturn(List.of());when(f.manager.getPermissions()).thenReturn(Set.of(new Permission("nights.*")));assertEquals(HidePermissionResolver.Source.UNKNOWN,f.resolver.resolve(f.player,"shop",Map.of("shop",c),Map.of()).source());}
 @Test void ownerLevelCommandNodesWithoutAModuleNeverBreakCandidateDiscovery(){
  // A permission such as "allium.command.reload" (no module between owner and ".command.") made
  // /help throw StringIndexOutOfBoundsException while listing commands.
  var c=mock(Command.class);when(c.getName()).thenReturn("help");when(c.getAliases()).thenReturn(List.of());
  var registered=Set.of("allium.command.reload","allium.command.","allium.help.command.open","allium.");
  var out=HidePermissionResolver.candidates("allium",c,"help",List.of(),registered);
  assertTrue(out.contains("allium.help.command.open"),out.toString());
  assertTrue(out.contains("allium.command.help"),out.toString());
 }
 @Test void decisionKeysShareOneResolveOnlyWhereArgumentsCannotMatter(){
  // A completion batch resolves each key once: /i offers up to 64 item names per keystroke.
  var f=fixture();
  var plain=mock(Command.class);when(plain.getPermission()).thenReturn("allium.give");
  assertEquals("i",f.resolver.decisionKey(plain,"/i diamond_sword"));
  assertEquals("i",f.resolver.decisionKey(plain,"i stick"));
  var bare=mock(Command.class);
  assertEquals("shop open",f.resolver.decisionKey(bare,"shop open extra"));
  assertEquals("shop",f.resolver.decisionKey(bare,"shop"));
  var framework=new FrameworkCommand(new PublicNode(null));
  assertEquals("shop admin reset",f.resolver.decisionKey(framework,"/shop  admin reset"));
 }
 @Test void worldEditDoubleSlashCommandsResolveWithoutStrippingSecondSlash() {
  var f = fixture();
  var owner = mock(org.bukkit.plugin.Plugin.class);
  when(owner.getName()).thenReturn("WorldEdit");
  var wand = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class));
  when(((PluginIdentifiableCommand) wand).getPlugin()).thenReturn(owner);
  when(wand.getName()).thenReturn("/wand");
  when(wand.getAliases()).thenReturn(List.of());
  when(f.manager.getPermissions()).thenReturn(Set.of(new Permission("worldedit.wand")));
  var commands = Map.of("/wand", wand, "worldedit:/wand", wand);

  // Without permission -> denied by registered worldedit.wand
  var denied = f.resolver.resolve(f.player, "/wand", commands, Map.of());
  assertFalse(denied.allowed());
  assertEquals("worldedit.wand", denied.permission());

  // With permission -> allowed for both already-normalized "/wand" and raw "//wand"
  when(f.player.hasPermission("worldedit.wand")).thenReturn(true);
  assertTrue(f.resolver.resolve(f.player, "/wand", commands, Map.of()).allowed());
  assertTrue(f.resolver.resolve(f.player, "//wand", commands, Map.of()).allowed());
  assertEquals("/wand", f.resolver.decisionKey(wand, "/wand"));
 }

 @Test void nativeBukkitPermissionOverrideIsHonoredWithoutAPermissionString() {
  var f = fixture();
  var position = new Command("/pos1") {
   @Override public boolean testPermissionSilent(CommandSender sender) {
    return sender.hasPermission("worldedit.selection.pos");
   }
   @Override public boolean execute(CommandSender sender, String label, String[] args) {
    throw new AssertionError("resolver must not execute");
   }
  };
  var commands = Map.<String, Command>of("/pos1", position);
  assertNull(position.getPermission());
  var denied = f.resolver.resolve(f.player, "//pos1", commands, Map.of());
  assertFalse(denied.allowed());
  assertEquals(HidePermissionResolver.Source.BUKKIT, denied.source());
  when(f.player.hasPermission("manual.mapped")).thenReturn(true);
  var mapped = f.resolver.resolve(f.player, "//pos1", commands, Map.of("/pos1", "manual.mapped"));
  assertFalse(mapped.allowed(), "a mapping cannot grant a command whose native predicate denies access");
  assertEquals("manual.mapped", mapped.permission());
  when(f.player.hasPermission("worldedit.selection.pos")).thenReturn(true);
  assertTrue(f.resolver.resolve(f.player, "//pos1", commands, Map.of()).allowed());
 }

 @Test void dynamicallyRegisteredRankMenuResolvesItsNamespacedPermission() {
  var f = fixture();
  var ranks = mock(Command.class);
  when(ranks.getName()).thenReturn("ranks");
  when(ranks.getAliases()).thenReturn(List.of("rankmenu"));
  var commands = Map.of("ranks", ranks, "rankmenu", ranks, "zmrankup:ranks", ranks);
  String permission = "zmrankup.command.ranks";
  when(f.player.getEffectivePermissions()).thenReturn(Set.of(
          new org.bukkit.permissions.PermissionAttachmentInfo(f.player, permission, null, false)));

  for (String label : List.of("ranks", "rankmenu", "zmrankup:ranks")) {
   var result = f.resolver.resolve(f.player, label, commands, Map.of());
   assertFalse(result.allowed(), label);
   assertEquals(permission, result.permission());
  }
  when(f.player.hasPermission(permission)).thenReturn(true);
  assertTrue(f.resolver.resolve(f.player, "ranks", commands, Map.of()).allowed());
 }
}
