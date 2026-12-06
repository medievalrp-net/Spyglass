package net.medievalrp.spyglass.plugin.listener.entity;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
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
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.projectiles.ProjectileSource;
import org.jetbrains.annotations.ApiStatus;

/**
 * Records block changes made by entities (#377): mobs (enderman pickups and
 * placements, wither and ravager damage, silverfish, sheep eating grass,
 * villagers harvesting, farmland trampling) and players changing a block in
 * place with an item (axe stripping and scraping, hoe tilling, shovel paths,
 * honeycomb waxing, trampling farmland).
 *
 * <p>On Paper all of these fire {@link EntityChangeBlockEvent}; the player
 * tool edits come from the data-driven {@code BlockTransformer}, which calls
 * it with the player as the entity before writing the new state. The event
 * fires before the world changes, so at {@link EventPriority#MONITOR} the
 * block still holds the "before" state and {@link
 * EntityChangeBlockEvent#getBlockData()} is the "after".
 *
 * <p>Record shape: the existing {@code break} and {@code place} records, so no
 * storage change. A block that becomes air, or that a mob transforms (grass
 * eaten to dirt, stone infested, farmland trampled), is a {@code break} of the
 * old block; a block that appears from air, or that a player deliberately
 * transforms with an item (a stripped log, tilled farmland, a path), is a
 * {@code place} of the new one. Both carry full before/after snapshots and
 * roll back by restoring the before state.
 *
 * <p>Attribution: a player entity, a projectile shot by a player and a
 * vehicle steered by a player are attributed to that player. Anything else is
 * attributed to the entity (source = entity id and type), with origin
 * {@code entity-change:<type>}.
 *
 * <p>Skipped because another path already records them, or because they are
 * noise:
 * <ul>
 *   <li>falling blocks ({@code FallingBlockCascade} /
 *       {@code FallingBlockLandListener});</li>
 *   <li>{@link EntityBreakDoorEvent} ({@code EntityDoorBreakListener});</li>
 *   <li>brushing suspicious sand/gravel ({@code BrushListener});</li>
 *   <li>state-only changes where the material stays the same: lit redstone
 *       ore, a tilting dripleaf, composter levels, cake bites, picked cave
 *       vines and berry bushes, bee-grown crops. These are frequent and not
 *       griefing.</li>
 * </ul>
 *
 * <p>Turtle eggs are the exception to "one event per change": trampling one,
 * or a zombie breaking one, fires {@link EntityInteractEvent} (or
 * {@link PlayerInteractEvent} with {@link Action#PHYSICAL}) and then removes
 * an egg without an {@code EntityChangeBlockEvent}, and the event does not
 * say whether one egg or the whole block goes. Those cells are captured when
 * the event fires and compared with the live block at tick end
 * ({@link PendingBlockChecks}), so only real changes are recorded.
 */
@ApiStatus.Internal
public final class EntityBlockChangeListener implements RecordingListener {

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Executor serializer;
    // Live, thread-safe view of the enabled set: this listener carries both
    // the break and place toggles, so each is honoured per record.
    private final Set<String> enabledEvents;
    private final PendingBlockChecks pendingEggs = new PendingBlockChecks();

    public EntityBlockChangeListener(Recorder recorder, RecordingSupport support, Executor serializer,
            Set<String> enabledEvents) {
        this.recorder = recorder;
        this.support = support;
        this.serializer = serializer;
        this.enabledEvents = enabledEvents;
    }

    @Override
    public Set<String> events() {
        return Set.of("break", "place");
    }

    /** How an entity's change to a block is recorded. */
    enum Kind { BREAK, PLACE }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (event instanceof EntityBreakDoorEvent) {
            return; // EntityDoorBreakListener records both halves
        }
        Entity entity = event.getEntity();
        if (entity instanceof FallingBlock) {
            return; // falling-block cascade / landing path
        }
        Block block = event.getBlock();
        Material from = block.getType();
        BlockData toData = event.getBlockData();
        Material to = toData.getMaterial();
        if (from == to) {
            return; // state-only change (redstone ore, dripleaf, composter, cake...)
        }
        if (from == Material.SUSPICIOUS_SAND || from == Material.SUSPICIOUS_GRAVEL) {
            return; // BrushListener
        }
        boolean byPlayer = entity instanceof Player;
        Kind kind = classify(from, to, byPlayer);
        String eventName = kind == Kind.BREAK ? "break" : "place";
        if (!enabledEvents.contains(eventName)) {
            return;
        }
        Origin origin = originFor(entity);
        Source source = sourceFor(entity);
        Instant occurred = support.now();

        BlockSnapshots.RawCapture rawBefore = BlockCaptureCache.captureRawCached(block);
        BlockLocation location = BlockLocations.fromBlock(block);
        RecordContext ctx = support.context(occurred, origin, source, location);
        boolean toAir = PendingBlockChecks.isAir(to);
        serializer.execute(() -> {
            BlockSnapshot before = BlockSnapshots.finishCapture(rawBefore);
            BlockSnapshot after = toAir ? BlockSnapshots.air() : BlockSnapshots.of(to, toData.getAsString());
            if (kind == Kind.BREAK) {
                recorder.record(BlockBreakRecord.of(ctx, "break", from.name(), before, after));
            } else {
                recorder.record(BlockPlaceRecord.of(ctx, "place", to.name(), before, after));
            }
        });

        if (toAir && enabledEvents.contains("break")) {
            recordAttachments(block, occurred, origin, source);
        }
    }

    /**
     * Torches, signs and other attachments on a block an entity removed fall
     * off through physics without an event of their own; the other half of a
     * bed, door or tall plant and the rest of a cactus or sugar-cane stack go
     * the same way. Captured now, attributed like the block itself.
     */
    private void recordAttachments(Block block, Instant occurred, Origin origin, Source source) {
        List<Block> extras = new ArrayList<>(BlockDependents.collectDependents(block));
        extras.addAll(MultiBlockPartners.partnersBeyond(List.of(block)));
        if (extras.isEmpty()) {
            return;
        }
        Set<BlockLocation> seen = new HashSet<>();
        seen.add(BlockLocations.fromBlock(block));
        for (Block extra : extras) {
            BlockLocation location = BlockLocations.fromBlock(extra);
            if (!seen.add(location)) {
                continue;
            }
            BlockSnapshots.RawCapture raw = BlockCaptureCache.captureRawCached(extra);
            if (PendingBlockChecks.isAir(raw.type())) {
                continue;
            }
            RecordContext ctx = support.context(occurred, origin, source, location);
            serializer.execute(() -> {
                BlockSnapshot before = BlockSnapshots.finishCapture(raw);
                recorder.record(BlockBreakRecord.of(ctx, "break", before.material().name(),
                        before, BlockSnapshots.air()));
            });
        }
    }

    // ── turtle eggs ────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityInteract(EntityInteractEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.TURTLE_EGG) {
            return;
        }
        Entity entity = event.getEntity();
        registerEgg(block, originFor(entity), sourceFor(entity));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTrample(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.TURTLE_EGG) {
            return;
        }
        registerEgg(block, support.playerOrigin(), support.playerSource(event.getPlayer()));
    }

    private void registerEgg(Block block, Origin origin, Source source) {
        if (!enabledEvents.contains("break")) {
            return;
        }
        BlockLocation location = BlockLocations.fromBlock(block);
        if (pendingEggs.contains(location)) {
            return;
        }
        pendingEggs.add(new PendingBlockChecks.Check(block, location,
                BlockCaptureCache.captureRawCached(block), support.now(), origin, source, "break"));
    }

    /** MAIN THREAD, tick end: record the egg cells that actually changed. */
    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        drainEggs();
    }

    void drainEggs() {
        for (PendingBlockChecks.Check check : pendingEggs.drain()) {
            BlockData now = check.block().getBlockData();
            if (!PendingBlockChecks.changed(check.before(), now)) {
                continue; // cancelled later, or the roll did not remove an egg
            }
            BlockSnapshots.RawCapture rawAfter = PendingBlockChecks.isAir(now.getMaterial())
                    ? null
                    : BlockCaptureCache.captureRawCached(check.block());
            RecordContext ctx = support.context(check.occurred(), check.origin(), check.source(),
                    check.location());
            serializer.execute(() -> {
                BlockSnapshot before = BlockSnapshots.finishCapture(check.before());
                BlockSnapshot after = rawAfter == null ? BlockSnapshots.air() : BlockSnapshots.finishCapture(rawAfter);
                recorder.record(BlockBreakRecord.of(ctx, check.event(), before.material().name(), before, after));
            });
        }
    }

    // ── classification / attribution ───────────────────────────────────

    /**
     * {@code break} when the block is removed, or when a mob (or trampling)
     * turns it into something else; {@code place} when a block appears from
     * air, or when a player deliberately transforms it with an item.
     */
    static Kind classify(Material from, Material to, boolean byPlayer) {
        if (PendingBlockChecks.isAir(to)) {
            return Kind.BREAK;
        }
        if (PendingBlockChecks.isAir(from)) {
            return Kind.PLACE;
        }
        if (from == Material.FARMLAND) {
            return Kind.BREAK; // trampled back to dirt, by a player or a mob
        }
        return byPlayer ? Kind.PLACE : Kind.BREAK;
    }

    Origin originFor(Entity entity) {
        if (entity instanceof Player) {
            return support.playerOrigin();
        }
        return support.environmentOrigin("entity-change:" + typeOf(entity));
    }

    Source sourceFor(Entity entity) {
        Player responsible = responsiblePlayer(entity);
        if (responsible != null) {
            return support.playerSource(responsible);
        }
        return support.entitySource(entity.getUniqueId(), typeOf(entity));
    }

    /** The player behind {@code entity}: itself, a projectile's shooter, or a vehicle's driver. */
    static Player responsiblePlayer(Entity entity) {
        if (entity instanceof Player player) {
            return player;
        }
        if (entity instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            return shooter instanceof Player player ? player : null;
        }
        if (entity instanceof Vehicle vehicle) {
            for (Entity passenger : vehicle.getPassengers()) {
                if (passenger instanceof Player player) {
                    return player;
                }
            }
        }
        return null;
    }

    private static String typeOf(Entity entity) {
        return entity.getType().getKey().getKey();
    }
}
