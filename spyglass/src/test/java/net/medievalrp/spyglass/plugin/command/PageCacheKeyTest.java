package net.medievalrp.spyglass.plugin.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.junit.jupiter.api.Test;

/** Per-connection RCON keys (#385) and the empty-search marker (#388). */
class PageCacheKeyTest {

    private static RemoteConsoleCommandSender rcon(int port, List<Component> sink) {
        RemoteConsoleCommandSender sender = mock(RemoteConsoleCommandSender.class);
        when(sender.getName()).thenReturn("Rcon");
        when(sender.getAddress()).thenReturn(new InetSocketAddress("127.0.0.1", port));
        doAnswer(inv -> sink.add(inv.getArgument(0))).when(sender).sendMessage(any(Component.class));
        return sender;
    }

    @Test
    void rconConnectionsDoNotShareResults() {
        PageCache cache = new PageCache();
        List<Component> first = new ArrayList<>();
        List<Component> second = new ArrayList<>();
        RemoteConsoleCommandSender a = rcon(50001, first);
        RemoteConsoleCommandSender b = rcon(50002, second);

        cache.store(a, 1, i -> Component.text("result-a"));
        cache.store(b, 1, i -> Component.text("result-b"));
        cache.show(a, 1);

        assertThat(plain(first)).anyMatch(line -> line.contains("result-a"))
                .noneMatch(line -> line.contains("result-b"));
    }

    @Test
    void sameConnectionKeepsItsResultsAcrossCommands() {
        PageCache cache = new PageCache();
        List<Component> sink = new ArrayList<>();
        cache.store(rcon(50003, new ArrayList<>()), 1, i -> Component.text("mine"));

        // A fresh sender object for the same connection (each dispatch maps anew).
        RemoteConsoleCommandSender again = rcon(50003, sink);
        RemoteConsoleCommandSender wrapped = RconReplies.wrap(again, () -> null, () -> true, t -> { });

        assertThat(cache.show(wrapped, 1)).isTrue();
        assertThat(plain(sink)).anyMatch(line -> line.contains("mine"));
    }

    @Test
    void emptySearchIsReportedAsNoResultsNotAsNoSearch() {
        PageCache cache = new PageCache();
        List<Component> sink = new ArrayList<>();
        CommandSender sender = rcon(50004, sink);

        cache.storeEmpty(sender);

        assertThat(cache.show(sender, 1)).isFalse();
        assertThat(plain(sink)).anyMatch(line -> line.contains("last search returned no results"));
    }

    private static List<String> plain(List<Component> components) {
        return components.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
    }
}
