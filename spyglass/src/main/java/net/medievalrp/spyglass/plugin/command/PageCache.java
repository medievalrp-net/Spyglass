package net.medievalrp.spyglass.plugin.command;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.medievalrp.spyglass.plugin.command.render.ResultRenderer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * Per-sender paged result cache.
 *
 * <p>Historically {@code store} took a pre-rendered {@code List<Component>},
 * which meant the search hot path materialized every line's Component tree
 * (hover, click, sub-components — ~25 nodes each) before handing results
 * back. On a 1 000-result search that was ~25k Component allocations on
 * the Bukkit main thread before the first 10-line page appeared, and the
 * cached list then held ~4 MB for 15 minutes. v1's architecture caches
 * raw records and renders on page flip; this class now does the same:
 * {@link #store} takes a count and an index -> Component renderer, and
 * {@link #show} only renders the visible window.
 *
 * <p>Keys (#385): a player by UUID; the server console by one fixed key; an
 * RCON caller by its connection ({@code ip:port}), because Paper gives every
 * RCON connection its own sender. Two RCON clients therefore never see each
 * other's results, but a client that opens a new connection per command
 * (one-shot RCON tools) cannot page through an earlier connection's results.
 */
@ApiStatus.Internal
public final class PageCache implements Listener {

    private static final int PAGE_SIZE = 10;
    private static final UUID CONSOLE_ID = new UUID(0L, 0L);
    private static final long TTL_MILLIS = TimeUnit.MINUTES.toMillis(15);

    private final ConcurrentHashMap<UUID, CachedPage> pages = new ConcurrentHashMap<>();

    /**
     * Cache a paged result as a lazy line source. {@code renderer} is
     * invoked per line as the user pages through; the caller must retain
     * anything the renderer closes over (records, flags, render config).
     */
    public void store(CommandSender sender, int count, IntFunction<Component> renderer) {
        pages.put(idOf(sender), new CachedPage(count, renderer, System.currentTimeMillis()));
    }

    /**
     * Back-compat helper: cache an already-rendered component list. Kept
     * for callers that do tiny eager renders where laziness buys nothing.
     * The search path no longer uses this — see {@link SearchService}.
     */
    public void store(CommandSender sender, List<Component> lines) {
        List<Component> copy = List.copyOf(lines);
        store(sender, copy.size(), copy::get);
    }

    /**
     * Render the requested page to {@code sender}. Returns {@code true} if
     * a cached result set was rendered; {@code false} if nothing was cached
     * (or the entry had expired), in which case a warn message is sent
     * instead. Callers that don't care about the distinction can ignore
     * the return value.
     */
    public boolean show(CommandSender sender, int page) {
        UUID id = idOf(sender);
        CachedPage cached = pages.get(id);
        if (cached != null && cached.count() == 0
                && System.currentTimeMillis() - cached.storedAt() <= TTL_MILLIS) {
            // The last search ran and matched nothing (#388): say so instead
            // of implying no search was run.
            sender.sendMessage(net.medievalrp.spyglass.plugin.command.render.Feedback.warn(
                    "Your last search returned no results."));
            return false;
        }
        if (cached == null || cached.count() <= 0
                || System.currentTimeMillis() - cached.storedAt() > TTL_MILLIS) {
            if (cached != null) {
                pages.remove(id);
            }
            sender.sendMessage(net.medievalrp.spyglass.plugin.command.render.Feedback.warn(
                    "No active search results."));
            return false;
        }
        int count = cached.count();
        int total = (int) Math.ceil(count / (double) PAGE_SIZE);
        int pageClamped = Math.max(1, Math.min(page, total));
        int start = (pageClamped - 1) * PAGE_SIZE;
        int end = Math.min(start + PAGE_SIZE, count);

        Audience audience = sender;
        audience.sendMessage(ResultRenderer.pageHeader(pageClamped, total, count));
        IntFunction<Component> renderer = cached.renderer();
        for (int index = start; index < end; index++) {
            audience.sendMessage(renderer.apply(index));
        }
        return true;
    }

    /** Remember that the sender's last search matched nothing (#388). */
    public void storeEmpty(CommandSender sender) {
        store(sender, 0, index -> Component.empty());
    }

    public void clear(CommandSender sender) {
        pages.remove(idOf(sender));
    }

    public int pageSize() {
        return PAGE_SIZE;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pages.remove(event.getPlayer().getUniqueId());
    }

    static UUID idOf(CommandSender sender) {
        if (sender instanceof Player player) {
            return player.getUniqueId();
        }
        if (sender instanceof ConsoleCommandSender) {
            return CONSOLE_ID;
        }
        if (sender instanceof RemoteConsoleCommandSender rcon) {
            return UUID.nameUUIDFromBytes(("rcon:" + RconReplies.connectionLabel(rcon))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return UUID.nameUUIDFromBytes(sender.getName().getBytes());
    }

    private record CachedPage(int count, IntFunction<Component> renderer, long storedAt) {
    }
}
