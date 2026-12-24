package net.medievalrp.spyglass.plugin.worldedit;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.function.operation.Operation;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.logging.Logger;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.plugin.util.FallingBlockCascade;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Subscribes to WorldEdit's EditSessionEvent and wraps the extent chain with a
 * logger. Every setBlock on the wrapped extent yields a break + place record
 * tagged with Origin.worldEdit(). Because the hook is at the edit-session /
 * setBlock level rather than on command names, every block-mutating operation
 * is captured the same way — set, replace, walls, overlay, paste, schematic
 * paste, brushes, generation, move/stack and undo/redo (each a fresh edit
 * session) alike.
 *
 * <p><b>Actor attribution.</b> Edits are tagged with the source resolved by
 * {@link WorldEditActors#resolveSource} — the player when one is driving the
 * edit, otherwise the console (covering RCON, command blocks and plugin-API
 * edits). Non-player edits are logged too so they stay audited and rollbackable.
 *
 * <p><b>Off-main design.</b> Vanilla WorldEdit runs the whole edit on the main
 * thread, so the one thing we cannot move is reading the <em>before</em> block —
 * we have to read it on the thread that is about to overwrite it. Everything
 * else does: {@link LoggingExtent#setBlock} captures only WorldEdit's own
 * immutable block objects ({@code getFullBlock} for the before, the {@code block}
 * parameter for the after — no second world read) into a per-session buffer, and
 * the heavy work (block-data string building, {@link BlockSnapshot} allocation,
 * record construction, {@code recorder.recordAll}) runs off-main when the edit
 * flushes ({@link LoggingExtent#commitBefore}) or when the buffer fills. This is
 * the same shape as the FAWE path ({@link FaweBatchLogger}), which already builds
 * records off the main thread from WorldEdit's chunk data.
 *
 * <p>Tile entities (containers, signs, banners, …) are the exception: their live
 * inventory/text is only safe to read on the main thread, so those — detected by
 * a non-null block-entity NBT — are captured in full via {@link
 * BlockSnapshots#capture} inline. They are rare in a bulk edit's block volume.
 *
 * <p>FastAsyncWorldEdit's fast-placement mode bypasses the extent chain and is
 * wired separately ({@link FaweHook}). PlotSquared's own block queue has no edit
 * session at all and is wired by {@link PlotSquaredHook}.
 */
@ApiStatus.Internal
public final class WorldEditSubscriber {

    // Caps WorldEdit record-builds in flight; excess builds run inline on the
    // editing thread as backpressure, so the records alive in the (otherwise
    // unbounded) build stage stay bounded for an op of any size (#121). With the
    // queue cap + spill this bounds Spyglass's own footprint; it does not bound
    // Minecraft's per-block cost. (maxInFlight + 1) x DRAIN_THRESHOLD records is
    // the in-flight bound — a few hundred MB.
    private static final int MAX_INFLIGHT_BUILDS = 4;

    private final Recorder recorder;
    private final RecordingSupport support;
    private final BoundedAsyncDispatcher buildDispatcher;
    private final Plugin plugin;
    private final Logger logger;
    // False skips PlotSquared's clears, deletes and road resets (#375).
    private final boolean logPlotSquared;
    // A PlotSquaredHook. Typed Object so this class loads without PlotSquared.
    @Nullable
    private Object plotSquaredHook;
    private boolean plotSquaredFailureLogged;

    public WorldEditSubscriber(Recorder recorder, RecordingSupport support,
                               Executor asyncExecutor, Plugin plugin, Logger logger,
                               boolean logPlotSquared) {
        this.recorder = recorder;
        this.support = support;
        this.buildDispatcher = new BoundedAsyncDispatcher(asyncExecutor, MAX_INFLIGHT_BUILDS);
        this.plugin = plugin;
        this.logger = logger;
        this.logPlotSquared = logPlotSquared;
    }

    public void register() {
        WorldEdit.getInstance().getEventBus().register(this);
        logger.info("Spyglass: WorldEdit logging subscriber registered.");
        if (Bukkit.getPluginManager().getPlugin("PlotSquared") == null) {
            return;
        }
        if (!logPlotSquared) {
            logger.info("Spyglass: PlotSquared logging disabled (worldedit.plotsquared = false);"
                    + " plot clears, deletes and road resets are not recorded.");
            return;
        }
        try {
            plotSquaredHook = PlotSquaredHook.install(this::loggedWorld);
        } catch (Throwable thrown) {
            logger.warning("Spyglass: PlotSquared hook failed; its road and wall changes"
                    + " will not be recorded: " + thrown);
        }
    }

    public void unregister() {
        if (plotSquaredHook instanceof PlotSquaredHook hook) {
            hook.uninstall();
            plotSquaredHook = null;
        }
        WorldEdit.getInstance().getEventBus().unregister(this);
    }

    @Subscribe
    public void onEditSession(EditSessionEvent event) {
        if (event.getStage() != EditSession.Stage.BEFORE_CHANGE) {
            return;
        }
        World world = BukkitAdapter.adapt(event.getWorld());
        if (world == null) {
            return;
        }
        // Attribute the edit to its actor — a player when one is driving it,
        // otherwise the console (covers RCON, command blocks and plugin-API
        // edits). Non-player edits used to be dropped here (#105).
        Actor actor = event.getActor();
        if (!logPlotSquared && actor == null && PlotSquaredCaller.opensThisSession()) {
            return;
        }
        Source source = WorldEditActors.resolveSource(actor);
        // The live Bukkit player, when there is one, drives the main-thread
        // falling-block cascade; it stays null for non-player edits.
        Player bukkitPlayer = (actor != null && actor.isPlayer())
                ? Bukkit.getPlayer(actor.getUniqueId()) : null;
        if (isFawePresent()) {
            try {
                if (FaweHook.tryInstall(recorder, support, event, source, world)) {
                    return;
                }
            } catch (Throwable thrown) {
                logger.warning("Spyglass: FAWE hook failed: " + thrown);
            }
        }
        event.setExtent(new LoggingExtent(event.getExtent(), bukkitPlayer, source, world));
    }

    /** The world a PlotSquared block queue writes to, with logging. Attributed to
     *  the console, like PlotSquared's edit sessions: neither names a player. */
    private com.sk89q.worldedit.world.World loggedWorld(com.sk89q.worldedit.world.World weWorld) {
        World world = Bukkit.getWorld(weWorld.getName());
        if (world == null) {
            return weWorld;
        }
        return LoggedWorld.wrap(weWorld,
                writer -> new LoggingExtent(writer, null, Source.console(), world),
                Bukkit::isPrimaryThread,
                thrown -> {
                    if (!plotSquaredFailureLogged) {
                        plotSquaredFailureLogged = true;
                        logger.warning("Spyglass: could not record a PlotSquared block change: " + thrown);
                    }
                });
    }

    private boolean isFawePresent() {
        return Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") != null;
    }

    /** One buffered cell: the immutable inputs a record needs, captured on the
     *  main thread and converted into records off it. For each side exactly one
     *  of the {@code rich*} snapshot (tile entity, captured in full on main) or
     *  the {@code *We} block (plain block, converted off-main) is non-null. */
    private record Pending(int x, int y, int z, Instant occurred,
                           BlockSnapshot richBefore, BaseBlock beforeWe,
                           BlockSnapshot richAfter, BaseBlock afterWe) {
    }

    private final class LoggingExtent extends AbstractDelegateExtent {

        /** Hand the buffer off-main once it reaches this many cells, so a
         *  multi-million-block edit neither holds every cell in memory nor
         *  waits for the whole op to finish before any record is built. */
        private static final int DRAIN_THRESHOLD = 50_000;

        // Nullable: the live player driving the edit, present only for player
        // edits. Drives the main-thread falling-block cascade, which is keyed to
        // a player; non-player (console/plugin) edits log their direct block
        // changes but skip the predictive gravity cascade.
        @Nullable
        private final Player player;
        // Attribution for every record this extent emits — player or console.
        private final Source source;
        private final World world;
        private final UUID worldId;
        private final String worldName;

        // Per-EditSession dedup for the falling-block cascade emit. Without
        // this, if WE breaks every cell of an N-tall sand column in the same
        // op, each break re-walks the column above and re-logs every
        // still-standing sand cell — O(N²) audit events for a single //set 0
        // over a sand silo.
        private final Set<Long> cascadedAbove = new HashSet<>();
        // Neighbours WorldEdit's own side effects may change without a
        // setBlock of their own (#401); resolved into records below.
        private final SideEffectWatch sideEffects;
        private List<Pending> buffer = new ArrayList<>();
        // A next-tick drain is queued. Coalesces a whole edit's worth of
        // setBlock calls (vanilla WE runs them synchronously within the tick)
        // into a single off-main build, without depending on WorldEdit calling
        // commit() on this particular extent.
        private boolean drainScheduled = false;

        LoggingExtent(Extent extent, @Nullable Player player, Source source, World world) {
            super(extent);
            this.player = player;
            this.source = source;
            this.world = world;
            this.worldId = world.getUID();
            this.worldName = world.getName();
            this.sideEffects = new SideEffectWatch(world);
        }

        @Override
        public <B extends BlockStateHolder<B>> boolean setBlock(BlockVector3 position, B block)
                throws com.sk89q.worldedit.WorldEditException {
            int x = position.x();
            int y = position.y();
            int z = position.z();
            Instant occurred = support.now();

            // A neighbour remembered by an earlier write that a side effect
            // already changed: its captured state is the real before (#401).
            SideEffectWatch.Change sideChange = sideEffects.claim(x, y, z);
            if (sideChange != null) {
                buffer.add(pendingOf(sideChange));
            }

            // The before-state: WorldEdit's own immutable read, NBT included.
            // Cheaper than a Bukkit getState() and — being immutable — safe to
            // convert into a snapshot off the main thread.
            BaseBlock weBefore = super.getFullBlock(position);
            boolean beforeTile = isTileEntity(weBefore);
            // Tile entities carry inventory / sign text / banner patterns that
            // are only safe to read on the main thread; capture them in full now.
            // The before is what a rollback restores, so it must stay faithful.
            BlockSnapshot richBefore = beforeTile
                    ? BlockSnapshots.capture(world.getBlockAt(x, y, z).getState()) : null;
            // The after-state is exactly what we are setting — for plain blocks
            // no second world read is needed (the block parameter is the after).
            BaseBlock weAfter = block.toBaseBlock();
            boolean afterTile = isTileEntity(weAfter);
            // A material change can knock out attached blocks and pair
            // halves through WorldEdit's neighbour side effects, which run
            // below this extent. Remember them while they are intact (#401).
            if (weBefore.getBlockType() != weAfter.getBlockType()) {
                sideEffects.watchAround(x, y, z, occurred);
            }

            var sulfurDependents = player != null && weAfter.getBlockType().getMaterial().isAir()
                    && !weBefore.getBlockType().getMaterial().isAir()
                    ? FallingBlockCascade.captureSulfurDependents(world, x, y, z) : java.util.Map.<net.medievalrp.spyglass.api.util.BlockLocation, BlockSnapshot>of();
            boolean sulfurAlreadyRecorded = weBefore.getBlockType().id().equals("minecraft:sulfur_spike")
                    && weAfter.getBlockType().getMaterial().isAir()
                    && cascadedAbove.contains(FallingBlockCascade.packCell(x, y, z));
            boolean result = super.setBlock(position, block);

            // Only a placed tile entity needs a post-write read — to keep the
            // after faithful for /sg restore (redo). Plain blocks (the bulk of
            // any edit) never hit this; their after is built off-main from the
            // parameter.
            BlockSnapshot richAfter = afterTile
                    ? BlockSnapshots.capture(world.getBlockAt(x, y, z).getState()) : null;

            if (!sulfurAlreadyRecorded) buffer.add(new Pending(x, y, z, occurred,
                    richBefore, beforeTile ? null : weBefore,
                    richAfter, afterTile ? null : weAfter));
            if (buffer.size() >= DRAIN_THRESHOLD) {
                drain();
            } else {
                scheduleDrain();
            }

            // Falling-block cascade stays on the main thread: it walks the live
            // column above a break-to-air, which is rare relative to the bulk
            // per-block path and inherently a main-thread world read. It is
            // keyed to a player (landing attribution), so it runs only for
            // player edits; non-player edits still log the direct break below.
            boolean beforeAir = !beforeTile && weBefore.getBlockType().getMaterial().isAir();
            boolean afterAir = !afterTile && weAfter.getBlockType().getMaterial().isAir();
            if (player != null && !beforeAir && afterAir) {
                FallingBlockCascade.emitCascadeAbove(recorder, support, player, world,
                        x, y, z, cascadedAbove);
                if (result) FallingBlockCascade.emitSulfurDependents(recorder, support, player, sulfurDependents, cascadedAbove);
            }
            return result;
        }

        @Override
        protected Operation commitBefore() {
            // Belt-and-suspenders: drain if WorldEdit happens to commit this
            // extent. The scheduled next-tick drain is the primary trigger,
            // since not every WE version routes commit() through here.
            drain();
            return super.commitBefore();
        }

        /** Queue a one-tick-later drain (idempotent within a tick). Runs on the
         *  main thread, so all of this edit's buffered cells are present before
         *  it fires. */
        private void scheduleDrain() {
            if (drainScheduled) {
                return;
            }
            drainScheduled = true;
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    drainScheduled = false;
                    resolveSideEffects();
                    drain();
                });
            } catch (IllegalPluginAccessException disabling) {
                // Plugin disabling — scheduler refuses new tasks. Drain now.
                drainScheduled = false;
                resolveSideEffects();
                drain();
            }
        }

        /** The edit is over (next tick): log every remembered neighbour a
         *  side effect changed (#401). Main thread. */
        private void resolveSideEffects() {
            for (SideEffectWatch.Change change : sideEffects.resolve()) {
                buffer.add(pendingOf(change));
            }
        }

        /** A side-effect change as a buffered cell: both sides are already
         *  Bukkit captures, finished here (rare, a handful per edit). */
        private Pending pendingOf(SideEffectWatch.Change change) {
            BlockSnapshot before = BlockSnapshots.finishCapture(change.before());
            BlockData now = change.after();
            BlockSnapshot after = net.medievalrp.spyglass.plugin.util.PendingBlockChecks.isAir(now.getMaterial())
                    ? BlockSnapshots.air()
                    : BlockSnapshots.finishCapture(BlockSnapshots.plainCapture(now.getMaterial(), now));
            return new Pending(change.x(), change.y(), change.z(), change.occurred(),
                    before, null, after, null);
        }

        /** Hand the current buffer to the build dispatcher and start a fresh
         *  one. The dispatcher builds off-thread while in-flight builds are
         *  under the cap, and inline on this (editing) thread once they hit it —
         *  bounding the records alive in the build stage, and never dropping a
         *  batch (inline also covers executor shutdown). */
        private void drain() {
            if (buffer.isEmpty()) {
                return;
            }
            List<Pending> batch = buffer;
            buffer = new ArrayList<>();
            buildDispatcher.dispatch(() -> build(batch));
        }

        /** Off-main: convert WorldEdit's captured block data into break / place
         *  records and queue them. Touches only immutable inputs plus
         *  thread-safe helpers ({@code BukkitAdapter.adapt}, {@code support.*},
         *  {@code recorder.recordAll}). */
        private void build(List<Pending> batch) {
            try {
                Origin origin = Origin.worldEdit();
                Source source = this.source;
                String serverName = support.serverName();
                List<EventRecord> out = new ArrayList<>(batch.size() * 2);
                // One immutable snapshot per distinct state, not per cell (#375).
                java.util.Map<Object, BlockSnapshot> shared = new java.util.HashMap<>();
                for (Pending p : batch) {
                    BlockSnapshot before = p.richBefore() != null ? p.richBefore() : snapshot(p.beforeWe(), shared);
                    BlockSnapshot after = p.richAfter() != null ? p.richAfter() : snapshot(p.afterWe(), shared);
                    BlockLocation location = new BlockLocation(worldId, worldName, p.x(), p.y(), p.z());
                    WorldEditRecords.appendCell(out, support, origin, source, serverName,
                            location, p.occurred(), before, after);
                }
                if (!out.isEmpty()) {
                    recorder.recordAll(out);
                }
            } catch (RuntimeException ex) {
                // Never let an off-main build die silently — a swallowed
                // exception here would drop a whole edit's audit trail.
                logger.warning("Spyglass: WorldEdit off-main record build failed ("
                        + batch.size() + " cells): " + ex);
            }
        }

        /** A block WorldEdit reports as carrying block-entity NBT (or whose
         *  material is a container) — chest, sign, banner, jukebox, decorated
         *  pot, … — whose extra data BlockSnapshots.capture only reads safely on
         *  the main thread. */
        private static boolean isTileEntity(BaseBlock block) {
            return block.getNbtReference() != null
                    || block.getBlockType().getMaterial().hasContainer();
        }

        /** WorldEdit block -> Spyglass snapshot (material + block-data string).
         *  No inventory / sign data: tile entities take the {@code rich*}
         *  path instead. Pure data conversion, safe off the main thread. */
        private BlockSnapshot snapshot(BaseBlock we, java.util.Map<Object, BlockSnapshot> shared) {
            if (we == null || we.getBlockType().getMaterial().isAir()) {
                return BlockSnapshots.air();
            }
            var state = we.toImmutableState();
            return shared.computeIfAbsent(state, ignored -> {
                BlockData data = BukkitAdapter.adapt(state);
                return BlockSnapshots.of(data.getMaterial(), data.getAsString());
            });
        }
    }
}
