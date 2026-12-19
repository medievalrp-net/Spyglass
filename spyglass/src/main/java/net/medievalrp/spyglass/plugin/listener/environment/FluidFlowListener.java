package net.medievalrp.spyglass.plugin.listener.environment;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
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
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * Logs blocks destroyed by flowing water and lava (#380) as {@code flow}: a
 * {@link BlockBreakRecord} with the destroyed block's snapshot, so rolling a
 * griefer back restores the torches, redstone, rails and crops the flood
 * washed away, not only the source block.
 *
 * <p><b>Volume.</b> {@link BlockFromToEvent} fires for every spread step of
 * every fluid, almost always into air or into fluid. The handler exits on the
 * target's material before doing anything else, so the common case costs one
 * block-type read (plus one map lookup while player-poured fluid is being
 * tracked, see below). Only a flow into a non-air, non-fluid block, which
 * vanilla only allows for blocks the fluid can break, goes further.
 *
 * <p><b>Did it really break?</b> The event fires before the spread and does
 * not say what happens to the target: usually the block is destroyed and
 * replaced by fluid, but a waterloggable block is waterlogged instead, and a
 * later handler may cancel. The target (and anything attached to it) is
 * captured when the event fires and compared with the live block at tick end
 * ({@link PendingBlockChecks}); only a cell whose material really changed is
 * recorded, with the live state (the fluid) as its after.
 *
 * <p><b>Attribution.</b> A water or lava source poured from a bucket is
 * remembered with the pouring player, and every flow out of a remembered cell
 * passes the owner on to the cell it flows into, the way fire spread carries
 * the arsonist through {@code PlayerSourceMetadata}. A break caused by such a
 * flow is attributed to that player, origin {@code flow:water} /
 * {@code flow:lava}; otherwise the source is the environment {@code water} /
 * {@code lava}. Ownership is in memory only: it is lost on restart, an entry is
 * forgotten {@link #OWNER_TTL_MS} after its fluid last flowed, and tracking
 * stops growing past {@link #MAX_OWNED_CELLS} cells. Fluid a dispenser pours
 * counts as the player who loaded it, when known ({@link #trackOwner}, #397).
 * Natural springs and rollback are never attributed to a player. Blocks burned
 * by lava-lit fire stay with the ignite/burn listeners.
 */
@ApiStatus.Internal
public final class FluidFlowListener implements RecordingListener {

    /** How long a poured fluid's owner is remembered after its last flow. */
    static final long OWNER_TTL_MS = 10 * 60 * 1000L;
    /** Upper bound on remembered player-owned fluid cells. */
    static final int MAX_OWNED_CELLS = 100_000;
    private static final long PURGE_INTERVAL_MS = 30_000L;

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Executor serializer;
    private final LongSupplier clock;
    private final PendingBlockChecks pending = new PendingBlockChecks();
    // Cells of player-poured fluid and the fluid that flowed out of them. Only
    // ever populated by a bucket pour, so a server where nobody pours fluid pays
    // one isEmpty() check per flow event and nothing else.
    private final Map<BlockLocation, Owner> owners = new ConcurrentHashMap<>();
    private volatile long lastPurge;

    record Owner(UUID playerId, String playerName, long touchedAt) {
    }

    public FluidFlowListener(Recorder recorder, RecordingSupport support, Executor serializer) {
        this(recorder, support, serializer, System::currentTimeMillis);
    }

    FluidFlowListener(Recorder recorder, RecordingSupport support, Executor serializer, LongSupplier clock) {
        this.recorder = recorder;
        this.support = support;
        this.serializer = serializer;
        this.clock = clock;
        this.lastPurge = clock.getAsLong();
    }

    @Override
    public Set<String> events() {
        return Set.of("flow");
    }

    /** Remember who poured a water or lava source, for attributing what it washes away. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Material bucket = event.getBucket();
        if (bucket == null || bucket == Material.MILK_BUCKET || bucket == Material.POWDER_SNOW_BUCKET) {
            return;
        }
        if (owners.size() >= MAX_OWNED_CELLS) {
            return;
        }
        owners.put(BlockLocations.fromBlock(event.getBlock()),
                new Owner(event.getPlayer().getUniqueId(), event.getPlayer().getName(), clock.getAsLong()));
    }

    /**
     * Remember a player as the owner of a source poured some other way than a
     * player's bucket (a dispenser they loaded, #397), so what its flow washes
     * away is filed under them. Non-player sources are ignored.
     */
    public void trackOwner(BlockLocation location, Source source) {
        if (source == null || source.playerId() == null || owners.size() >= MAX_OWNED_CELLS) {
            return;
        }
        owners.put(location, new Owner(source.playerId(), source.playerName(), clock.getAsLong()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent event) {
        Block to = event.getToBlock();
        Material toType = to.getType();
        boolean destructive = !PendingBlockChecks.isAir(toType) && toType != Material.WATER && toType != Material.LAVA;
        if (!destructive && owners.isEmpty()) {
            return; // the hot path: flow into air or fluid, nothing tracked
        }
        Block from = event.getBlock();
        Owner owner = null;
        if (!owners.isEmpty()) {
            owner = owners.get(BlockLocations.fromBlock(from));
            if (owner != null && owners.size() < MAX_OWNED_CELLS) {
                owners.put(BlockLocations.fromBlock(to),
                        new Owner(owner.playerId(), owner.playerName(), clock.getAsLong()));
            }
        }
        if (!destructive) {
            return;
        }
        Material fluid = fluidOf(from);
        if (fluid == null) {
            return; // a dragon egg teleporting, not a fluid
        }
        if (to.getBlockData() instanceof Waterlogged) {
            return; // waterlogged or left alone, never destroyed
        }
        String fluidName = fluid == Material.LAVA ? "lava" : "water";
        Origin origin = support.environmentOrigin("flow:" + fluidName);
        Source source = owner != null
                ? Source.player(owner.playerId(), owner.playerName())
                : support.environmentSource(fluidName);
        Instant occurred = support.now();
        register(to, occurred, origin, source);
        // Attachments and the other half of a tall plant go with it.
        for (Block dependent : BlockDependents.collectDependents(to)) {
            register(dependent, occurred, origin, source);
        }
        Block partner = MultiBlockPartners.partnerOf(to);
        if (partner != null) {
            register(partner, occurred, origin, source);
        }
    }

    private void register(Block block, Instant occurred, Origin origin, Source source) {
        BlockLocation location = BlockLocations.fromBlock(block);
        if (pending.contains(location)) {
            return;
        }
        BlockSnapshots.RawCapture before = BlockCaptureCache.captureRawCached(block);
        if (PendingBlockChecks.isAir(before.type())) {
            return;
        }
        pending.add(new PendingBlockChecks.Check(block, location, before, occurred, origin, source, "flow"));
    }

    /** MAIN THREAD, tick end: record the cells the flow really destroyed. */
    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        drain();
        purgeOwners();
    }

    void drain() {
        for (PendingBlockChecks.Check check : pending.drain()) {
            BlockData now = check.block().getBlockData();
            if (now.getMaterial() == check.before().type()) {
                continue; // survived: cancelled, or waterlogged rather than destroyed
            }
            BlockSnapshots.RawCapture rawAfter = PendingBlockChecks.isAir(now.getMaterial())
                    ? null
                    : BlockSnapshots.plainCapture(now.getMaterial(), now);
            RecordContext ctx = support.context(check.occurred(), check.origin(), check.source(),
                    check.location());
            serializer.execute(() -> {
                BlockSnapshot before = BlockSnapshots.finishCapture(check.before());
                BlockSnapshot after = rawAfter == null ? BlockSnapshots.air() : BlockSnapshots.finishCapture(rawAfter);
                recorder.record(BlockBreakRecord.of(ctx, "flow", before.material().name(), before, after));
            });
        }
    }

    void purgeOwners() {
        long now = clock.getAsLong();
        if (owners.isEmpty() || now - lastPurge < PURGE_INTERVAL_MS) {
            return;
        }
        lastPurge = now;
        Iterator<Owner> it = owners.values().iterator();
        while (it.hasNext()) {
            if (now - it.next().touchedAt() > OWNER_TTL_MS) {
                it.remove();
            }
        }
    }

    int ownedCells() {
        return owners.size();
    }

    /**
     * The fluid flowing out of {@code from}, or null for the one non-fluid
     * source of this event (a dragon egg teleporting). Anything else that
     * spreads is water (a water block, a waterlogged block, kelp, seagrass,
     * a bubble column) unless it is lava.
     */
    static Material fluidOf(Block from) {
        Material type = from.getType();
        if (type == Material.DRAGON_EGG) {
            return null;
        }
        return type == Material.LAVA ? Material.LAVA : Material.WATER;
    }
}
