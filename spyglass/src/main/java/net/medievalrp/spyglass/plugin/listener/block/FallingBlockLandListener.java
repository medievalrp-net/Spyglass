package net.medievalrp.spyglass.plugin.listener.block;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.plugin.util.BlockDependents;
import net.medievalrp.spyglass.plugin.util.FallingBlockTracker;
import net.medievalrp.spyglass.plugin.util.PendingBlockChecks;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * Records the {@code place} event for a falling-block entity that
 * lands and becomes a solid block. Pairs with
 * {@link net.medievalrp.spyglass.plugin.util.FallingBlockCascade},
 * which logs the {@code break} at the original cell and registers it
 * with {@link FallingBlockTracker}; this listener consumes the
 * tracker entry on landing and emits a {@link BlockPlaceRecord} at
 * the landing position attributed to the same player.
 *
 * <p>Without this pairing, a {@code //set 0} over a sand column would
 * roll back to "support restored, original sand restored" — but the
 * sand that fell during the op stayed at the bottom of the column,
 * orphaned. CoreProtect handles this via the same chain (track
 * cascade-broken cells, attribute the landing back to the trigger).
 *
 * <p>We only act on {@code FallingBlock} entities. The "block became
 * falling entity" half of {@link EntityChangeBlockEvent} (which fires with
 * {@code getTo() == AIR}) is skipped when a cascade already logged that cell
 * (a player or WorldEdit break, an explosion: #398). Any other fall, from
 * support lost some other way (a non-player WorldEdit edit, fire burning the
 * block underneath, another plugin), is logged here as a {@code break} under
 * the environment cause {@code gravity}, with whatever was attached to the
 * falling block, and its landing is tracked like a cascade's, so a rollback
 * of the area puts the column back and removes the landed copy.
 *
 * <p>Concrete-powder landing in water becomes concrete; the listener
 * records whatever {@code event.getTo()} resolves to, matching the
 * actual end state of the cell.
 */
@ApiStatus.Internal
public final class FallingBlockLandListener implements RecordingListener {

    private final Recorder recorder;
    private final RecordingSupport support;

    public FallingBlockLandListener(Recorder recorder, RecordingSupport support) {
        this.recorder = recorder;
        this.support = support;
    }

    @Override
    public Set<String> events() {
        // Falling-block landings are rendered as "place" so they show
        // up in /sg search a:place and roll back as part of the
        // standard place-undo path. The event-name overlap with direct
        // player places is intentional — same effect on the world,
        // same rollback semantics.
        return Set.of("place", "break");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock)) {
            return;
        }
        // The "block → falling entity" transition fires with getTo() ==
        // AIR, before the block is removed. A cascade that already recorded
        // this cell tracked it; anything else is logged here (#398).
        if (event.getTo() == Material.AIR) {
            onFallStart(event.getBlock());
            return;
        }
        Location origin = event.getEntity().getOrigin();
        if (origin == null || origin.getWorld() == null) {
            return;
        }
        Optional<FallingBlockTracker.Tracked> tracked = FallingBlockTracker.consume(
                origin.getWorld().getUID(),
                origin.getBlockX(), origin.getBlockY(), origin.getBlockZ());
        if (tracked.isEmpty()) {
            // A fall that started before this listener saw it (across a
            // restart, or older than the tracker's TTL): nothing to pair.
            return;
        }

        Block landingBlock = event.getBlock();
        BlockSnapshot before = BlockSnapshots.capture(landingBlock.getState());
        BlockSnapshot after = BlockSnapshots.of(
                event.getTo(), event.getBlockData().getAsString());
        BlockLocation location = BlockLocations.fromLocation(landingBlock.getLocation());

        FallingBlockTracker.Tracked t = tracked.get();
        Origin recordOrigin = t.origin();
        Source source = t.source();
        Instant occurred = support.now();
        recorder.record(new BlockPlaceRecord(
                support.newId(), "place", occurred, support.expiresAt(occurred),
                recordOrigin, source, location, support.serverName(),
                after.material().name(), before, after));
    }

    /**
     * A block is about to become a falling entity. Unless a cascade logged it
     * already, log the break (and what is attached to it, which pops when the
     * block leaves) under {@code gravity}, and track the fall so its landing
     * is logged too (#398). The block is still in place when this fires.
     */
    void onFallStart(Block block) {
        UUID worldId = block.getWorld().getUID();
        if (FallingBlockTracker.isTracked(worldId, block.getX(), block.getY(), block.getZ())) {
            return;
        }
        Origin origin = support.environmentOrigin(GRAVITY);
        Source source = support.environmentSource(GRAVITY);
        Instant occurred = support.now();
        recordBreak(block, occurred, origin, source);
        for (Block attached : BlockDependents.collectDependents(block)) {
            recordBreak(attached, occurred, origin, source);
        }
        FallingBlockTracker.track(worldId, block.getX(), block.getY(), block.getZ(), source, origin);
    }

    private void recordBreak(Block block, Instant occurred, Origin origin, Source source) {
        BlockSnapshot before = BlockSnapshots.capture(block.getState());
        if (PendingBlockChecks.isAir(before.material())) {
            return;
        }
        BlockLocation location = BlockLocations.fromLocation(block.getLocation());
        recorder.record(BlockBreakRecord.of(support.context(occurred, origin, source, location),
                "break", before.material().name(), before, BlockSnapshots.air()));
    }

    /** Cause for falls Spyglass saw start with no break or explosion behind them. */
    static final String GRAVITY = "gravity";
}
