package net.medievalrp.spyglass.plugin.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Late RCON replies go to the server console, tagged with the connection (#385). */
class RconRepliesTest {

    private RemoteConsoleCommandSender rcon;
    private ConsoleCommandSender console;
    private final List<Runnable> nextTick = new ArrayList<>();
    private final AtomicBoolean primary = new AtomicBoolean(true);
    private final List<Component> toRcon = new ArrayList<>();
    private final List<Component> toConsole = new ArrayList<>();

    @BeforeEach
    void setUp() {
        rcon = mock(RemoteConsoleCommandSender.class);
        console = mock(ConsoleCommandSender.class);
        when(rcon.getAddress()).thenReturn(new InetSocketAddress("127.0.0.1", 54321));
        when(rcon.getName()).thenReturn("Rcon");
        when(rcon.hasPermission("spyglass.search")).thenReturn(true);
        doAnswer(inv -> toRcon.add(inv.getArgument(0))).when(rcon).sendMessage(any(Component.class));
        doAnswer(inv -> toConsole.add(inv.getArgument(0))).when(console).sendMessage(any(Component.class));
    }

    private RemoteConsoleCommandSender wrap() {
        return RconReplies.wrap(rcon, () -> console, primary::get, nextTick::add);
    }

    @Test
    void messagesDuringDispatchStayOnTheRconConnection() {
        RemoteConsoleCommandSender wrapped = wrap();

        wrapped.sendMessage(Component.text("Querying records..."));

        assertThat(plain(toRcon)).containsExactly("Querying records...");
        assertThat(toConsole).isEmpty();
    }

    @Test
    void messagesAfterTheDispatchReturnedGoToTheConsoleWithTheConnection() {
        RemoteConsoleCommandSender wrapped = wrap();
        nextTick.forEach(Runnable::run); // the dispatch has returned

        wrapped.sendMessage(Component.text("HORSE died"));

        assertThat(toRcon).isEmpty();
        assertThat(plain(toConsole)).containsExactly("[RCON 127.0.0.1:54321] HORSE died");
    }

    @Test
    void messagesFromAnotherThreadAreLateEvenBeforeTheTick() {
        RemoteConsoleCommandSender wrapped = wrap();
        primary.set(false);

        wrapped.sendMessage(Component.text("Rollback failed"));

        assertThat(toRcon).isEmpty();
        assertThat(plain(toConsole)).containsExactly("[RCON 127.0.0.1:54321] Rollback failed");
    }

    @Test
    void stringMessagesAreTaggedToo() {
        RemoteConsoleCommandSender wrapped = wrap();
        nextTick.forEach(Runnable::run);

        wrapped.sendMessage("plain");

        verify(console).sendMessage("[RCON 127.0.0.1:54321] plain");
        verify(rcon, never()).sendMessage("plain");
    }

    @Test
    void schedulerFailureMakesEveryMessageLate() {
        RemoteConsoleCommandSender wrapped = RconReplies.wrap(rcon, () -> console, primary::get,
                task -> {
                    throw new IllegalStateException("plugin disabled");
                });

        wrapped.sendMessage(Component.text("x"));

        assertThat(plain(toConsole)).containsExactly("[RCON 127.0.0.1:54321] x");
    }

    @Test
    void nonMessageCallsAreForwardedAndUnwrapRestoresTheRealSender() {
        RemoteConsoleCommandSender wrapped = wrap();

        assertThat(wrapped.getName()).isEqualTo("Rcon");
        assertThat(wrapped.hasPermission("spyglass.search")).isTrue();
        assertThat(wrapped.getAddress()).isEqualTo(new InetSocketAddress("127.0.0.1", 54321));
        assertThat(RconReplies.unwrap(wrapped)).isSameAs(rcon);
        assertThat(RconReplies.isWrapped(wrapped)).isTrue();
        assertThat(RconReplies.unwrap(console)).isSameAs(console);
        assertThat(wrapped).isEqualTo(wrapped).isNotEqualTo(rcon);
    }

    @Test
    void senderMapperLeavesOtherSendersAlone() {
        CommandSender player = mock(org.bukkit.entity.Player.class);
        var mapper = RconReplies.senderMapper(mock(org.bukkit.plugin.Plugin.class));

        assertThat(mapper.map(player)).isSameAs(player);
        assertThat(mapper.map(console)).isSameAs(console);
        assertThat(mapper.reverse(player)).isSameAs(player);
    }

    @Test
    void connectionLabelStripsTheHostPrefix() {
        assertThat(RconReplies.connectionLabel(rcon)).isEqualTo("127.0.0.1:54321");
        when(rcon.getAddress()).thenReturn(null);
        assertThat(RconReplies.connectionLabel(rcon)).isEqualTo("Rcon");
    }

    private static List<String> plain(List<Component> components) {
        return components.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
    }
}
