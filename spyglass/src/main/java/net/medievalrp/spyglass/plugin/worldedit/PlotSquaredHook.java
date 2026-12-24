package net.medievalrp.spyglass.plugin.worldedit;

import com.plotsquared.core.PlotSquared;
import com.plotsquared.core.queue.GlobalBlockQueue;
import com.plotsquared.core.queue.QueueCoordinator;
import com.plotsquared.core.queue.QueueProvider;
import com.sk89q.worldedit.world.World;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.ApiStatus;

/**
 * Logs the blocks PlotSquared writes through its own block queue (#375): the
 * roads it resets when a merged plot is cleared or unlinked, walls and borders,
 * and, on servers without FAWE, the plot clear itself. The queue writes straight
 * to the world and never opens an edit session, so {@link WorldEditSubscriber}
 * cannot see it.
 *
 * <p>Every new queue is handed a {@link LoggedWorld} in place of the real one.
 * Only loaded when PlotSquared is installed.
 */
@ApiStatus.Internal
final class PlotSquaredHook {

    private final GlobalBlockQueue queues;
    private final QueueProvider original;
    private final QueueProvider logged;

    private PlotSquaredHook(GlobalBlockQueue queues, UnaryOperator<World> wrapper) {
        this.queues = queues;
        this.original = queues.getProvider();
        QueueProvider delegate = this.original;
        this.logged = new QueueProvider() {
            @Override
            public QueueCoordinator getNewQueue(World world) {
                return delegate.getNewQueue(wrapper.apply(world));
            }
        };
    }

    static PlotSquaredHook install(UnaryOperator<World> wrapper) {
        PlotSquaredHook hook = new PlotSquaredHook(PlotSquared.platform().globalBlockQueue(), wrapper);
        hook.queues.setQueueProvider(hook.logged);
        return hook;
    }

    void uninstall() {
        // Leave a provider someone else set after us alone.
        if (queues.getProvider() == logged) {
            queues.setQueueProvider(original);
        }
    }
}
