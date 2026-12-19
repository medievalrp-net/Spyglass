package net.medievalrp.spyglass.plugin.listener.entity;

import io.papermc.paper.entity.EntitySerializationFlag;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.ItemDropRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.event.StoredItem;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import net.medievalrp.spyglass.api.capture.ItemSerialization;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

/**
 * Records entity deaths from two perspectives so both "who died" and "who
 * killed" are searchable by player ({@code p:} matches only {@code source}):
 *
 * <ul>
 *   <li>{@code death} — {@code source} is the <b>victim</b>, {@code target} is
 *       the killer name / mob type / damage cause. Rollbackable (respawns the
 *       victim from NBT).</li>
 *   <li>{@code kill} — {@code source} is the <b>player</b> killer, {@code target}
 *       is the victim. Stored as {@link EntityHitRecord}.</li>
 *   <li>{@code mob-kill} — {@code source} is the <b>mob</b> killer. Also
 *       {@link EntityHitRecord}, split from {@code kill} so it filters and
 *       toggles independently.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class EntityDeathListener implements RecordingListener {

    private final Recorder recorder;
    private final RecordingSupport support;
    // Per-event gating: the plugin only gates at listener-registration
    // granularity, so the independent death / kill / mob-kill toggles must be
    // honoured here. Live, thread-safe view of the enabled set.
    private final Set<String> enabledEvents;
    // Off-main stage for the per-drop item projection (getItemMeta +
    // Adventure text + custom-data render), which a JFR profile flagged on the
    // server thread. The cheap snapshot is taken inline; the heavy build runs
    // here. See the drop loop in onEntityDeath for the rollback-flush note.
    private final Executor serializer;

    // Pre-death snapshots (#381). Paper refuses to serialize a dying entity
    // without the FORCE flag, and by then health is zero, so the snapshot is
    // taken on the damage event that is about to kill it: the entity is still
    // alive, whole and wearing its gear. Only lethal hits on entities a
    // rollback could ever resurrect (not players, not hostile mobs) pay for a
    // serialize, so the main-thread cost is one serialize per such death
    // rather than per hit. Entries live only from the lethal hit to the death
    // event of the same damage call; the ones a totem or a cancelled death
    // leaves behind age out. Concurrent: region threads under parallel world
    // ticking write it.
    static final long SNAPSHOT_TTL_NANOS = 1_000_000_000L;
    private static final int SNAPSHOT_PURGE_SIZE = 64;
    private final Map<UUID, PreDeathSnapshot> preDeath = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    private record PreDeathSnapshot(String nbt, long takenAt) {
    }

    public EntityDeathListener(Recorder recorder, RecordingSupport support,
            Set<String> enabledEvents, Executor serializer) {
        this(recorder, support, enabledEvents, serializer, System::nanoTime);
    }

    EntityDeathListener(Recorder recorder, RecordingSupport support,
            Set<String> enabledEvents, Executor serializer, LongSupplier clock) {
        this.recorder = recorder;
        this.support = support;
        this.enabledEvents = enabledEvents;
        this.serializer = serializer;
        this.clock = clock;
    }

    @Override
    public Set<String> events() {
        return Set.of("death", "drop", "kill", "mob-kill");
    }

    /**
     * Snapshots an entity on the hit that will kill it (#381). MONITOR sees
     * the final damage after every other plugin; {@code /kill}, the void,
     * {@code /damage} and explosions all arrive here as damage events too.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLethalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)
                || !enabledEvents.contains("death")
                || !resurrectable(victim)
                || event.getFinalDamage() < victim.getHealth()) {
            return;
        }
        String nbt = serializeEntity(victim, false);
        if (nbt == null) {
            return;
        }
        long now = clock.getAsLong();
        if (preDeath.size() >= SNAPSHOT_PURGE_SIZE) {
            preDeath.values().removeIf(entry -> now - entry.takenAt() > SNAPSHOT_TTL_NANOS);
        }
        preDeath.put(victim.getUniqueId(), new PreDeathSnapshot(nbt, now));
    }

    /**
     * Whether {@link #onEntityDeath} files this death as a player kill (killer
     * type {@code player}): Bukkit's killer, else a player that dealt the
     * last hit directly or with a projectile. Only those deaths are
     * resurrected (#284); {@link EntityBreakListener} uses the same test so an
     * armor stand comes back through exactly one record (#399).
     */
    static boolean killedByPlayer(LivingEntity victim) {
        if (victim.getKiller() != null) {
            return true;
        }
        if (victim.getLastDamageCause() instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
                damager = shooter;
            }
            return damager instanceof Player;
        }
        return false;
    }

    /** Players and hostile mobs are never resurrected (#284), so they are never snapshotted. */
    static boolean resurrectable(LivingEntity entity) {
        return !(entity instanceof Player) && !(entity instanceof Monster) && !(entity instanceof Boss);
    }

    /**
     * The snapshot a death record carries: the pre-death one when the lethal
     * hit was seen, else (a plugin zeroing health, say) a forced serialize of
     * the dying entity, whose zero health the rollback engine restores.
     */
    private String deathSnapshot(LivingEntity victim) {
        PreDeathSnapshot taken = preDeath.remove(victim.getUniqueId());
        if (!resurrectable(victim)) {
            return null;
        }
        if (taken != null && clock.getAsLong() - taken.takenAt() <= SNAPSHOT_TTL_NANOS) {
            return taken.nbt();
        }
        return serializeEntity(victim, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        BlockLocation location = BlockLocations.fromLocation(victim.getLocation());
        String victimType = victim.getType().getKey().getKey();
        java.util.UUID victimId = victim.getUniqueId();
        String victimDisplay = victim instanceof Player p ? p.getName() : victimType;

        String damageCause = victim.getLastDamageCause() != null
                ? victim.getLastDamageCause().getCause().name()
                : "UNKNOWN";

        // Resolve the killer perspective. Bukkit only fills getKiller() for
        // player killers; for mob killers we dig the damaging entity out of the
        // last damage event (resolving a projectile to its shooter), mirroring
        // EntityDamageListener.
        Player playerKiller = victim.getKiller();
        LivingEntity mobKiller = null;
        boolean projectile = false;
        String projectileType = null;
        if (victim.getLastDamageCause() instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof Projectile proj) {
                projectile = true;
                projectileType = damager.getType().getKey().getKey();
                if (proj.getShooter() instanceof Entity shooter) {
                    damager = shooter;
                }
            }
            if (playerKiller == null) {
                if (damager instanceof Player p) {
                    playerKiller = p;          // edge case getKiller() missed
                } else if (damager instanceof LivingEntity living) {
                    mobKiller = living;
                }
            }
        }

        Origin deathOrigin;
        String killerType;
        String deathTarget;
        if (playerKiller != null) {
            deathOrigin = support.playerOrigin();
            killerType = "player";
            deathTarget = playerKiller.getName();
        } else if (mobKiller != null) {
            deathOrigin = support.environmentOrigin("death:" + damageCause);
            killerType = mobKiller.getType().getKey().getKey();
            deathTarget = killerType;
        } else {
            deathOrigin = support.environmentOrigin("death:" + damageCause);
            killerType = damageCause;
            deathTarget = damageCause;
        }
        Source victimSource = victim instanceof Player p
                ? support.playerSource(p)
                : support.entitySource(victimId, victimType);

        if (enabledEvents.contains("death")) {
            // Entity NBT is rollbackable; taken on the main thread - NMS
            // reads aren't thread-safe and the victim is gone once the event
            // returns (#129) - preferably before the lethal hit (#381).
            String nbt = deathSnapshot(victim);
            RecordContext deathCtx = support.context(deathOrigin, victimSource, location);
            recorder.record(EntityDeathRecord.of(deathCtx, deathTarget, victimType, victimId,
                    killerType, damageCause, nbt));
        }

        double damage = victim.getLastDamageCause() != null
                ? victim.getLastDamageCause().getFinalDamage() : 0.0;
        if (playerKiller != null && enabledEvents.contains("kill")) {
            RecordContext killCtx = support.context(
                    support.playerOrigin(), support.playerSource(playerKiller), location);
            recorder.record(EntityHitRecord.of(killCtx, "kill", victimDisplay,
                    victimType, victimId, damage, projectile, projectileType));
        } else if (mobKiller != null && enabledEvents.contains("mob-kill")) {
            String mobType = mobKiller.getType().getKey().getKey();
            RecordContext killCtx = support.context(
                    support.environmentOrigin("kill:" + mobType),
                    support.entitySource(mobKiller.getUniqueId(), mobType), location);
            recorder.record(EntityHitRecord.of(killCtx, "mob-kill", victimDisplay,
                    victimType, victimId, damage, projectile, projectileType));
        }

        // Per-item drop records so loot tables and player death-scatter stay
        // searchable. The items belong to the victim, so attribute them to the
        // victim's source: a dead player's inventory spill is then findable as
        // `p:<name> a:drop`. (Death-scatter comes through EntityDeathEvent's
        // getDrops(), NOT PlayerDropItemEvent, so without recording it here a
        // player's death drops were captured nowhere.) Origin stays the death
        // cause so the killer/context rides along.
        //
        // getDrops() is the complete list (#389). On this Paper line every
        // death-time drop - loot table, Mob.dropCustomDeathLoot's equipment
        // slots (saddle, body armour, held and worn gear), AbstractHorse's
        // inventory (chests) - goes through Entity.spawnAtLocation while
        // LivingEntity.deathDropItems is collecting, so it is in this list
        // before the event fires and spawned from it afterwards. No other
        // listener is needed, and adding one (EntityDropItemEvent) would
        // count the same items twice. Gear missing from the list did not
        // drop at all: a slot left at the default 8.5% chance (a mob summoned
        // with gear, or gear set by command) never drops on a non-player kill
        // and rarely on a player kill, while gear a player put on is
        // guaranteed to drop.
        if (!enabledEvents.contains("drop")) {
            return;
        }
        for (ItemStack drop : event.getDrops()) {
            if (drop == null || drop.getType() == Material.AIR) {
                continue;
            }
            // Snapshot on the main thread: clone the live stack (about to be
            // spawned as a world item entity, so it could be mutated/consumed),
            // capture the cheap fields, and stamp the context (occurred + the
            // time-ordered v7 id) at event time. The heavy projection then runs
            // off-main on the independent clone (#97). ItemDropRecord is
            // forensic-only (never rolled back or salvaged), so deferring it has
            // no flush / read-your-writes interaction — mirrors
            // ItemPickupListener.
            ItemStack snapshot = drop.clone();
            String dropTarget = drop.getType().name();
            int dropAmount = drop.getAmount();
            RecordContext dropCtx = support.context(deathOrigin, victimSource, location);
            serializer.execute(() -> {
                StoredItem stored = ItemSerialization.storedItemProjection(0, snapshot);
                if (stored == null) {
                    return;
                }
                recorder.record(ItemDropRecord.of(dropCtx, dropTarget, dropAmount, stored));
            });
        }
    }

    private static String serializeEntity(LivingEntity entity, boolean dying) {
        try {
            byte[] bytes = dying
                    ? Bukkit.getUnsafe().serializeEntity(entity, EntitySerializationFlag.FORCE)
                    : Bukkit.getUnsafe().serializeEntity(entity);
            return Base64.getEncoder().encodeToString(bytes);
        } catch (Throwable thrown) {
            return null;
        }
    }
}
