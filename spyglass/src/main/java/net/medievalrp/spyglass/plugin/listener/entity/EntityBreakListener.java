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
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.listener.environment.TntAttributionListener;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import org.bukkit.Bukkit;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Armor stands and vehicles destroyed by anything (#399), as
 * {@code armor-stand-break} / {@code vehicle-break}
 * {@link EntityLifecycleRecord}s carrying the complete serialized entity, so
 * {@code rollback --entities} puts them back exactly once (pose, gear, name;
 * a minecart's or boat's cargo, which also needs {@code --containers}) and
 * {@code /sg undo} removes them again. Same shape and restore path as
 * paintings and item frames ({@link HangingListener}).
 *
 * <p><b>Armor stands</b> are decorations, not mobs: the rule that only a
 * player's kill brings a mob back (#284) is not meant for them, yet an armor
 * stand blown up by TNT dies with an explosion as its killer and its
 * {@code death} record is declined. This listener logs those breaks. An armor
 * stand a player knocked down keeps coming back through its {@code death}
 * record and is skipped here ({@link EntityDeathListener#killedByPlayer}), so
 * nothing is restored twice. The stand is snapshotted on every hit, while it
 * still wears its gear: by the time it dies it has dropped it.
 *
 * <p><b>Vehicles</b> (minecarts of every kind, boats, rafts) fire no death at
 * all; without this a destroyed chest minecart and its cargo left no record.
 *
 * <p><b>Attribution</b> follows the damage: a player directly, the player who
 * lit or is credited with the TNT ({@link TntAttributionListener}), a
 * projectile's shooter, else the entity that did it ({@code c:tnt},
 * {@code c:creeper}), else the damage type as an environment cause.
 */
@ApiStatus.Internal
public final class EntityBreakListener implements RecordingListener {

    static final String ARMOR_STAND_BREAK = "armor-stand-break";
    static final String VEHICLE_BREAK = "vehicle-break";
    /** How long an armor stand's last pre-hit snapshot stays usable. */
    static final long SNAPSHOT_TTL_NANOS = 1_000_000_000L;
    private static final int SNAPSHOT_PURGE_SIZE = 64;

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Set<String> enabledEvents;
    private final Executor nextTick;
    private final LongSupplier clock;
    // Concurrent: region threads under parallel world ticking write these.
    private final Map<UUID, Snapshot> armorStands = new ConcurrentHashMap<>();
    private final Set<UUID> pendingVehicles = ConcurrentHashMap.newKeySet();

    private record Snapshot(String nbt, long takenAt) {
    }

    public EntityBreakListener(Recorder recorder, RecordingSupport support,
                               Set<String> enabledEvents, Executor nextTick) {
        this(recorder, support, enabledEvents, nextTick, System::nanoTime);
    }

    EntityBreakListener(Recorder recorder, RecordingSupport support,
                        Set<String> enabledEvents, Executor nextTick, LongSupplier clock) {
        this.recorder = recorder;
        this.support = support;
        this.enabledEvents = enabledEvents;
        this.nextTick = nextTick;
        this.clock = clock;
    }

    @Override
    public Set<String> events() {
        return Set.of(ARMOR_STAND_BREAK, VEHICLE_BREAK);
    }

    /** Snapshot an armor stand on every hit, while it still holds its gear. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArmorStandHit(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand) || !enabledEvents.contains(ARMOR_STAND_BREAK)) {
            return;
        }
        String nbt = snapshot(stand);
        if (nbt == null) {
            return;
        }
        long now = clock.getAsLong();
        if (armorStands.size() >= SNAPSHOT_PURGE_SIZE) {
            armorStands.values().removeIf(entry -> now - entry.takenAt() > SNAPSHOT_TTL_NANOS);
        }
        armorStands.put(stand.getUniqueId(), new Snapshot(nbt, now));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArmorStandDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand)) {
            return;
        }
        Snapshot taken = armorStands.remove(stand.getUniqueId());
        if (!enabledEvents.contains(ARMOR_STAND_BREAK) || EntityDeathListener.killedByPlayer(stand)) {
            return;
        }
        String nbt = taken != null && clock.getAsLong() - taken.takenAt() <= SNAPSHOT_TTL_NANOS
                ? taken.nbt() : snapshot(stand);
        DamageSource damage = event.getDamageSource();
        String cause = causeOf(damage);
        Source actor = responsible(damage, null);
        BlockLocation location = BlockLocations.fromLocation(stand.getLocation());
        RecordContext context = support.context(support.environmentOrigin("armor-stand-" + cause),
                actor == null ? support.environmentSource(cause) : actor, location);
        recorder.record(EntityLifecycleRecord.of(context, ARMOR_STAND_BREAK, stand.getType().name(),
                entityType(stand), stand.getUniqueId(), nbt));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        Vehicle vehicle = event.getVehicle();
        if (vehicle instanceof LivingEntity || !enabledEvents.contains(VEHICLE_BREAK) || !vehicle.isValid()) {
            return;
        }
        UUID id = vehicle.getUniqueId();
        if (!pendingVehicles.add(id)) {
            return; // one record per vehicle, even if two hits land in the same tick
        }
        Entity attacker = event.getAttacker();
        DamageSource damage = event.getDamageSource();
        String cause = causeOf(damage);
        Source actor = responsible(damage, attacker);
        BlockLocation location = BlockLocations.fromLocation(vehicle.getLocation());
        RecordContext context = attacker instanceof Player
                ? support.context(support.playerOrigin(), actor, location)
                : support.context(support.environmentOrigin("vehicle-" + cause),
                        actor == null ? support.environmentSource(cause) : actor, location);
        // Snapshot now: the cargo is still inside, it spills when the event returns.
        String nbt = snapshot(vehicle);
        String target = vehicle.getType().name();
        String type = entityType(vehicle);
        // Record once the server has really removed it.
        nextTick.execute(() -> {
            pendingVehicles.remove(id);
            if (event.isCancelled() || vehicle.isValid()) {
                return;
            }
            recorder.record(EntityLifecycleRecord.of(context, VEHICLE_BREAK, target, type, id, nbt));
        });
    }

    /**
     * Who is behind {@code damage} (and {@code attacker}, when the event names
     * one): a player directly or as the cause, the player credited with a
     * primed TNT, a projectile's shooter, else the entity that did it. Null
     * when no entity is involved (a bed exploding, lava, the void).
     */
    @Nullable
    Source responsible(@Nullable DamageSource damage, @Nullable Entity attacker) {
        Entity causing = damage == null ? null : damage.getCausingEntity();
        Entity direct = damage == null ? null : damage.getDirectEntity();
        if (attacker instanceof Player player) {
            return support.playerSource(player);
        }
        if (causing instanceof Player player) {
            return support.playerSource(player);
        }
        Entity actor = direct != null ? direct : causing != null ? causing : attacker;
        if (actor instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            if (shooter instanceof Player player) {
                return support.playerSource(player);
            }
            actor = shooter;
        }
        if (actor instanceof TNTPrimed tnt) {
            Source traced = TntAttributionListener.playerSourceOf(tnt);
            if (traced != null) {
                return traced;
            }
        }
        return actor == null ? null : support.entitySource(actor.getUniqueId(), entityType(actor));
    }

    /** The damage type's key ({@code explosion}, {@code player_attack}, ...), or {@code unknown}. */
    static String causeOf(@Nullable DamageSource damage) {
        try {
            return damage == null ? "unknown" : damage.getDamageType().getKey().getKey().toLowerCase(Locale.ROOT);
        } catch (RuntimeException registryNotReady) {
            return "unknown";
        }
    }

    static String entityType(Entity entity) {
        return entity.getType().getKey().getKey();
    }

    private static @Nullable String snapshot(Entity entity) {
        try {
            return Base64.getEncoder().encodeToString(Bukkit.getUnsafe().serializeEntity(entity));
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
