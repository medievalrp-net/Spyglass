package net.medievalrp.spyglass.plugin.listener.environment;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.CustomRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockCaptureCache;
import net.medievalrp.spyglass.plugin.util.BlockDependents;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import net.medievalrp.spyglass.plugin.util.MultiBlockPartners;
import net.medievalrp.spyglass.plugin.util.PendingBlockChecks;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * Logs blocks moved or destroyed by pistons (#384) as {@code piston}: a
 * {@link BlockPlaceRecord} per cell whose block a piston changed, before and
 * after, so a wall pushed apart or redstone popped off rolls back.
 *
 * <p><b>Coalescing.</b> Logging every stroke would flood the store: a piston
 * clock fires several times a second forever. Instead, every cell a piston
 * touches (the blocks it moves, the cells they move into, the blocks it
 * destroys, and what was attached to them) is remembered in memory with its
 * state before the first move. Once a cell has been quiet (no piston touched
 * it) for the configured {@code quiet} time, it is compared with the live
 * world and a record is written only if the material differs. A clock moving
 * the same blocks back and forth keeps its cells busy and, when it stops,
 * usually nets to nothing. Piston heads and moving-piston blocks count as air,
 * so an extended piston leaves no record of its own head. State-only
 * differences (a lamp lit, an observer powered) are not piston changes and
 * are ignored.
 *
 * <p><b>Per-chunk cap.</b> Flying machines and slow clocks make real net
 * changes continuously. At most {@code chunk-cap} piston records are written
 * per chunk per minute; past that, logging stops in that chunk for the rest of
 * the minute (new moves there are not even tracked) and one
 * {@code piston-flood} marker record is written at the cell that hit the cap.
 *
 * <p><b>Limits.</b> The pending state lives only in memory: it is flushed
 * when the plugin disables ({@link #flushAll()}), but a crash loses the
 * moves of the last {@code quiet} seconds. Records appear {@code quiet}
 * seconds after the move, so a rollback run straight after a piston grief
 * can miss them. A block that a player or another mechanism changes inside
 * the window is credited to the piston as well. Attribution is always the
 * environment cause {@code piston}: a piston keeps no record of who powered
 * it.
 *
 * <p><b>Threading.</b> The piston events may arrive on per-world threads
 * (Paper forks with parallel world ticking), so the pending maps are guarded
 * by a lock. Quiet cells are evaluated at tick end on the main thread, once a
 * second, when no world is ticking.
 */
@ApiStatus.Internal
public final class PistonListener implements RecordingListener {

    /** Upper bound on cells tracked at once; past it new moves are not tracked. */
    static final int MAX_PENDING_CELLS = 50_000;
    private static final long WINDOW_MS = 60_000L;
    private static final int CHECK_EVERY_TICKS = 20;

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Executor serializer;
    private final Set<String> enabledEvents;
    private final Supplier<SpyglassConfig.Pistons> settings;
    private final LongSupplier clock;

    private final Object lock = new Object();
    private final Map<BlockLocation, Cell> cells = new LinkedHashMap<>();
    private final Map<ChunkKey, Window> windows = new HashMap<>();
    private int ticks;

    public PistonListener(Recorder recorder, RecordingSupport support, Executor serializer,
            Set<String> enabledEvents, Supplier<SpyglassConfig.Pistons> settings) {
        this(recorder, support, serializer, enabledEvents, settings, System::currentTimeMillis);
    }

    PistonListener(Recorder recorder, RecordingSupport support, Executor serializer,
            Set<String> enabledEvents, Supplier<SpyglassConfig.Pistons> settings, LongSupplier clock) {
        this.recorder = recorder;
        this.support = support;
        this.serializer = serializer;
        this.enabledEvents = enabledEvents;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public Set<String> events() {
        return Set.of("piston", "piston-flood");
    }

    private static final class Cell {
        final Block block;
        final BlockSnapshots.RawCapture before;
        long firstTouched;
        long lastTouched;

        Cell(Block block, BlockSnapshots.RawCapture before, long now) {
            this.block = block;
            this.before = before;
            this.firstTouched = now;
            this.lastTouched = now;
        }
    }

    record ChunkKey(UUID worldId, int chunkX, int chunkZ) {
        static ChunkKey of(BlockLocation location) {
            return new ChunkKey(location.worldId(), location.x() >> 4, location.z() >> 4);
        }
    }

    private static final class Window {
        final long start;
        int records;
        boolean flooded;

        Window(long start) {
            this.start = start;
        }
    }

    // ── events ─────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent event) {
        onMove(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent event) {
        onMove(event.getBlocks(), event.getDirection());
    }

    /**
     * {@code blocks} are the blocks the piston moves followed by the blocks it
     * destroys, all still in place (the event fires before the move);
     * {@code direction} is the way they travel (towards the piston on a
     * sticky retract). A moved block vacates its cell and fills the next one;
     * a destroyed block (move reaction BREAK) only vacates its own.
     */
    void onMove(List<Block> blocks, BlockFace direction) {
        if (blocks.isEmpty() || !enabledEvents.contains("piston")) {
            return;
        }
        long now = clock.getAsLong();
        List<Block> touched = new ArrayList<>(blocks.size() * 2);
        for (Block block : blocks) {
            touched.add(block);
            if (block.getPistonMoveReaction() == PistonMoveReaction.BREAK) {
                Block partner = MultiBlockPartners.partnerOf(block);
                if (partner != null) {
                    touched.add(partner);
                }
            } else {
                touched.add(block.getRelative(direction));
            }
            touched.addAll(BlockDependents.collectDependents(block));
        }
        synchronized (lock) {
            for (Block block : touched) {
                touch(block, now);
            }
        }
    }

    /** Holding the lock: start tracking {@code block}, or mark it busy again. */
    private void touch(Block block, long now) {
        BlockLocation location = BlockLocations.fromBlock(block);
        Cell cell = cells.get(location);
        if (cell != null) {
            cell.lastTouched = now;
            return;
        }
        Window window = windows.get(ChunkKey.of(location));
        if (window != null && window.flooded && now - window.start < WINDOW_MS) {
            return; // capped: logging stopped in this chunk for this minute
        }
        if (cells.size() >= MAX_PENDING_CELLS) {
            return;
        }
        cells.put(location, new Cell(block, BlockCaptureCache.captureRawCached(block), now));
    }

    /** MAIN THREAD, tick end: once a second, settle the cells that went quiet. */
    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        if (++ticks % CHECK_EVERY_TICKS != 0) {
            return;
        }
        flush(false);
    }

    /** Settle every pending cell now, quiet or not. Main thread; plugin disable. */
    public void flushAll() {
        flush(true);
    }

    int pendingCells() {
        synchronized (lock) {
            return cells.size();
        }
    }

    void flush(boolean all) {
        long now = clock.getAsLong();
        SpyglassConfig.Pistons config = settings.get();
        long quietMs = config.quiet().seconds() * 1000L;
        List<Map.Entry<BlockLocation, Cell>> due = new ArrayList<>();
        synchronized (lock) {
            Iterator<Map.Entry<BlockLocation, Cell>> it = cells.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<BlockLocation, Cell> entry = it.next();
                if (all || now - entry.getValue().lastTouched >= quietMs) {
                    due.add(entry);
                    it.remove();
                }
            }
            windows.values().removeIf(window -> now - window.start >= WINDOW_MS);
        }
        for (Map.Entry<BlockLocation, Cell> entry : due) {
            settle(entry.getKey(), entry.getValue(), now, config.chunkCap());
        }
    }

    private void settle(BlockLocation location, Cell cell, long now, int chunkCap) {
        if (!cell.block.getWorld().isChunkLoaded(location.x() >> 4, location.z() >> 4)) {
            return; // never load a chunk to settle a cell; the move goes unrecorded
        }
        BlockData live = cell.block.getBlockData();
        Material beforeType = normalize(cell.before.type());
        Material afterType = normalize(live.getMaterial());
        if (beforeType == afterType) {
            return; // nets to nothing (or only its state changed)
        }
        if (!admit(location, now, chunkCap)) {
            return;
        }
        BlockSnapshots.RawCapture rawAfter = PendingBlockChecks.isAir(live.getMaterial())
                ? null
                : BlockCaptureCache.captureRawCached(cell.block);
        String target = afterType == Material.AIR ? cell.before.type().name() : live.getMaterial().name();
        RecordContext ctx = support.context(Instant.ofEpochMilli(cell.firstTouched),
                origin(), source(), location);
        BlockSnapshots.RawCapture rawBefore = cell.before;
        serializer.execute(() -> {
            BlockSnapshot before = PendingBlockChecks.isAir(rawBefore.type())
                    ? BlockSnapshots.air() : BlockSnapshots.finishCapture(rawBefore);
            BlockSnapshot after = rawAfter == null ? BlockSnapshots.air() : BlockSnapshots.finishCapture(rawAfter);
            recorder.record(BlockPlaceRecord.of(ctx, "piston", target, before, after));
        });
    }

    /**
     * Count a record against its chunk's per-minute cap. Returns false once
     * the cap is reached; the first refusal in a window writes the flood
     * marker. A cap of 0 or less disables capping.
     */
    private boolean admit(BlockLocation location, long now, int chunkCap) {
        if (chunkCap <= 0) {
            return true;
        }
        boolean marker;
        synchronized (lock) {
            ChunkKey key = ChunkKey.of(location);
            Window window = windows.get(key);
            if (window == null || now - window.start >= WINDOW_MS) {
                window = new Window(now);
                windows.put(key, window);
            }
            if (window.records < chunkCap) {
                window.records++;
                return true;
            }
            if (window.flooded) {
                return false;
            }
            window.flooded = true;
            marker = true;
        }
        if (marker && enabledEvents.contains("piston-flood")) {
            RecordContext ctx = support.context(Instant.ofEpochMilli(now), origin(), source(), location);
            String chunk = "chunk " + (location.x() >> 4) + "," + (location.z() >> 4);
            recorder.record(CustomRecord.of(ctx, "piston-flood", chunk,
                    "More than " + chunkCap + " piston changes in this chunk within a minute;"
                            + " piston logging paused here for the rest of the minute.",
                    Map.of("cap", String.valueOf(chunkCap))));
        }
        return false;
    }

    private Origin origin() {
        return support.environmentOrigin("piston");
    }

    private Source source() {
        return support.environmentSource("piston");
    }

    /** Piston heads and moving pistons are the piston itself, not world content. */
    static Material normalize(Material material) {
        if (PendingBlockChecks.isAir(material) || material == Material.PISTON_HEAD || material == Material.MOVING_PISTON) {
            return Material.AIR;
        }
        return material;
    }
}
