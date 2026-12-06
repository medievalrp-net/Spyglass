package net.medievalrp.spyglass.plugin.listener.entity;

import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.util.BoundingBox;
import org.jetbrains.annotations.ApiStatus;

/**
 * Paintings, item frames and glow item frames being hung and taken down
 * (#379), as {@code hanging-place} / {@code hanging-break}
 * {@link EntityLifecycleRecord}s carrying the complete serialized entity, so
 * rollback restores art, facing, framed item and rotation. Same shape and
 * restore path as the cushion pair.
 *
 * <p>Break causes: a player or other entity ({@code ENTITY}), explosions, a
 * removed support block ({@code PHYSICS}, fired up to a few seconds after the
 * block went), obstruction and anything else Paper reports. Projectiles
 * resolve to their shooter and primed TNT to whoever lit it. A support block
 * broken by a player is remembered for a short window so the later
 * {@code PHYSICS} break is attributed to that player.
 *
 * <p>The framed item is not logged here: {@link ItemFrameInteractListener}
 * records items going in and out ({@code entity-deposit} /
 * {@code entity-withdraw}). A frame broken with an item still inside keeps
 * that item in its snapshot only.
 */
@ApiStatus.Internal
public final class HangingListener implements RecordingListener {
    /** How long a player who broke a support block stays the actor of the later physics break. */
    static final long SUPPORT_ACTOR_WINDOW_NANOS = 15_000_000_000L;
    private static final int SUPPORT_ACTOR_PURGE_SIZE = 256;

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Executor nextTick;
    private final LongSupplier clock;
    // Cross-tick state: written from whichever region thread fires the
    // event, so concurrent under parallel world ticking.
    private final Map<UUID, RememberedActor> supportActors = new ConcurrentHashMap<>();
    private final Set<UUID> pendingBreaks = ConcurrentHashMap.newKeySet();

    private record RememberedActor(Source source, long expiresAt) {
    }

    public HangingListener(Recorder recorder, RecordingSupport support, Executor nextTick) {
        this(recorder, support, nextTick, System::nanoTime);
    }

    HangingListener(Recorder recorder, RecordingSupport support, Executor nextTick, LongSupplier clock) {
        this.recorder = recorder;
        this.support = support;
        this.nextTick = nextTick;
        this.clock = clock;
    }

    @Override
    public Set<String> events() {
        return Set.of("hanging-place", "hanging-break");
    }

    static boolean tracked(Entity entity) {
        return entity instanceof Painting || entity instanceof ItemFrame;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(HangingPlaceEvent event) {
        Hanging entity = event.getEntity();
        if (!tracked(entity)) {
            return;
        }
        Player player = event.getPlayer();
        var location = BlockLocations.fromLocation(entity.getLocation());
        RecordContext context = player == null
                ? support.environmentContext("hanging-place", location)
                : support.playerContext(player, location);
        // The entity enters the world after the event returns; serialize it
        // once it is there. Placement rollback only needs the id, the
        // snapshot is what a later restore (redo) respawns.
        nextTick.execute(() -> {
            if (!entity.isValid()) {
                return;
            }
            recorder.record(EntityLifecycleRecord.of(context, "hanging-place", target(entity),
                    entityType(entity), entity.getUniqueId(), snapshot(entity)));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(HangingBreakEvent event) {
        Hanging entity = event.getEntity();
        if (!tracked(entity) || !entity.isValid()) {
            return;
        }
        UUID id = entity.getUniqueId();
        // One record per entity, even if two damage sources reach it in the
        // same tick before it is gone.
        if (!pendingBreaks.add(id)) {
            return;
        }
        String cause = event.getCause().name().toLowerCase(Locale.ROOT);
        Source actor = null;
        boolean direct = false;
        if (event instanceof HangingBreakByEntityEvent byEntity && byEntity.getRemover() != null) {
            Entity remover = byEntity.getRemover();
            direct = remover instanceof Player;
            actor = responsible(remover);
        }
        RememberedActor remembered = supportActors.remove(id);
        if (actor == null && remembered != null && remembered.expiresAt() - clock.getAsLong() > 0) {
            actor = remembered.source();
        }
        var location = BlockLocations.fromLocation(entity.getLocation());
        RecordContext context = direct
                ? support.context(support.playerOrigin(), actor, location)
                : support.context(support.environmentOrigin("hanging-" + cause),
                        actor == null ? support.environmentSource(cause) : actor, location);
        // Snapshot now: the entity is still whole (and still holds its item).
        String nbt = snapshot(entity);
        String target = target(entity);
        String type = entityType(entity);
        // Record once the server has actually removed it, so a break a later
        // plugin undid never reaches the log.
        nextTick.execute(() -> {
            pendingBreaks.remove(id);
            if (event.isCancelled() || entity.isValid()) {
                return;
            }
            recorder.record(EntityLifecycleRecord.of(context, "hanging-break", target, type, id, nbt));
        });
    }

    /**
     * A player breaking the block a painting or frame hangs on: the hanging
     * entity pops off on its next survival check, as a {@code PHYSICS} break
     * with no remover. Remember who broke the support until then.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSupportBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        BoundingBox blockBox = BoundingBox.of(block);
        Source player = null;
        for (Entity nearby : block.getWorld().getNearbyEntities(blockBox.clone().expand(3.0),
                HangingListener::tracked)) {
            if (!(nearby instanceof Hanging hanging) || !hangsOn(hanging, blockBox)) {
                continue;
            }
            if (player == null) {
                player = support.playerSource(event.getPlayer());
            }
            remember(hanging.getUniqueId(), player);
        }
    }

    void remember(UUID id, Source source) {
        long now = clock.getAsLong();
        if (supportActors.size() >= SUPPORT_ACTOR_PURGE_SIZE) {
            supportActors.values().removeIf(entry -> entry.expiresAt() - now <= 0);
        }
        supportActors.put(id, new RememberedActor(source, now + SUPPORT_ACTOR_WINDOW_NANOS));
    }

    // The supporting blocks sit directly behind the entity: its box pushed
    // half a block toward the attached face overlaps exactly those blocks.
    static boolean hangsOn(Hanging hanging, BoundingBox blockBox) {
        BlockFace face = hanging.getAttachedFace();
        BoundingBox behind = hanging.getBoundingBox().clone()
                .shift(face.getModX() * 0.5, face.getModY() * 0.5, face.getModZ() * 0.5);
        return behind.overlaps(blockBox);
    }

    private Source responsible(Entity remover) {
        Entity actor = remover;
        if (remover instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            actor = shooter;
        } else if (remover instanceof TNTPrimed tnt && tnt.getSource() != null) {
            actor = tnt.getSource();
        }
        return actor instanceof Player player
                ? support.playerSource(player)
                : support.entitySource(actor.getUniqueId(), actor.getType().getKey().getKey());
    }

    static String target(Entity entity) {
        return entity.getType().name();
    }

    static String entityType(Entity entity) {
        return entity.getType().getKey().getKey();
    }

    private static String snapshot(Entity entity) {
        try {
            return Base64.getEncoder().encodeToString(Bukkit.getUnsafe().serializeEntity(entity));
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
