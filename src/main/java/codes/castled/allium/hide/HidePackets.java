package codes.castled.allium.hide;

import codes.castled.allium.PluginStart;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTabComplete;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDeclareCommands;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTabComplete;
import org.bukkit.entity.Player;
import java.util.*;

/** Packet metadata filtering uses immutable snapshots; no Bukkit permissions or disk reads on Netty. */
final class HidePackets extends PacketListenerAbstract implements HidePacketHooks {
    private final HideService service;
    private final PluginStart plugin;
    private final SuggestionRequests requests=new SuggestionRequests();
    private long lastWarning;
    HidePackets(HideService service,PluginStart plugin){super(PacketListenerPriority.HIGHEST);this.service=service;this.plugin=plugin;PacketEvents.getAPI().getEventManager().registerListener(this);}
    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Client.TAB_COMPLETE
                || !(event.getPlayer() instanceof Player player)) return;
        UUID playerId = player.getUniqueId();
        if (!service.settings().enabled()) {
            requests.forget(playerId);
            return;
        }
        var packet = new WrapperPlayClientTabComplete(event);
        Integer id = packet.getTransactionId().orElse(null);
        if (id == null) return;

        var view = service.viewer(playerId);
        String text = Objects.toString(packet.getText(), "");
        if (view == null || text.length() > 4096 || (text.trim().equals("/") && !view.bypassesCompletionFilters()
                && view.settings().filterSuggestions() && view.settings().cancelBareSlash())) {
            requests.forget(playerId);
            event.setCancelled(true);
            return;
        }
        var request = requests.forward(playerId, id, text);
        packet.setTransactionId(request.serverId());
        event.markForReEncode(true);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        boolean suggestions = event.getPacketType() == PacketType.Play.Server.TAB_COMPLETE;
        boolean commandTree = event.getPacketType() == PacketType.Play.Server.DECLARE_COMMANDS;
        if (event.isCancelled() || (!suggestions && !commandTree) || !(event.getPlayer() instanceof Player player)) return;
        try {
            UUID playerId = player.getUniqueId();
            if (suggestions) {
                filterReply(event, playerId);
            } else if (service.settings().enabled()) {
                var view = service.viewer(playerId);
                if (view == null) {
                    event.setCancelled(true);
                    return;
                }
                var packet = new WrapperPlayServerDeclareCommands(event);
                var tree = CommandTreeFilter.filter(packet.getNodes(), packet.getRootIndex(),
                        label -> HideService.packetVisible(view, label), service.scopedRoots(view), view.feedbackRoots(),
                        PacketEvents.getAPI().getServerManager().getVersion().name().equals("V_26_4")
                                || PacketEvents.getAPI().getServerManager().getVersion().name().equals("V_26_4_1"));
                packet.setNodes(tree.nodes());
                packet.setRootIndex(tree.root());
                event.markForReEncode(true);
            }
        }catch(RuntimeException|LinkageError malformed){
            event.setCancelled(true);long now=System.currentTimeMillis();synchronized(this){if(now-lastWarning>60_000){lastWarning=now;plugin.logger().warning("Hide command metadata refused: "+malformed.getClass().getSimpleName());}}
        }
    }

    private void filterReply(PacketSendEvent event, UUID player) {
        var packet = new WrapperPlayServerTabComplete(event);
        Integer id = packet.getTransactionId().orElse(null);
        SuggestionRequests.Request request = null;
        if (id != null && SuggestionRequests.isForwarded(id)) {
            request = requests.take(player, id);
            if (request == null) {
                event.setCancelled(true);
                return;
            }
            // Restore the client's ID even if hide was disabled while the provider was running.
            packet.setTransactionId(request.clientId());
            event.markForReEncode(true);
        }

        if (!service.settings().enabled()) return;
        var view = service.viewer(player);
        if (view == null || (request == null && !view.bypassesCompletionFilters()
                && view.settings().filterSuggestions() && view.settings().cancelUnknown())) {
            event.setCancelled(true);
            return;
        }
        if (request == null || !request.input().startsWith("/")) {
            filterUnmatched(event, packet, view);
            return;
        }

        String input = request.input();
        int start = packet.getCommandRange().map(WrapperPlayServerTabComplete.CommandRange::getBegin).orElse(-1);
        var matches = packet.getCommandMatches();
        if (matches == null) return;
        var kept = matches.stream().filter(match -> HideService.packetVisible(view,
                HidePolicy.suggestionPath(input, match.getText(), start))).toList();
        if (kept.isEmpty() && !view.bypassesCompletionFilters()) {
            event.setCancelled(true);
        } else if (kept.size() != matches.size()) {
            packet.setCommandMatches(kept);
            event.markForReEncode(true);
        }
    }

    private static void filterUnmatched(PacketSendEvent event,WrapperPlayServerTabComplete packet,HideService.Viewer viewer) {
        if(viewer.worldEditPositions().isEmpty())return;
        var matches=packet.getCommandMatches();
        if(matches==null||matches.isEmpty())return;
        var kept=matches.stream().filter(match->HideService.unmatchedSuggestionVisible(viewer,match.getText())).toList();
        if(kept.size()!=matches.size()){
            packet.setCommandMatches(kept);
            event.markForReEncode(true);
        }
    }
    @Override public void forget(UUID player){requests.forget(player);}
    @Override public void close(){requests.clear();try{PacketEvents.getAPI().getEventManager().unregisterListener(this);}catch(RuntimeException|LinkageError ignored){}}
}
