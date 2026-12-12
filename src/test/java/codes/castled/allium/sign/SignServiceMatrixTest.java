package codes.castled.allium.sign;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.*;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.module.*;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.travel.TravelService;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.sign.*;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

/** Exercises the actual listener, delayed protection fence and command/service routing. */
class SignServiceMatrixTest {
    @ParameterizedTest @EnumSource(Side.class)
    void regularSignUsesEnabledColorFormattingWithoutCreatingAServiceSign(Side side) {
        var f = new Fixture(SignIdentity.Type.COLOR, false);
        f.data.clear();
        f.config.set("enabledSigns", List.of("color"));
        var event = new SignChangeEvent(f.block, f.player,
                new String[]{"&aGreen", "&#12ABEFBlue", "&lBold", "Show #123456"}, side);

        new SignService(f.plugin).changing(event);
        f.drain();

        assertFalse(event.isCancelled());
        assertArrayEquals(new String[]{"§aGreen", "§x§1§2§a§b§e§fBlue", "§lBold", "Show #123456"}, event.getLines());
        assertTrue(f.data.isEmpty());
    }

    @org.junit.jupiter.api.Test
    void aPlaceholderCannotTurnAPlainSignIntoAnImportedServiceSign() {
        var f = new Fixture(SignIdentity.Type.REPAIR, false);
        f.data.clear();
        var placeholders = mock(codes.castled.allium.placeholder.AlliumPlaceholders.class);
        when(f.plugin.getPlaceholders()).thenReturn(placeholders);
        when(placeholders.request(f.player, "test")).thenReturn("§1[repair]");
        var event = new SignChangeEvent(f.block, f.player, new String[]{"%allium_test%", "hand", "", ""}, Side.FRONT);

        f.service.changing(event);

        assertFalse(event.isCancelled());
        assertEquals("%allium_test%", event.getLine(0));
        assertTrue(f.data.isEmpty());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void ordinarySignPlaceholdersUseTheEditingPlayerAndRequirePermission(boolean allowed) {
        var f = new Fixture(SignIdentity.Type.COLOR, false);
        f.data.clear();
        f.config.set("enabledSigns", List.of());
        var placeholders = mock(codes.castled.allium.placeholder.AlliumPlaceholders.class);
        when(f.plugin.getPlaceholders()).thenReturn(placeholders);
        when(placeholders.request(f.player, "nickname")).thenReturn("Alice");
        when(f.player.hasPermission("allium.sign.placeholderapi")).thenReturn(allowed);
        var event = new SignChangeEvent(f.block, f.player, new String[]{"%allium_nickname%", "", "", ""}, Side.BACK);

        f.service.changing(event);

        assertFalse(event.isCancelled());
        assertEquals(allowed ? "Alice" : "%allium_nickname%", event.getLine(0));
        assertTrue(f.data.isEmpty());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,true", "true,false"})
    void regularSignLeavesCodesLiteralWhenColorIsDisabledOrDenied(boolean enabled, boolean permitted) {
        var f = new Fixture(SignIdentity.Type.COLOR, false);
        f.data.clear();
        f.config.set("enabledSigns", enabled ? List.of("color") : List.of());
        when(f.player.hasPermission("allium.signs.create.color")).thenReturn(permitted);
        var event = new SignChangeEvent(f.block, f.player, new String[]{"&aGreen", "", "", ""}, Side.FRONT);

        new SignService(f.plugin).changing(event);
        f.drain();

        assertFalse(event.isCancelled());
        assertEquals("&aGreen", event.getLine(0));
        assertTrue(f.data.isEmpty());
    }

    @org.junit.jupiter.api.Test void disabledSignCreationKeepsVanillaTextAndNotifies(){var f=new Fixture(SignIdentity.Type.BALANCE,false);f.config.set("enabledSigns",List.of());when(f.plugin.getMessageManager()).thenReturn(mock(codes.castled.allium.message.MessageManager.class));var event=f.edit();String[] before=event.getLines().clone();new SignService(f.plugin).changing(event);f.drain();assertFalse(event.isCancelled());assertArrayEquals(before,event.getLines());assertTrue(f.data.isEmpty());verify(f.plugin.getMessageManager()).send(eq(f.player),eq(codes.castled.allium.message.Messages.SIGN_DISABLED),any(String[].class));}
    @org.junit.jupiter.api.Test void activeUnwaxedFaceBlocksOnlyInteractionEditor(){var f=new Fixture(SignIdentity.Type.REPAIR,false);assertTrue(f.service.blocksEditor(f.sign,Side.FRONT,"INTERACT"));assertFalse(f.service.blocksEditor(f.sign,Side.FRONT,"PLUGIN"));assertFalse(f.service.blocksEditor(f.sign,Side.FRONT,"PLACE"));assertFalse(f.service.blocksEditor(f.sign,Side.BACK,"INTERACT"));f.config.set("enabledSigns",List.of());assertFalse(new SignService(f.plugin).blocksEditor(f.sign,Side.FRONT,"INTERACT"));}
    @org.junit.jupiter.api.Test void disabledHeaderCannotEraseAnExistingSignWithoutBreakPermission(){var f=new Fixture(SignIdentity.Type.REPAIR,false);f.config.set("enabledSigns",List.of());var event=f.edit();f.data.put(new NamespacedKey("allium","sign_front"),new SignIdentity(UUID.randomUUID(),SignIdentity.Type.REPAIR,"",false).encode());when(f.player.hasPermission("allium.signs.break.repair")).thenReturn(false);event.setLine(0,"[balance]");new SignService(f.plugin).changing(event);f.drain();assertTrue(event.isCancelled());assertFalse(f.data.isEmpty());}
    @org.junit.jupiter.api.Test void repairSignStoresModeAndExactPrice(){
        var f=new Fixture(SignIdentity.Type.REPAIR,false);
        var event=f.edit();
        event.setLine(1,"aLL");
        event.setLine(2,"$6,000.25");
        f.service.changing(event);
        f.drain();
        assertEquals("§1[Repair]",event.getLine(0));
        assertEquals("All",event.getLine(1));
        var stored=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertEquals("all",stored.argument());
        assertEquals(600025,stored.price().minor());
    }
    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"wheel,100,2","hand,1.001,3"})
    void invalidRepairLineIsVisibleAndDoesNotAuthorizeUse(String mode,String price,int line){
        var f=new Fixture(SignIdentity.Type.REPAIR,false);
        var event=f.edit();
        event.setLine(1,mode);
        event.setLine(2,price);
        f.service.changing(event);
        f.drain();
        assertEquals("§c[Repair]",event.getLine(0));
        assertTrue(event.getLine(line-1).startsWith("§c<"));
        assertTrue(f.data.isEmpty());
        verify(f.plugin.getMessageManager()).send(eq(f.player),eq(codes.castled.allium.message.Messages.SIGN_INVALID_LINE),
                eq("{line}"),eq(Integer.toString(line)),eq("{options}"),anyString());
    }
    // Baseline Spigot 1.20 lacks this accessor; model the newer platform capability.
    interface WaxedSign extends Sign { boolean isWaxed(); }
    static final class Fixture {
        final PluginStart plugin=mock(PluginStart.class);
        final Player player=mock(Player.class);
        final WaxedSign sign=mock(WaxedSign.class);
        final Block block=mock(Block.class);
        final PersistentDataContainer pdc=mock(PersistentDataContainer.class);
        final Map<NamespacedKey,String> data=new HashMap<>();
        final Deque<Runnable> callbacks=new ArrayDeque<>();
        final YamlConfiguration config=new YamlConfiguration();
        final BukkitCommandRenderer renderer=mock(BukkitCommandRenderer.class);
        final TravelService travel=mock(TravelService.class);
        final CommandManager commands=mock(CommandManager.class);
        final codes.castled.allium.command.spec.CommandFamilyPolicy policy=mock(codes.castled.allium.command.spec.CommandFamilyPolicy.class);
        final org.bukkit.inventory.Inventory freeInventory=mock(org.bukkit.inventory.Inventory.class);
        final org.bukkit.inventory.PlayerInventory playerInventory=mock(org.bukkit.inventory.PlayerInventory.class);
        final org.bukkit.inventory.ItemStack handItem=mock(org.bukkit.inventory.ItemStack.class);
        final PaidSignService paidSigns=mock(PaidSignService.class);
        final World world=mock(World.class);
        final SignIdentity.Type type;
        final TradeSignService tradeSigns=mock(TradeSignService.class);
        final SignService service;
        Fixture(SignIdentity.Type type,boolean waxed){
            when(plugin.getMessageManager()).thenReturn(mock(codes.castled.allium.message.MessageManager.class));
            this.type=type;when(plugin.getName()).thenReturn("Allium");when(plugin.getConfig()).thenReturn(config);
            config.set("enabledSigns",Arrays.stream(SignIdentity.Type.values()).map(SignIdentity.Type::key).toList());
            config.set("sign-use-per-second",4);
            var server=mock(Server.class);when(plugin.getServer()).thenReturn(server);
            when(server.createInventory(eq(player),eq(36),anyString())).thenReturn(freeInventory);
            when(player.getInventory()).thenReturn(playerInventory);
            when(handItem.getType()).thenReturn(Material.DIAMOND_SWORD);
            when(handItem.getAmount()).thenReturn(1);
            when(playerInventory.getItemInMainHand()).thenReturn(handItem);
            when(playerInventory.getStorageContents()).thenReturn(new org.bukkit.inventory.ItemStack[]{
                    new org.bukkit.inventory.ItemStack(Material.STONE,16),null});
            var scheduler=mock(TaskScheduler.class);when(plugin.getScheduler()).thenReturn(scheduler);
            doAnswer(call->{callbacks.add(call.getArgument(0));return codes.castled.allium.scheduler.TaskHandle.NONE;}).when(scheduler).runOnServerLater(any(Runnable.class),anyLong());
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());when(player.isOnline()).thenReturn(true);when(player.hasPermission(anyString())).thenReturn(true);
            when(player.getEyeLocation()).thenReturn(new Location(world,.5,65,2.5));when(sign.getLocation()).thenReturn(new Location(world,0,64,0));
            when(player.getLocation()).thenReturn(new Location(world,.5,64,2.5));
            var spawnedMob=mock(org.bukkit.entity.Zombie.class);
            when(world.spawn(any(Location.class),eq(org.bukkit.entity.Zombie.class))).thenReturn(spawnedMob);
            when(world.spawnEntity(any(Location.class),any(org.bukkit.entity.EntityType.class))).thenReturn(spawnedMob);
            var rotation=mock(Rotatable.class);when(rotation.getRotation()).thenReturn(BlockFace.SOUTH);when(sign.getBlockData()).thenReturn(rotation);
            when(block.getState()).thenReturn(sign);when(sign.isWaxed()).thenReturn(waxed);when(sign.getPersistentDataContainer()).thenReturn(pdc);
            when(pdc.get(any(NamespacedKey.class),eq(PersistentDataType.STRING))).thenAnswer(call->data.get(call.getArgument(0)));
            doAnswer(call->{data.put(call.getArgument(0),call.getArgument(2));return null;}).when(pdc).set(any(NamespacedKey.class),eq(PersistentDataType.STRING),anyString());
            doAnswer(call->{data.remove(call.getArgument(0));return null;}).when(pdc).remove(any());
            var defaultPrice=(type==SignIdentity.Type.BUY||type==SignIdentity.Type.SELL)
                    ?new codes.castled.allium.economy.Money(500):new codes.castled.allium.economy.Money(0);
            data.put(new NamespacedKey("allium","sign_front"),new SignIdentity(UUID.randomUUID(),type,defaultArg(),false,defaultPrice,defaultPrice.minor()>0).encode());
            when(plugin.getCommandManager()).thenReturn(commands);when(commands.getFamilyPolicy()).thenReturn(policy);
            when(commands.getRenderedCommands()).thenReturn(Map.of(command(),renderer));when(plugin.getCommand(command())).thenReturn(mock(PluginCommand.class));
            var modules=mock(ModuleManager.class);when(plugin.getModuleManager()).thenReturn(modules);
            var essentials=mock(EssentialsModule.class);when(essentials.isEnabled()).thenReturn(true);when(modules.getModule("essentials")).thenReturn(essentials);
            var kits=mock(KitsModule.class);when(kits.isEnabled()).thenReturn(true);when(modules.getModule("kits")).thenReturn(kits);
            var mail=mock(MailModule.class);when(mail.isEnabled()).thenReturn(true);when(modules.getModule("mail")).thenReturn(mail);
            var economy=mock(EconomyModule.class);when(economy.isEnabled()).thenReturn(true);when(modules.getModule("economy")).thenReturn(economy);
            var warps=mock(TravelModule.class);when(warps.isEnabled()).thenReturn(true);when(warps.travel()).thenReturn(travel);when(modules.getModule("travel")).thenReturn(warps);
            var rtp=mock(RtpModule.class);when(rtp.isEnabled()).thenReturn(true);when(modules.getModule("rtp")).thenReturn(rtp);
            var signsModule=mock(SignsModule.class);when(signsModule.isEnabled()).thenReturn(true);when(modules.getModule("signs")).thenReturn(signsModule);
            when(player.getName()).thenReturn("Alice");
            when(tradeSigns.handleBreak(any(),any(),any())).thenAnswer(call->((Player)call.getArgument(0)).hasPermission("allium.signs.break.trade"));
            service=new SignService(plugin,null,paidSigns,tradeSigns);
        }
        String defaultArg(){return switch(type){
            case REPAIR->"hand";case GAMEMODE->"creative";case TIME->"day";case WEATHER->"sun";
            case FREE->"stone";case ENCHANT->"*|sharpness:1";case SPAWNMOB->"2|zombie";case BUY,SELL->"4|stone";
            case TRADE->TradeSignSpec.encodeArgument(UUID.randomUUID(),
                    TradeSignSpec.Offer.money(new codes.castled.allium.economy.Money(500)),
                    TradeSignSpec.Offer.item("stone",4));
            case RANDOMTELEPORT->"wild";
            default->"paid";
        };}
        String command(){return switch(type){
            case COLOR->"color";case CARTOGRAPHY->"cartographytable";case RANDOMTELEPORT->"rtp";default->type.key();
        };}
        String module(){return switch(type){case WARP->"travel";case KIT->"kits";case MAIL->"mail";case BALANCE,BUY,SELL->"economy";case RANDOMTELEPORT->"rtp";case TRADE->"signs";default->"essentials";};}
        PlayerInteractEvent click(){return new PlayerInteractEvent(player,Action.RIGHT_CLICK_BLOCK,null,block,BlockFace.SOUTH,EquipmentSlot.HAND);}
        SignChangeEvent edit(){
            data.clear();
            String[] lines=switch(type){
                case ENCHANT->new String[]{"[enchant]","*","sharpness:1",""};
                case SPAWNMOB->new String[]{"[spawnmob]","2","zombie",""};
                case BUY->new String[]{"[buy]","4","stone","$5"};
                case SELL->new String[]{"[sell]","4","stone","$5"};
                case TRADE->new String[]{"[trade]","$5","4 stone:4",""};
                default->new String[]{"["+type.key()+"]",defaultArg(),"",""};
            };
            var event=new SignChangeEvent(block,player,lines,Side.FRONT);
            var face=mock(SignSide.class);when(face.getLines()).thenAnswer(call->event.getLines());when(sign.getSide(Side.FRONT)).thenReturn(face);return event;
        }
        void drain(){while(!callbacks.isEmpty())callbacks.remove().run();}
        void noAction(){verifyNoInteractions(renderer,travel,paidSigns,tradeSigns);verify(player,never()).openInventory(any(org.bukkit.inventory.Inventory.class));}
        void action(){
            if(type==SignIdentity.Type.COLOR){noAction();return;}
            if(type==SignIdentity.Type.FREE){verify(player).openInventory(freeInventory);return;}
            if(type==SignIdentity.Type.ENCHANT){verify(plugin.getMessageManager(),never()).send(eq(player),eq(codes.castled.allium.message.Messages.UTILITY_HOLD_ITEM));return;}
            if(type==SignIdentity.Type.SPAWNMOB){verify(plugin.getMessageManager()).send(eq(player),eq(codes.castled.allium.message.Messages.SPAWNMOB_SPAWNED),eq("{count}"),eq("2"),eq("{mob}"),eq("zombie"));return;}
            if(type==SignIdentity.Type.BUY){verify(paidSigns).startBuy(eq(player),any(),any(),eq(4),eq("Stone"),any());return;}
            if(type==SignIdentity.Type.SELL){verify(paidSigns).startSell(eq(player),any(),any(),eq(4),eq("Stone"),any());return;}
            if(type==SignIdentity.Type.TRADE){verify(tradeSigns).interact(eq(player),eq(block),eq(Side.FRONT),any(),any(),any());return;}
            if(type==SignIdentity.Type.WARP)verify(travel).useSign(player,"paid",false);
            else verify(renderer).onCommand(eq(player),any(),eq(command()),aryEq(switch(type){
                case KIT->new String[]{"paid"};
                case MAIL->new String[]{"read"};
                case REPAIR->new String[]{"hand"};
                case GAMEMODE->new String[]{"creative"};
                case TIME->new String[]{"set","day"};
                case WEATHER->new String[]{"sun"};
                case RANDOMTELEPORT->new String[]{"wild"};
                default->new String[0];
            }));
        }
    }
    @ParameterizedTest @EnumSource(SignIdentity.Type.class)
    void permissionsFenceCreateUseAndBreak(SignIdentity.Type type){
        var f=new Fixture(type,false);when(f.player.hasPermission(anyString())).thenReturn(false);
        f.service.using(f.click());assertTrue(f.callbacks.isEmpty());f.noAction();
        var breaking=new BlockBreakEvent(f.block,f.player);f.service.breaking(breaking);assertTrue(breaking.isCancelled());
        var edit=f.edit();f.service.changing(edit);f.drain();assertTrue(edit.isCancelled());assertTrue(f.data.isEmpty());
    }
    @ParameterizedTest @EnumSource(SignIdentity.Type.class)
    void protectionCanCancelAfterAdmissionBeforeAnyEffect(SignIdentity.Type type){
        var f=new Fixture(type,true);var click=f.click();f.service.using(click);assertEquals(1,f.callbacks.size());click.setCancelled(true);f.drain();f.noAction();
        var edit=f.edit();f.service.changing(edit);edit.setCancelled(true);f.drain();assertTrue(f.data.isEmpty());
    }
    @ParameterizedTest @EnumSource(SignIdentity.Type.class)
    void waxedSignsRouteToTheSameService(SignIdentity.Type type){exercise(type,true);}
    @ParameterizedTest @EnumSource(SignIdentity.Type.class)
    void unwaxedSignsRouteToTheSameService(SignIdentity.Type type){exercise(type,false);}
    private void exercise(SignIdentity.Type type,boolean waxed){
        var f=new Fixture(type,waxed);f.service.using(f.click());assertEquals(1,f.callbacks.size());f.drain();f.action();
        var breaking=new BlockBreakEvent(f.block,f.player);f.service.breaking(breaking);assertFalse(breaking.isCancelled());
    }
    @ParameterizedTest @EnumSource(SignIdentity.Type.class)
    void disablingTypeCommandOrModulePreventsEffects(SignIdentity.Type type){
        var typeOff=new Fixture(type,true);typeOff.config.set("enabledSigns",List.of());new SignService(typeOff.plugin).using(typeOff.click());assertTrue(typeOff.callbacks.isEmpty());typeOff.noAction();
        var commandOff=new Fixture(type,true);when(commandOff.policy.isDisabled(commandOff.command())).thenReturn(true);commandOff.service.using(commandOff.click());commandOff.drain();commandOff.noAction();
        var moduleOff=new Fixture(type,true);moduleOff.config.set("modules."+moduleOff.module(),false);moduleOff.service.using(moduleOff.click());moduleOff.drain();moduleOff.noAction();
    }
    @org.junit.jupiter.api.Test void pricedKitSignStoresPriceOverrideAndRoutesToClaimFromSign(){
        var f=new Fixture(SignIdentity.Type.KIT,false);
        var kitsModule=(KitsModule)f.plugin.getModuleManager().getModule("kits");
        var kitService=mock(codes.castled.allium.kit.KitService.class);
        when(kitsModule.kits()).thenReturn(kitService);
        when(kitService.definitions()).thenReturn(Map.of("starter",
                new codes.castled.allium.kit.KitDefinition("starter",true,0,false,"100.00",List.of("diamond 1"),"starter.yml")));
        var edit=f.edit();
        edit.setLine(1,"starter");
        edit.setLine(2,"$400");
        f.service.changing(edit);
        f.drain();
        assertEquals("§1[Kit]",edit.getLine(0));
        assertEquals("$400",edit.getLine(2));
        var stored=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertTrue(stored.priceOverride());
        assertEquals(40_000,stored.price().minor());
        f.service.using(f.click());
        f.drain();
        verify(kitService).claimFromSign(eq(f.player),eq("starter"),eq(new codes.castled.allium.economy.Money(40_000)),any());
    }
    @org.junit.jupiter.api.Test void unsafeSignPricesRefusesDiscountedKitByDefaultAndAllowsWhenEnabled(){
        var f=new Fixture(SignIdentity.Type.KIT,false);
        var kitsModule=(KitsModule)f.plugin.getModuleManager().getModule("kits");
        var kitService=mock(codes.castled.allium.kit.KitService.class);
        when(kitsModule.kits()).thenReturn(kitService);
        when(kitService.definitions()).thenReturn(Map.of("vip",
                new codes.castled.allium.kit.KitDefinition("vip",true,0,false,"500.00",List.of("diamond 1"),"vip.yml")));
        var blocked=f.edit();
        blocked.setLine(1,"vip");
        blocked.setLine(2,"$250");
        f.service.changing(blocked);
        f.drain();
        assertEquals("§c[Kit]",blocked.getLine(0));
        assertEquals("§c<price>",blocked.getLine(2));
        assertTrue(f.data.isEmpty());
        verify(f.plugin.getMessageManager()).send(eq(f.player),eq(codes.castled.allium.message.Messages.SIGN_UNSAFE_PRICE),
                eq("{price}"),eq("$250"),eq("{cost}"),eq("$500"));

        f.config.set("unsafe-sign-prices",true);
        var allowedService=new SignService(f.plugin);
        var allowed=f.edit();
        allowed.setLine(1,"vip");
        allowed.setLine(2,"$0");
        allowedService.changing(allowed);
        f.drain();
        assertEquals("§1[Kit]",allowed.getLine(0));
        var stored=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertTrue(stored.priceOverride());
        assertEquals(0,stored.price().minor());
    }
    @org.junit.jupiter.api.Test void pricedPublicWarpAndHealSignsAcceptShorthandAndRouteThroughPaidSignService(){
        var f=new Fixture(SignIdentity.Type.WARP,false);
        var paidSigns=mock(PaidSignService.class);
        var service=new SignService(f.plugin,null,paidSigns);
        var edit=f.edit();
        edit.setLine(1,"market");
        edit.setLine(2,"public");
        edit.setLine(3,"$1k");
        service.changing(edit);
        f.drain();
        assertEquals("§1[Warp]",edit.getLine(0));
        assertEquals("$1K",edit.getLine(3));
        var stored=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertTrue(stored.publicWarp());
        assertEquals(100_000,stored.price().minor());
        when(f.travel.canUseSign(f.player,"market",true)).thenReturn(true);
        service.using(f.click());
        f.drain();
        verify(paidSigns).start(eq(f.player),eq(stored),any(),any());
    }

    @org.junit.jupiter.api.Test void spawnmobSignSpawnsTamedWolfOwnedByPlayerAndSupportsShortPrices(){
        var paidSigns=mock(PaidSignService.class);
        List<Boolean> outcomes = new ArrayList<>();
        doAnswer(call -> {
            call.<PaidSignService.Action>getArgument(3).deliver(() -> true, outcomes::add);
            return null;
        }).when(paidSigns).start(any(),any(),any(),any());
        var f=new Fixture(SignIdentity.Type.SPAWNMOB,false);
        var svc=new SignService(f.plugin,null,paidSigns);
        var edit=f.edit();
        edit.setLine(0,"[Spawnmob]");
        edit.setLine(1,"1");
        edit.setLine(2,"wolf:tamed");
        edit.setLine(3,"$1100");
        svc.changing(edit);
        f.drain();
        assertEquals("§1[Spawnmob]",edit.getLine(0));
        assertEquals("$1.1K",edit.getLine(3));
        var stored=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertEquals("1|wolf:tamed",stored.argument());
        assertEquals(110_000,stored.price().minor());

        // Survival player only needs allium.signs.use.spawnmob, NOT allium.spawnmob.wolf.
        when(f.player.hasPermission(anyString())).thenAnswer(inv->"allium.signs.use.spawnmob".equals(inv.getArgument(0)));
        var wolf=mock(org.bukkit.entity.Wolf.class);
        when(wolf.isValid()).thenReturn(true);
        when(f.world.spawn(any(Location.class),eq(org.bukkit.entity.Wolf.class))).thenReturn(wolf);
        svc.using(f.click());
        f.drain();
        verify(paidSigns).start(eq(f.player),eq(stored),any(),any());
        assertEquals(List.of(true), outcomes);
        verify(wolf).setTamed(true);
        verify(wolf).setOwner(f.player);
        verify(f.plugin.getMessageManager()).send(eq(f.player),eq(codes.castled.allium.message.Messages.SPAWNMOB_SPAWNED),
                eq("{count}"),eq("1"),eq("{mob}"),eq("wolf"));
    }

    @org.junit.jupiter.api.Test void paidSpawnRollsBackEarlierMobsWhenAnotherSpawnIsCanceled() {
        var f = new Fixture(SignIdentity.Type.SPAWNMOB, false);
        var paidSigns = mock(PaidSignService.class);
        var outcomes = new ArrayList<Boolean>();
        doAnswer(call -> {
            call.<PaidSignService.Action>getArgument(3).deliver(() -> true, outcomes::add);
            return null;
        }).when(paidSigns).start(any(), any(), any(), any());
        var service = new SignService(f.plugin, null, paidSigns);
        var edit = f.edit();
        edit.setLine(1, "2");
        edit.setLine(2, "wolf");
        edit.setLine(3, "$1");
        service.changing(edit);
        f.drain();

        var first = mock(org.bukkit.entity.Wolf.class);
        var canceled = mock(org.bukkit.entity.Wolf.class);
        when(first.isValid()).thenReturn(true);
        when(f.world.spawn(any(Location.class), eq(org.bukkit.entity.Wolf.class))).thenReturn(first, canceled);
        service.using(f.click());
        f.drain();

        assertEquals(List.of(false), outcomes);
        verify(first).remove();
    }

    @org.junit.jupiter.api.Test void paidEnchantDeclinesWhenThePlayerSwitchesHandsBeforeDelivery() {
        var f = new Fixture(SignIdentity.Type.ENCHANT, false);
        var paidSigns = mock(PaidSignService.class);
        var service = new SignService(f.plugin, null, paidSigns);
        var enchant = mock(org.bukkit.enchantments.Enchantment.class);
        when(enchant.getMaxLevel()).thenReturn(5);
        when(enchant.canEnchantItem(f.handItem)).thenReturn(true);
        when(f.handItem.clone()).thenReturn(f.handItem);
        var sign = new SignIdentity(UUID.randomUUID(), SignIdentity.Type.ENCHANT, "*|sharpness:1", false,
                new codes.castled.allium.economy.Money(100));
        f.data.put(new NamespacedKey("allium", "sign_front"), sign.encode());

        try (var adapter = mockStatic(codes.castled.allium.item.library.EnchantmentAdapter.class)) {
            adapter.when(() -> codes.castled.allium.item.library.EnchantmentAdapter.find("sharpness"))
                    .thenReturn(Optional.of(enchant));
            service.using(f.click());
            f.drain();
        }
        var action = org.mockito.ArgumentCaptor.forClass(PaidSignService.Action.class);
        verify(paidSigns).start(eq(f.player), eq(sign), any(), action.capture());
        var replacement = mock(org.bukkit.inventory.ItemStack.class);
        when(f.playerInventory.getItemInMainHand()).thenReturn(replacement);
        var outcomes = new ArrayList<Boolean>();
        action.getValue().deliver(() -> true, outcomes::add);

        assertEquals(List.of(false), outcomes);
        verifyNoInteractions(replacement);
        verify(f.handItem, never()).addEnchantment(any(), anyInt());
    }

    @org.junit.jupiter.api.Test void shortPriceFormattingRespectsConfigFlag(){
        var d=codes.castled.allium.economy.EconomyDisplay.DEFAULT;
        assertEquals("$100",d.formatSign(new codes.castled.allium.economy.Money(10_000),true));
        assertEquals("$999",d.formatSign(new codes.castled.allium.economy.Money(99_900),true));
        assertEquals("$1K",d.formatSign(new codes.castled.allium.economy.Money(100_000),true));
        assertEquals("$1.1K",d.formatSign(new codes.castled.allium.economy.Money(110_000),true));
        assertEquals("$1.25K",d.formatSign(new codes.castled.allium.economy.Money(125_000),true));
        assertEquals("$1M",d.formatSign(new codes.castled.allium.economy.Money(100_000_000),true));
        assertEquals("$1.5M",d.formatSign(new codes.castled.allium.economy.Money(150_000_000),true));
        assertEquals("$1,000",d.formatSign(new codes.castled.allium.economy.Money(100_000),false));
        assertEquals("$1,100",d.formatSign(new codes.castled.allium.economy.Money(110_000),false));
    }

    @org.junit.jupiter.api.Test void legacyEssentialsDarkBlueSignsAdoptIntoAlliumPdc(){
        var f=new Fixture(SignIdentity.Type.SPAWNMOB,false);
        f.data.clear();
        f.config.set("adopt-essentials-signs",true);
        var svc=new SignService(f.plugin);
        var front=mock(SignSide.class);
        when(front.getLines()).thenReturn(new String[]{"§1[Spawnmob]","1","wolf:tamed","$100"});
        when(f.sign.getSide(Side.FRONT)).thenReturn(front);
        assertTrue(svc.adoptEssentialsSign(f.sign,Side.FRONT));
        var adopted=SignIdentity.decode(f.data.get(new NamespacedKey("allium","sign_front"))).orElseThrow();
        assertEquals(SignIdentity.Type.SPAWNMOB,adopted.type());
        assertEquals("1|wolf:tamed",adopted.argument());
        assertEquals(10_000,adopted.price().minor());

        // Plain uncolored [Spawnmob] written by a player is never adopted.
        f.data.clear();
        when(front.getLines()).thenReturn(new String[]{"[Spawnmob]","1","wolf:tamed","$100"});
        assertFalse(svc.adoptEssentialsSign(f.sign,Side.FRONT));
        assertTrue(f.data.isEmpty());
    }

    @org.junit.jupiter.api.Test void buyAndSellSignsValidateLinesFormatPriceAndAdoptLegacyEssentialsSigns(){
        var f=new Fixture(SignIdentity.Type.BUY,false);
        var buyEdit=f.edit();
        buyEdit.setLine(0,"[Buy]");
        buyEdit.setLine(1,"64");
        buyEdit.setLine(2,"diamond");
        buyEdit.setLine(3,"$1500");
        f.service.changing(buyEdit);
        f.drain();
        assertEquals("§1[Buy]",buyEdit.getLine(0));
        assertEquals("$1.5K",buyEdit.getLine(3));
        var storedBuy=SignIdentity.decode(f.data.values().iterator().next()).orElseThrow();
        assertEquals(SignIdentity.Type.BUY,storedBuy.type());
        assertEquals("64|diamond",storedBuy.argument());
        assertEquals(150_000,storedBuy.price().minor());

        // Invalid amount, item, or zero price marks sign red and never writes PDC.
        var badAmount=f.edit();
        badAmount.setLine(1,"0");
        f.service.changing(badAmount);
        f.drain();
        assertEquals("§c[Buy]",badAmount.getLine(0));
        assertEquals("§c<amount>",badAmount.getLine(1));
        assertTrue(f.data.isEmpty());

        var badItem=f.edit();
        badItem.setLine(2,"not_a_real_item_xyz");
        f.service.changing(badItem);
        f.drain();
        assertEquals("§c[Buy]",badItem.getLine(0));
        assertEquals("§c<item>",badItem.getLine(2));
        assertTrue(f.data.isEmpty());

        var zeroPrice=f.edit();
        zeroPrice.setLine(3,"$0");
        f.service.changing(zeroPrice);
        f.drain();
        assertEquals("§c[Buy]",zeroPrice.getLine(0));
        assertEquals("§c<price>",zeroPrice.getLine(3));
        assertTrue(f.data.isEmpty());

        // Legacy Essentials dark-blue [Buy] and [Sell] adopt into Allium PDC; uncolored text does not.
        f.config.set("adopt-essentials-signs",true);
        var svc=new SignService(f.plugin,null,f.paidSigns);
        var front=mock(SignSide.class);
        when(f.sign.getSide(Side.FRONT)).thenReturn(front);

        when(front.getLines()).thenReturn(new String[]{"§1[Buy]","16","oak_log","$40"});
        assertTrue(svc.adoptEssentialsSign(f.sign,Side.FRONT));
        var adoptedBuy=SignIdentity.decode(f.data.get(new NamespacedKey("allium","sign_front"))).orElseThrow();
        assertEquals(SignIdentity.Type.BUY,adoptedBuy.type());
        assertEquals("16|oak_log",adoptedBuy.argument());
        assertEquals(4_000,adoptedBuy.price().minor());

        f.data.clear();
        when(front.getLines()).thenReturn(new String[]{"§1[Sell]","32","cobblestone","$12.50"});
        assertTrue(svc.adoptEssentialsSign(f.sign,Side.FRONT));
        var adoptedSell=SignIdentity.decode(f.data.get(new NamespacedKey("allium","sign_front"))).orElseThrow();
        assertEquals(SignIdentity.Type.SELL,adoptedSell.type());
        assertEquals("32|cobblestone",adoptedSell.argument());
        assertEquals(1_250,adoptedSell.price().minor());

        f.data.clear();
        when(front.getLines()).thenReturn(new String[]{"[Sell]","32","cobblestone","$12.50"});
        assertFalse(svc.adoptEssentialsSign(f.sign,Side.FRONT));
        assertTrue(f.data.isEmpty());
    }
}
