package codes.castled.allium.hide;

import codes.castled.allium.chat.CeGlyphs;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerListHeaderAndFooter;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;

/**
 * Expands CraftEngine glyphs ({@code <glyph:name>} tags and {@code :emoji:} shortcuts)
 * in TAB/chat-adjacent packets. This replaces Nexo's server-wide glyph transform,
 * which TAB header/footer/scoreboard rendering relied on.
 */
final class GlyphPackets extends PacketListenerAbstract {

    GlyphPackets() {
        super(PacketListenerPriority.HIGHEST);
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    void close() {
        try {
            PacketEvents.getAPI().getEventManager().unregisterListener(this);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        try {
            var type = event.getPacketType();
            boolean changed = false;
            if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
                var packet = new WrapperPlayServerPlayerInfoUpdate(event);
                for (var entry : packet.getEntries()) {
                    changed |= apply(entry.getDisplayName(), entry::setDisplayName);
                }
            } else if (type == PacketType.Play.Server.PLAYER_LIST_HEADER_AND_FOOTER) {
                var packet = new WrapperPlayServerPlayerListHeaderAndFooter(event);
                changed |= apply(packet.getHeader(), packet::setHeader);
                changed |= apply(packet.getFooter(), packet::setFooter);
            } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
                var packet = new WrapperPlayServerScoreboardObjective(event);
                changed |= apply(packet.getDisplayName(), packet::setDisplayName);
            } else if (type == PacketType.Play.Server.UPDATE_SCORE) {
                var packet = new WrapperPlayServerUpdateScore(event);
                changed |= apply(packet.getEntityDisplayName(), packet::setEntityDisplayName);
            } else if (type == PacketType.Play.Server.TEAMS) {
                var packet = new WrapperPlayServerTeams(event);
                var info = packet.getTeamInfo().orElse(null);
                if (info != null) {
                    changed |= apply(info.getDisplayName(), info::setDisplayName);
                    changed |= apply(info.getPrefix(), info::setPrefix);
                    changed |= apply(info.getSuffix(), info::setSuffix);
                }
            }
            if (changed) {
                event.markForReEncode(true);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Never break packet flow for a glyph miss.
        }
    }

    private static boolean apply(Component component, Consumer<Component> setter) {
        if (component == null) {
            return false;
        }
        Component transformed = CeGlyphs.transform(component);
        if (transformed.equals(component)) {
            return false;
        }
        setter.accept(transformed);
        return true;
    }
}
