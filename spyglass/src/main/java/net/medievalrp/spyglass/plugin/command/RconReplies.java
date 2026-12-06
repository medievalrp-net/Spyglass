package net.medievalrp.spyglass.plugin.command;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.SocketAddress;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.plugin.Plugin;
import org.incendo.cloud.SenderMapper;
import org.jetbrains.annotations.ApiStatus;

/**
 * Delivers late replies to RCON callers through the server console (#385).
 *
 * <p>An RCON connection only receives what is sent to it while the command
 * is being dispatched: Paper gives every connection its own
 * {@code RconConsoleSource} whose buffer is returned as the reply when the
 * command returns and cleared before the next one. Searches, rollbacks,
 * undo, imports and the like finish on a later tick, so everything they
 * sent to the RCON sender used to vanish - it reached neither the caller
 * nor the server log.
 *
 * <p>The command manager maps every {@link RemoteConsoleCommandSender} to a
 * thin proxy of it. While the dispatch is still running (main thread, same
 * dispatch) messages go to the RCON connection as before, so a synchronous
 * reply such as {@code Querying records...} or a parse error stays in the
 * RCON response. Once the dispatch has returned - detected by a task
 * scheduled for the next tick when the proxy is made - and for anything
 * sent off the main thread, messages go to the server console instead,
 * prefixed with the connection's address so concurrent callers can be told
 * apart in {@code logs/latest.log}. Everything else (name, permissions,
 * {@link RemoteConsoleCommandSender#getAddress()}) is forwarded to the real
 * sender, and the reverse mapping hands Bukkit the real sender back.
 */
@ApiStatus.Internal
public final class RconReplies {

    /** Audience methods that carry chat text and get rerouted when late. */
    private static final Set<String> MESSAGE_METHODS =
            Set.of("sendMessage", "sendRichMessage", "sendPlainMessage");

    private RconReplies() {
    }

    /** Cloud sender mapper: RCON senders in, the real sender back out. */
    public static SenderMapper<CommandSender, CommandSender> senderMapper(Plugin plugin) {
        return SenderMapper.create(
                sender -> sender instanceof RemoteConsoleCommandSender rcon && !isWrapped(rcon)
                        ? wrap(rcon, Bukkit::getConsoleSender, Bukkit::isPrimaryThread,
                                task -> Bukkit.getScheduler().runTask(plugin, task))
                        : sender,
                RconReplies::unwrap);
    }

    /**
     * Wrap {@code target}. {@code nextTick} must run its task after the
     * current dispatch has returned (the Bukkit scheduler's next tick);
     * if it throws (plugin disabled) the proxy treats every message as late.
     */
    static RemoteConsoleCommandSender wrap(RemoteConsoleCommandSender target,
                                           Supplier<? extends CommandSender> console,
                                           BooleanSupplier primaryThread,
                                           Consumer<Runnable> nextTick) {
        Handler handler = new Handler(target, console, primaryThread);
        try {
            nextTick.accept(handler::endDispatch);
        } catch (RuntimeException ex) {
            handler.endDispatch();
        }
        return (RemoteConsoleCommandSender) Proxy.newProxyInstance(
                RconReplies.class.getClassLoader(),
                new Class<?>[] {RemoteConsoleCommandSender.class},
                handler);
    }

    /** The real sender behind a wrapped RCON sender; anything else unchanged. */
    public static CommandSender unwrap(CommandSender sender) {
        if (sender != null && Proxy.isProxyClass(sender.getClass())
                && Proxy.getInvocationHandler(sender) instanceof Handler handler) {
            return handler.target;
        }
        return sender;
    }

    static boolean isWrapped(CommandSender sender) {
        return unwrap(sender) != sender;
    }

    /**
     * Stable per-connection label, e.g. {@code 127.0.0.1:54321}; the bare
     * sender name when Paper reports no address.
     */
    public static String connectionLabel(RemoteConsoleCommandSender sender) {
        SocketAddress address = sender.getAddress();
        if (address == null) {
            return sender.getName();
        }
        String text = address.toString();
        int slash = text.indexOf('/');
        return slash >= 0 ? text.substring(slash + 1) : text;
    }

    private static final class Handler implements InvocationHandler {

        private final RemoteConsoleCommandSender target;
        private final Supplier<? extends CommandSender> console;
        private final BooleanSupplier primaryThread;
        private final AtomicBoolean dispatchEnded = new AtomicBoolean();

        Handler(RemoteConsoleCommandSender target, Supplier<? extends CommandSender> console,
                BooleanSupplier primaryThread) {
            this.target = target;
            this.console = console;
            this.primaryThread = primaryThread;
        }

        void endDispatch() {
            dispatchEnded.set(true);
        }

        private boolean late() {
            return dispatchEnded.get() || !primaryThread.getAsBoolean();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "RconReply[" + target + "]";
                    default -> call(target, method, args);
                };
            }
            if (MESSAGE_METHODS.contains(method.getName()) && late()) {
                CommandSender out = console.get();
                if (out != null) {
                    return call(out, method, tagged(args));
                }
            }
            return call(target, method, args);
        }

        // Prefix the one-argument shapes the services use so each late line
        // names the RCON connection it answers; other overloads pass as-is.
        private Object[] tagged(Object[] args) {
            if (args == null || args.length != 1) {
                return args;
            }
            String label = "[RCON " + connectionLabel(target) + "] ";
            Object only = args[0];
            if (only instanceof String text) {
                return new Object[] {label + text};
            }
            if (only instanceof ComponentLike like) {
                return new Object[] {Component.text(label, NamedTextColor.DARK_GRAY)
                        .append(like.asComponent())};
            }
            return args;
        }

        private static Object call(Object receiver, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(receiver, args);
            } catch (InvocationTargetException ex) {
                throw ex.getCause();
            }
        }
    }
}
