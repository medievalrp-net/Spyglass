package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Base64;
import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.api.rollback.RollbackReason;
import net.medievalrp.spyglass.api.rollback.RollbackResult;
import net.medievalrp.spyglass.api.util.BlockLocation;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * #379 / #381: one snapshot-restore path for every entity a record can bring
 * back. A restored copy enters the world through spawnAt, is tagged with
 * the id it stands in for, comes back exactly once, and an undo finds it
 * (even from a later job) and keeps its snapshot for a redo.
 */
class EntityRestorationTest {
    private static final UUID WORLD_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final BlockLocation AT = new BlockLocation(WORLD_ID, "world", 4, 65, 1);
    private static final byte[] NBT = {9, 8, 7};
    private static final String SNAPSHOT = Base64.getEncoder().encodeToString(NBT);

    private World world;
    private UnsafeValues unsafe;
    private Entity live;
    private Entity restored;

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn("world");
        when(world.getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());
        unsafe = mock(UnsafeValues.class);
        restored = entity(UUID.randomUUID(), null);
        when(restored.getLocation()).thenReturn(new Location(world, 4.5, 65, 1.03));
        when(restored.spawnAt(any(), any())).thenReturn(true);
        when(unsafe.deserializeEntity(any(), any(), anyBoolean(), anyBoolean())).thenReturn(restored);
    }

    @Test
    void breakRollbackSpawnsTheSnapshotOnceTaggedWithTheOriginalId() {
        UUID original = UUID.randomUUID();
        RollbackEngine engine = new RollbackEngine();

        RollbackResult result = apply(engine, new RollbackEffect.EntitySpawn(AT, "painting", SNAPSHOT, original.toString()));

        assertThat(result).isInstanceOf(RollbackResult.Applied.class);
        verify(unsafe).deserializeEntity(NBT, world, true, false);
        verify(restored.getPersistentDataContainer()).set(any(), eq(PersistentDataType.STRING), eq(original.toString()));
        verify(restored).spawnAt(restored.getLocation(), org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM);
        verify(restored, never()).teleport(any(Location.class));
        assertThat(((RollbackResult.Applied) result).inverseEffect()).isEqualTo(
                new RollbackEffect.EntityRemove(AT, "painting", restored.getUniqueId().toString()));
    }

    @Test
    void aLiveOriginalOrAnEarlierTaggedCopyIsNotRestoredAgain() {
        UUID original = UUID.randomUUID();
        live = entity(original, null);
        when(live.isValid()).thenReturn(true);
        RollbackResult exists = apply(new RollbackEngine(),
                new RollbackEffect.EntitySpawn(AT, "item_frame", SNAPSHOT, original.toString()));
        assertThat(reason(exists)).isEqualTo("Entity already exists.");

        live = null;
        Entity earlier = entity(UUID.randomUUID(), original.toString());
        when(world.getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(earlier));
        RollbackResult again = apply(new RollbackEngine(),
                new RollbackEffect.EntitySpawn(AT, "item_frame", SNAPSHOT, original.toString()));
        assertThat(reason(again)).isEqualTo("Entity already restored.");
        verify(unsafe, never()).deserializeEntity(any(), any(), anyBoolean(), anyBoolean());
    }

    @Test
    void aStillDyingOriginalGetsACopyWithAFreshUuid() {
        UUID original = UUID.randomUUID();
        live = entity(original, null);
        when(live.isValid()).thenReturn(false);

        RollbackResult result = apply(new RollbackEngine(),
                new RollbackEffect.EntitySpawn(AT, "horse", SNAPSHOT, original.toString()));

        assertThat(result).isInstanceOf(RollbackResult.Applied.class);
        verify(unsafe).deserializeEntity(NBT, world, false, false);
    }

    @Test
    void undoFromALaterJobFindsTheTaggedCopyAndKeepsItsSnapshotForRedo() {
        UUID original = UUID.randomUUID();
        Entity copy = entity(UUID.randomUUID(), original.toString());
        when(world.getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(copy));
        when(unsafe.serializeEntity(copy)).thenReturn(NBT);

        RollbackResult result = apply(new RollbackEngine(),
                new RollbackEffect.EntityRemove(AT, "painting", original.toString()));

        assertThat(result).isInstanceOf(RollbackResult.Applied.class);
        verify(copy).remove();
        assertThat(((RollbackResult.Applied) result).inverseEffect()).isEqualTo(
                new RollbackEffect.EntitySpawn(AT, "painting", SNAPSHOT, original.toString()));
    }

    @Test
    void aResurrectedAnimalComesBackAliveAndNoLongerBurningFallingOrDrowning() {
        UUID original = UUID.randomUUID();
        org.bukkit.entity.LivingEntity horse = mock(org.bukkit.entity.LivingEntity.class);
        UUID fresh = UUID.randomUUID();
        when(horse.getUniqueId()).thenReturn(fresh);
        PersistentDataContainer pdc = mock(PersistentDataContainer.class);
        when(horse.getPersistentDataContainer()).thenReturn(pdc);
        when(horse.getLocation()).thenReturn(new Location(world, 4.5, 65, 1.5));
        when(horse.spawnAt(any(), any())).thenReturn(true);
        when(horse.getHealth()).thenReturn(0.0); // forced snapshot of a dying entity
        when(horse.getMaximumAir()).thenReturn(300);
        when(unsafe.deserializeEntity(any(), any(), anyBoolean(), anyBoolean())).thenReturn(horse);

        RollbackResult result = apply(new RollbackEngine(),
                new RollbackEffect.EntitySpawn(AT, "horse", SNAPSHOT, original.toString()));

        assertThat(result).isInstanceOf(RollbackResult.Applied.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(horse);
        order.verify(horse).setHealth(org.mockito.ArgumentMatchers.doubleThat(health -> health > 0.0));
        order.verify(horse).spawnAt(any(), any());
        verify(horse).setFireTicks(0);
        verify(horse).setFallDistance(0f);
        verify(horse).setFreezeTicks(0);
        verify(horse).setRemainingAir(300);
        assertThat(((RollbackResult.Applied) result).inverseEffect()).isEqualTo(
                new RollbackEffect.EntityRemove(AT, "horse", fresh.toString()));
    }

    @Test
    void aPreDeathSnapshotKeepsItsRecordedHealth() {
        org.bukkit.entity.LivingEntity horse = mock(org.bukkit.entity.LivingEntity.class);
        when(horse.getUniqueId()).thenReturn(UUID.randomUUID());
        when(horse.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        when(horse.getLocation()).thenReturn(new Location(world, 4.5, 65, 1.5));
        when(horse.spawnAt(any(), any())).thenReturn(true);
        when(horse.getHealth()).thenReturn(12.0);
        when(unsafe.deserializeEntity(any(), any(), anyBoolean(), anyBoolean())).thenReturn(horse);

        apply(new RollbackEngine(), new RollbackEffect.EntitySpawn(AT, "horse", SNAPSHOT, UUID.randomUUID().toString()));

        verify(horse, never()).setHealth(anyDouble());
    }

    @Test
    void aChestMinecartNeedsContainersToComeBackOrGo() {
        RollbackEngine engine = new RollbackEngine();
        engine.includeInRollback(false, true);
        RollbackResult skipped = apply(engine,
                new RollbackEffect.EntitySpawn(AT, "chest_minecart", SNAPSHOT, UUID.randomUUID().toString()));
        assertThat(reason(skipped)).isEqualTo(RollbackEngine.CONTAINERS_SKIP);
        engine.includeInRollback(false, true);
        RollbackResult kept = apply(engine,
                new RollbackEffect.EntityRemove(AT, "chest_minecart", UUID.randomUUID().toString()));
        assertThat(reason(kept)).isEqualTo(RollbackEngine.CONTAINERS_SKIP);

        engine.includeInRollback(true, true);
        assertThat(apply(engine, new RollbackEffect.EntitySpawn(AT, "chest_minecart", SNAPSHOT,
                UUID.randomUUID().toString()))).isInstanceOf(RollbackResult.Applied.class);
        // An empty minecart or a plain boat has no cargo: --entities is enough.
        engine.includeInRollback(false, true);
        assertThat(apply(engine, new RollbackEffect.EntitySpawn(AT, "minecart", SNAPSHOT,
                UUID.randomUUID().toString()))).isInstanceOf(RollbackResult.Applied.class);
    }

    @Test
    void storageVehiclesAreTheOnesCarryingCargo() {
        assertThat(EntityRestoration.isStorageVehicle("chest_minecart")).isTrue();
        assertThat(EntityRestoration.isStorageVehicle("minecraft:hopper_minecart")).isTrue();
        assertThat(EntityRestoration.isStorageVehicle("oak_chest_boat")).isTrue();
        assertThat(EntityRestoration.isStorageVehicle("bamboo_chest_raft")).isTrue();
        assertThat(EntityRestoration.isStorageVehicle("furnace_minecart")).isFalse();
        assertThat(EntityRestoration.isStorageVehicle("oak_boat")).isFalse();
        assertThat(EntityRestoration.isStorageVehicle("armor_stand")).isFalse();
    }

    private static String reason(RollbackResult result) {
        assertThat(result).isInstanceOf(RollbackResult.Skipped.class);
        return ((RollbackReason.NotSupported) ((RollbackResult.Skipped) result).reason()).detail();
    }

    private static Entity entity(UUID id, String restoredFrom) {
        Entity entity = mock(Entity.class);
        when(entity.getUniqueId()).thenReturn(id);
        PersistentDataContainer pdc = mock(PersistentDataContainer.class);
        when(pdc.get(any(), eq(PersistentDataType.STRING))).thenReturn(restoredFrom);
        when(entity.getPersistentDataContainer()).thenReturn(pdc);
        return entity;
    }

    private RollbackResult apply(RollbackEngine engine, RollbackEffect effect) {
        PluginManager pm = mock(PluginManager.class);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getPluginManager).thenReturn(pm);
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            bukkit.when(() -> Bukkit.getWorld(WORLD_ID)).thenReturn(world);
            bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            if (live != null) {
                UUID id = live.getUniqueId();
                bukkit.when(() -> Bukkit.getEntity(id)).thenReturn(live);
            }
            return engine.applyAll(List.of(effect), mock(CommandSender.class)).get(0);
        }
    }
}
