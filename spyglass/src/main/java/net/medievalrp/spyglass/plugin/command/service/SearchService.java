package net.medievalrp.spyglass.plugin.command.service;

import net.medievalrp.spyglass.plugin.command.render.Feedback;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.IntFunction;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.medievalrp.spyglass.api.SpyglassApi;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.query.Flag;
import net.medievalrp.spyglass.api.query.QueryRequest;
import net.medievalrp.spyglass.api.query.QueryResult;
import net.medievalrp.spyglass.plugin.api.SpyglassApiImpl;
import net.medievalrp.spyglass.plugin.command.PageCache;
import net.medievalrp.spyglass.plugin.command.param.QueryStringParser;
import net.medievalrp.spyglass.plugin.command.render.ResultRenderer;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class SearchService {

    private final SpyglassApi api;
    private final QueryStringParser parser;
    private final ResultRenderer renderer;
    private final PageCache pageCache;
    private final ServiceSupport support;
    private final IpQueryResolver ipResolver;
    private final Logger logger;
    // Senders whose cached page came from the /sg ptool wand. Main thread only;
    // weak so a player who leaves is forgotten.
    private final Set<CommandSender> playerToolPages =
            Collections.newSetFromMap(new WeakHashMap<>());

    public SearchService(SpyglassApi api,
                         QueryStringParser parser,
                         ResultRenderer renderer,
                         PageCache pageCache,
                         ServiceSupport support,
                         IpQueryResolver ipResolver,
                         Logger logger) {
        this.api = api;
        this.parser = parser;
        this.renderer = renderer;
        this.pageCache = pageCache;
        this.support = support;
        this.ipResolver = ipResolver;
        this.logger = logger;
    }

    public void execute(CommandSender sender, String raw) {
        // Resolve any ip: addresses off-thread first (see IpQueryResolver); the
        // continuation runs the parse on the main thread with the result in hand.
        // No ip: -> the continuation runs inline, same as before.
        ipResolver.resolve(raw, resolved -> {
            QueryRequest request;
            try {
                request = parser.parse(sender, raw, 0, resolved);
            } catch (ParamParseException ex) {
                sender.sendMessage(Feedback.error(ex.getMessage()));
                return;
            }
            executeRequest(sender, request);
        });
    }

    public void executeRequest(CommandSender sender, QueryRequest request) {
        run(sender, request, false);
    }

    /** A /sg ptool lookup (#402): rows leave out what players should not see. */
    public void executePlayerRequest(CommandSender sender, QueryRequest request) {
        run(sender, request, true);
    }

    /**
     * Whether {@code /sg page} may show the sender's cached results.
     * {@code spyglass.ptool} alone only pages through player tool results, so
     * someone who lost staff access cannot reopen an earlier search (#402).
     */
    public boolean canPage(CommandSender sender) {
        return sender.hasPermission("spyglass.use") || playerToolPages.contains(sender);
    }

    private void run(CommandSender sender, QueryRequest request, boolean playerTool) {
        sender.sendMessage(Feedback.querying());
        searchQuery(request).whenComplete((result, error) -> {
            if (error != null) {
                logger.warning("Spyglass search failed: " + error);
                // Driver errors can name the database host, and /sg ptool puts
                // this path in front of regular players (#402).
                support.onMainThread(() -> sender.sendMessage(Feedback.error(
                        sender.hasPermission("spyglass.search")
                                ? "Query failed: " + error.getMessage()
                                : "Lookup failed. Please tell a staff member.")));
                return;
            }
            support.onMainThread(() -> handleResults(sender, request, result, playerTool));
        });
    }

    /**
     * Use the summary-projection fast path when the concrete plugin impl
     * is wired in; fall back to the full {@link SpyglassApi#query}
     * path when something has swapped the API (tests, future alternative
     * implementations). The renderer never reads the skipped fields, so
     * the summary path is always safe for the display-only flow.
     */
    private CompletionStage<QueryResult> searchQuery(QueryRequest request) {
        if (api instanceof SpyglassApiImpl impl) {
            return impl.querySummary(request);
        }
        return api.query(request);
    }

    private void handleResults(CommandSender sender, QueryRequest request, QueryResult result,
                               boolean playerTool) {
        // Remove first: after a relog the set would keep the old, equal Player.
        playerToolPages.remove(sender);
        if (playerTool) {
            playerToolPages.add(sender);
        }
        boolean grouping = request.grouping()
                && !request.flags().contains(Flag.NO_GROUP)
                && !result.aggregations().isEmpty();
        int count = grouping ? result.aggregations().size() : result.records().size();
        if (count == 0) {
            pageCache.storeEmpty(sender);
            sender.sendMessage(Feedback.error("No results."));
            return;
        }
        // Cache a lazy line source: the renderer runs only on page flip, so
        // show(sender, 1) renders at most PAGE_SIZE Components on the main
        // thread instead of the full result-set (1 000 × ~25 nodes each).
        // Keeping the underlying records/aggregations list closed-over is
        // cheap — the typed record graph is already allocated by the
        // Mongo decode.
        // Evaluated once at search time and captured: the page cache is
        // per-sender, so the viewer on every later page flip is the same
        // sender this bit was computed for (#48).
        boolean showIp = sender.hasPermission("spyglass.search.ip");
        // Originals a rollback has since reverted, so the renderer can strike
        // them through (#319). Captured with the line source, same as showIp.
        Set<UUID> rolledBack = result.rolledBackIds();
        IntFunction<Component> lines;
        if (grouping) {
            List<QueryResult.RecordAggregation> aggregations = result.aggregations();
            var flags = request.flags();
            lines = index -> {
                QueryResult.RecordAggregation aggregation = aggregations.get(index);
                return renderer.renderAggregation(aggregation, flags, showIp,
                        rolledBack.contains(aggregation.sample().id()));
            };
        } else {
            List<EventRecord> records = result.records();
            var flags = request.flags();
            lines = index -> {
                EventRecord record = records.get(index);
                if (playerTool) {
                    return renderer.renderForPlayerTool(record, rolledBack.contains(record.id()));
                }
                return renderer.renderSingle(record, flags, showIp,
                        rolledBack.contains(record.id()));
            };
        }
        pageCache.store(sender, count, lines);
        pageCache.show(sender, 1);
    }
}
