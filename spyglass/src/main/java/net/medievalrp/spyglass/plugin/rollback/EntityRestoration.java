package net.medievalrp.spyglass.plugin.rollback;

import java.util.Locale;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.ApiStatus;

/**
 * Shared rules for bringing an entity back from a rollback record, whatever
 * recorded it: a death ({@code death}) or a decoration's lifecycle
 * ({@code cushion-*}, {@code hanging-*}).
 *
 * <ul>
 *   <li>Every restored copy carries the id of the entity it stands in for in
 *       its persistent data, so a later job without the per-job alias map
 *       (#294) still finds it for undo and refuses to restore it twice.</li>
 *   <li>Nonliving types are snapshot-only: a by-type painting or frame would
 *       be random and unattached, so without a usable snapshot they skip.</li>
 *   <li>A living snapshot is cleared of whatever was killing it.</li>
 * </ul>
 */
@ApiStatus.Internal
final class EntityRestoration {
    static final String RESTORED_ID_KEY = "restored-entity-id";

    private EntityRestoration() {
    }

    static NamespacedKey restoredIdKey() {
        return new NamespacedKey("spyglass", RESTORED_ID_KEY);
    }

    static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static void markRestored(Entity entity, UUID original) {
        entity.getPersistentDataContainer().set(restoredIdKey(), PersistentDataType.STRING, original.toString());
    }

    /** The original id a restored copy stands in for, or null for an ordinary entity. */
    static String restoredId(Entity entity) {
        return entity.getPersistentDataContainer().get(restoredIdKey(), PersistentDataType.STRING);
    }

    static Entity findRestored(World world, Location center, UUID original) {
        String wanted = original.toString();
        for (Entity candidate : world.getNearbyEntities(center, 2, 2, 2)) {
            if (wanted.equals(restoredId(candidate))) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Nonliving entity types are restored only from their snapshot. Unknown
     * types and registry failures resolve to false, which leaves the
     * by-type path to report them as unspawnable.
     */
    static boolean isSnapshotOnly(String entityTypeName) {
        if (entityTypeName == null || entityTypeName.isBlank()) {
            return false;
        }
        try {
            EntityType type = org.bukkit.Registry.ENTITY_TYPE.get(
                    NamespacedKey.minecraft(entityTypeName.toLowerCase(Locale.ROOT)));
            return type != null && type.getEntityClass() != null
                    && !LivingEntity.class.isAssignableFrom(type.getEntityClass());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Vehicles that carry items: chest and hopper minecarts, chest boats and
     * rafts (#399). Their cargo is container content, so restoring or removing
     * one is gated on {@code --containers} like a chest block. Unknown types
     * and registry failures fall back to the name.
     */
    static boolean isStorageVehicle(String entityTypeName) {
        if (entityTypeName == null || entityTypeName.isBlank()) {
            return false;
        }
        String name = entityTypeName.toLowerCase(Locale.ROOT);
        int namespace = name.indexOf(':');
        if (namespace >= 0) {
            name = name.substring(namespace + 1);
        }
        try {
            EntityType type = org.bukkit.Registry.ENTITY_TYPE.get(NamespacedKey.minecraft(name));
            Class<?> entityClass = type == null ? null : type.getEntityClass();
            if (entityClass != null) {
                return org.bukkit.entity.Vehicle.class.isAssignableFrom(entityClass)
                        && org.bukkit.inventory.InventoryHolder.class.isAssignableFrom(entityClass);
            }
        } catch (Throwable ignored) {
            // fall through to the name
        }
        return name.endsWith("chest_minecart") || name.equals("hopper_minecart")
                || name.endsWith("chest_boat") || name.endsWith("chest_raft");
    }

    /**
     * Readies a detached, freshly deserialized entity for spawnAt: tags it
     * with the original id and, for a living entity, clears what killed it.
     * A pre-death snapshot (#381) holds the health before the lethal hit but
     * also the burning, fall distance, drowning or freezing that caused it;
     * a snapshot forced out of a dying entity holds zero health. Either way
     * the copy must not die again on its first tick.
     */
    static void prepare(Entity entity, UUID original) {
        if (original != null) {
            markRestored(entity, original);
        }
        if (!(entity instanceof LivingEntity living)) {
            return;
        }
        living.setFireTicks(0);
        living.setFallDistance(0f);
        living.setFreezeTicks(0);
        living.setRemainingAir(living.getMaximumAir());
        if (living.getHealth() <= 0.0) {
            living.setHealth(maxHealth(living));
        }
    }

    // Any positive health brings it back alive; full health when the
    // attribute registry answers (it does not outside a running server).
    static double maxHealth(LivingEntity living) {
        double max = 0.0;
        try {
            AttributeInstance attribute = living.getAttribute(Attribute.MAX_HEALTH);
            max = attribute == null ? 0.0 : attribute.getValue();
        } catch (Throwable ignored) {
            // fall through to the minimum
        }
        return max > 0.0 ? max : 1.0;
    }
}
