package codes.castled.allium.command.moderation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The arguments of /lockdown and /maintenance. */
class ServerAccessCommandTest {

    @Test
    void noArgumentsToggleAndAReasonTurnsItOn() {
        assertEquals(new ServerAccessCommand.Request(true, null), ServerAccessCommand.parse(new String[0], false));
        assertEquals(new ServerAccessCommand.Request(false, null), ServerAccessCommand.parse(new String[0], true));
        assertEquals(new ServerAccessCommand.Request(true, null), ServerAccessCommand.parse(new String[]{"on"}, true));
        assertEquals(new ServerAccessCommand.Request(true, "Back at 5pm"), ServerAccessCommand.parse(new String[]{"ON", "Back", "at", "5pm"}, false));
        assertEquals(new ServerAccessCommand.Request(true, "Raid in progress"), ServerAccessCommand.parse(new String[]{"Raid", "in", "progress"}, true));
        assertEquals(new ServerAccessCommand.Request(false, null), ServerAccessCommand.parse(new String[]{"off"}, false));
        assertNull(ServerAccessCommand.parse(new String[]{"off", "now"}, true), "off takes no reason");
    }
}
