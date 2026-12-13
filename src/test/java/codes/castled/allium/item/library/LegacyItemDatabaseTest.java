package codes.castled.allium.item.library;
import codes.castled.allium.PluginStart;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class LegacyItemDatabaseTest {
 @Test void numericIdsStillResolveButNeverComplete(){var db=new LegacyItemDatabase(Map.of("1","STONE","1:1","GRANITE","10cd","MUSIC_DISC_WARD"));assertEquals("GRANITE",db.lookup("1:1"));assertEquals("STONE",db.lookup("1"));assertFalse(db.complete("1",List.of()).contains("1"));assertFalse(db.complete("1:",List.of()).contains("1:1"));assertTrue(db.complete("10c",List.of()).contains("10cd"));}

 @TempDir Path dir;
 @Test void fullCompressedDatabaseExportsOnceAndPreservesOperatorFile() throws Exception {
  var plugin = plugin();
  Path file = dir.resolve("itemdb.yml");
  var defaults = LegacyItemDatabase.load(plugin);
  assertEquals("POTION potion:long_poison", defaults.lookup("acid2pot"), "Essentials' vanilla potion");
  assertEquals("SPAWNER;ALLAY", defaults.lookup("allay_spawner"));
  assertEquals("GRANITE", defaults.lookup("1:1"));
  assertEquals("ENDER_PEARL", defaults.lookup("epearl"));
  assertTrue(defaults.complete("epea", List.of()).contains("epearl"));
  assertTrue(Files.readString(file).contains("  epearl: ENDER_PEARL\n"));
  assertNull(defaults.lookup("allium:acid2pot"));
  assertTrue(defaults.complete("allium:", List.of("allium:mob_disarmer")).contains("allium:mob_disarmer"));
  assertTrue(Files.readString(file).contains("  leathergear: LEATHER_HELMET,LEATHER_CHESTPLATE,LEATHER_LEGGINGS,LEATHER_BOOTS\n"));
  assertFalse(defaults.shortNames(Material.LEATHER_HELMET).contains("leathergear"));
  assertFalse(defaults.complete("coppergear", List.of()).contains("coppergear"), "test API predates copper armor");
  assertTrue(defaults.complete("leatherg", List.of()).contains("leathergear"));

  Files.writeString(file, "aliases:\n  custom: DIAMOND\n  dsword: STONE_SWORD\n  gset: DIAMOND,STICK\n");
  var customized = LegacyItemDatabase.load(plugin);
  assertEquals("DIAMOND", customized.lookup("custom"));
  assertEquals("STONE_SWORD", customized.lookup("dsword"), "the server's file wins");
  assertEquals("NETHERITE_PICKAXE", customized.lookup("npick"), "bundled aliases reach an older file");
  assertEquals("NETHERITE_SWORD", customized.lookup("nsword"));
  assertEquals("ENDER_PEARL", customized.lookup("epearl"));
  assertEquals("DIAMOND,STICK", customized.lookup("GSET"));
  assertEquals("GOLDEN_SWORD,GOLDEN_PICKAXE,GOLDEN_AXE,GOLDEN_SHOVEL,GOLDEN_HOE", customized.lookup("gtools"));
  assertTrue(customized.complete("gtool", List.of()).contains("gtools"));
 }
 @Test void armorAndToolAliasesHaveAllPiecesInOrder() throws Exception {
  var defaults = LegacyItemDatabase.load(plugin());
  for (String group : List.of("leather l", "chainmail chain ch", "iron i", "golden gold g",
          "diamond d", "netherite n", "copper cop c", "wooden wood w", "stone s")) {
   String[] names = group.split(" ");
   String material = names[0].toUpperCase(Locale.ROOT);
   for (String name : names) {
    if (!Set.of("WOODEN", "STONE").contains(material)) {
     String armor = String.join(",", material + "_HELMET", material + "_CHESTPLATE",
             material + "_LEGGINGS", material + "_BOOTS");
     assertEquals(armor, defaults.lookup(name + "gear"), name);
     assertEquals(armor, defaults.lookup(name + "set"), name);
    }
    if (!Set.of("LEATHER", "CHAINMAIL").contains(material)) {
     assertEquals(String.join(",", material + "_SWORD", material + "_PICKAXE", material + "_AXE",
             material + "_SHOVEL", material + "_HOE"), defaults.lookup(name + "tools"), name);
    }
   }
  }
 }
 @Test void suggestionsCheckEveryMemberAndTolerateInvalidCustomSets() {
  var db = new LegacyItemDatabase(Map.of("pair", "STONE, NO_SUCH_MATERIAL", "pairtwo", "STONE, DIAMOND",
          "pairbad", "STONE,", "pairloop", "pairloop,STONE"));
  assertEquals(List.of("pairtwo"), db.complete("pair", List.of()));
 }
 private PluginStart plugin(){var p=mock(PluginStart.class);when(p.getDataFolder()).thenReturn(dir.toFile());when(p.getResource(anyString())).thenAnswer(c->getClass().getClassLoader().getResourceAsStream(c.getArgument(0)));when(p.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());return p;}
 @Test void essentialsNumericVariantsAndBareIdsResolveExactly()throws Exception{var db=LegacyItemDatabase.load(plugin());assertEquals("STONE",db.lookup("1"));assertEquals("POLISHED_GRANITE",db.lookup("1:2"));assertEquals("SPRUCE_LOG",db.lookup("17:1"));assertEquals("RED_WOOL",db.lookup("35:14"));assertEquals("ZOMBIE_SPAWN_EGG",db.lookup("383:54"));assertEquals("SPAWNER;ZOMBIE",db.lookup("52:54"));assertEquals("POTION potion:long_swiftness",db.lookup("373:8258"));assertEquals("SPLASH_POTION potion:swiftness",db.lookup("373:16386"));assertEquals("POTION;awkward",db.lookup("373:16"));}
 @Test void existingWrongDefaultsUpgradeWithBackupAndKeepCustomAliasesAndIds()throws Exception{String old="aliases:\n  special: DIAMOND\nlegacy-ids:\n  '1:2': POLISHED_GRANITE_SLAB\n  '35:14': GOLD_BLOCK\n  '9000': EMERALD\n";Files.writeString(dir.resolve("itemdb.yml"),old);var db=LegacyItemDatabase.load(plugin());assertEquals("POLISHED_GRANITE",db.lookup("1:2"));assertEquals("GOLD_BLOCK",db.lookup("35:14"));assertEquals("EMERALD",db.lookup("9000"));assertEquals("DIAMOND",db.lookup("special"));assertEquals(old,Files.readString(dir.resolve("itemdb.yml.before-legacy-id-fix")));String upgraded=Files.readString(dir.resolve("itemdb.yml"));LegacyItemDatabase.load(plugin());assertEquals(upgraded,Files.readString(dir.resolve("itemdb.yml")));}
 @Test void essentialsSyncAddsNewItemsMeaningsAndCompletesPotions()throws Exception{var db=LegacyItemDatabase.load(plugin());
  assertEquals("BLACK_CUSHION",db.lookup("blackcushion"),"26.x items from Essentials");assertEquals("POPLAR_LOG",db.lookup("poplarlog"));
  assertEquals("NOTE_BLOCK",db.lookup("nblock"),"Essentials' meaning");assertEquals("TRIAL_SPAWNER",db.lookup("trialspawner"));
  assertEquals("POTION;LINGERING;180",db.lookup("lingeringpotion"),"kept: a lingering water potion");
  assertEquals("POTION potion:long_swiftness",db.lookup("potionofswiftnesslong"));
  assertEquals("LINGERING_POTION potion:swiftness",db.lookup("swiftness_lingering_potion"));
  assertEquals("TIPPED_ARROW potion:swiftness",db.lookup("swiftness_tipped_arrow"));
  assertEquals("POTION potion:strength",db.lookup("373:8201"));
  assertEquals("POTION potion:night_vision",db.lookup("373:38"));
  assertTrue(db.complete("potionofswiftn",List.of()).contains("potionofswiftnesslong"),"potion aliases complete");}
 @Test void renamedItemsResolveUnderEitherName(){
  // The test API is Spigot 1.20(.0): GRASS, SCUTE and CHAIN exist there; SHORT_GRASS, TURTLE_SCUTE and IRON_CHAIN do not.
  var db=new LegacyItemDatabase(Map.of("tallgrass","SHORT_GRASS","scutes","TURTLE_SCUTE","ichain","IRON_CHAIN","3:1","SHORT_GRASS"));
  assertEquals("GRASS",db.lookup("tallgrass"));assertEquals("SCUTE",db.lookup("scutes"));assertEquals("CHAIN",db.lookup("ichain"));assertEquals("GRASS",db.lookup("3:1"));
  assertEquals("CHAIN;x",LegacyItemDatabase.adapt("IRON_CHAIN;x"));assertEquals("GRASS",LegacyItemDatabase.adapt("GRASS"),"a name this server has stays");
  assertTrue(db.complete("tallg",List.of()).contains("tallgrass"),"a renamed item's alias completes");}
 @Test void anUneditedCopyOfOldAliasesUpgradesWithABackupAndAdminChoicesStay()throws Exception{
  String old="aliases:\n  nblock: NETHERITE_BLOCK\n  acid2pot: POTION;POISON;120\n  TrialSpawner: SPAWNER;TRIAL\n  dsword: GOLD_SWORD\n  mine: DIAMOND\n  lingeringpotion: POTION;LINGERING;180\n";
  Files.writeString(dir.resolve("itemdb.yml"),old);var db=LegacyItemDatabase.load(plugin());
  assertEquals("NOTE_BLOCK",db.lookup("nblock"),"an unedited old default takes the synced value");
  assertEquals("POTION potion:long_poison",db.lookup("acid2pot"));assertEquals("TRIAL_SPAWNER",db.lookup("trialspawner"),"keys keep any case");
  assertEquals("GOLD_SWORD",db.lookup("dsword"),"an admin's own value stays");assertEquals("DIAMOND",db.lookup("mine"));
  assertEquals("POTION;LINGERING;180",db.lookup("lingeringpotion"));
  assertEquals(old,Files.readString(dir.resolve("itemdb.yml.before-alias-sync")),"the original is saved once");
  String upgraded=Files.readString(dir.resolve("itemdb.yml"));assertTrue(upgraded.contains("nblock: NOTE_BLOCK"));
  LegacyItemDatabase.load(plugin());assertEquals(upgraded,Files.readString(dir.resolve("itemdb.yml")),"a second start changes nothing");}
 @Test void canonicalMaterialsWinAndCompletionIsBounded(){var db=new LegacyItemDatabase(Map.of("stone","DIAMOND","dsword","DIAMOND_SWORD","bad","NO_SUCH_MATERIAL"));assertNull(db.lookup("stone"));assertEquals("DIAMOND_SWORD",db.lookup("dsword"));assertTrue(db.complete("diamond_s",List.of()).contains("diamond_sword"));assertFalse(db.complete("bad",List.of()).contains("bad"));assertTrue(db.complete("",List.of()).size()<=64);}
}
