package net.medievalrp.spyglass.plugin.rollback;

import java.util.Locale;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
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

    /** Readies a detached, freshly deserialized entity for spawnAt. */
    static void prepare(Entity entity, UUID original) {
        if (original != null) {
            markRestored(entity, original);
        }
    }
}
