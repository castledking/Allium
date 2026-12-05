package codes.castled.allium.hide;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SuggestionRequestsTest {

    @Test
    void anUnansweredRequestDoesNotPoisonTheClientsNextUseOfZero() {
        var requests = new SuggestionRequests();
        UUID player = UUID.randomUUID();

        var noReply = requests.forward(player, 0, "/pt no_such_subcommand");
        var retry = requests.forward(player, 1, "/pt en");
        assertEquals(1, requests.take(player, retry.serverId()).clientId());

        var reused = requests.forward(player, 0, "/pt enable la");
        assertNotEquals(noReply.serverId(), reused.serverId());
        assertNull(requests.take(player, noReply.serverId()), "a late reply cannot be attributed to the new command");
        assertEquals(reused, requests.take(player, reused.serverId()));
        assertEquals(0, reused.clientId());
        assertEquals("/pt enable la", reused.input());
    }

    @Test
    void aNewerRequestSupersedesTheOldOneEvenWhenTheirClientIdsMatch() {
        var requests = new SuggestionRequests();
        UUID player = UUID.randomUUID();
        var old = requests.forward(player, 0, "/pt get la");
        var current = requests.forward(player, 0, "/lp user Ada permission set allium.he");

        assertTrue(SuggestionRequests.isForwarded(old.serverId()));
        assertFalse(SuggestionRequests.isForwarded(current.clientId()));
        assertNull(requests.take(player, old.serverId()));
        assertEquals(current, requests.take(player, current.serverId()));
        assertNull(requests.take(player, current.serverId()));
    }

    @Test
    void stateIsIsolatedByConnectionAndClearedOnQuit() {
        var requests = new SuggestionRequests();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var a = requests.forward(first, 0, "/pt get ");
        var b = requests.forward(second, 0, "/pt enable ");

        assertNull(requests.take(first, b.serverId()));
        requests.forget(first);
        assertNull(requests.take(first, a.serverId()));
        assertEquals(b, requests.take(second, b.serverId()));

        var later = requests.forward(second, 0, "/pt ");
        requests.clear();
        assertNull(requests.take(second, later.serverId()));
    }
}
