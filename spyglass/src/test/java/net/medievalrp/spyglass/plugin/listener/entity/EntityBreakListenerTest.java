package net.medievalrp.spyglass.plugin.listener.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * #399: armor stands broken by anything but a player, and destroyed vehicles,
 * are logged with their whole entity so a rollback brings them back once.
 */
class EntityBreakListenerTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final List<Runnable> nextTick = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000L);
    private final AtomicReference<byte[]> nbt = new AtomicReference<>(new byte[]{1});
    private MockedStatic<Bukkit> bukkit;
    private EntityBreakListener listener;
    private World world;

    @BeforeEach
    void setUp() {
        UnsafeValues unsafe = mock(UnsafeValues.class);
        when(unsafe.serializeEntity(any())).thenAnswer(inv -> nbt.get());
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
        world = TestBlocks.stoneWorld();
        listener = new EntityBreakListener(recorder, TestBlocks.support(),
                Set.of("armor-stand-break", "vehicle-break"), nextTick::add, clock::get);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void armorStandBlownUpByTntIsRestorableWithTheGearItWoreWhenHit() {
        ArmorStand stand = armorStand();
        TNTPrimed tnt = tnt(null);
        DamageSource blast = damage("explosion", tnt, null);

        nbt.set(new byte[]{7, 7});               // wearing its gear when hit
        listener.onArmorStandHit(hit(stand));
        nbt.set(new byte[]{0});                  // dropped it by the time it dies
        listener.onArmorStandDeath(new EntityDeathEvent(stand, blast, new ArrayList<>()));

        EntityLifecycleRecord record = (EntityLifecycleRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("armor-stand-break");
        assertThat(record.entityType()).isEqualTo("armor_stand");
        assertThat(record.entityNbt()).isEqualTo(Base64.getEncoder().encodeToString(new byte[]{7, 7}));
        assertThat(record.source().entityType()).as("c:tnt").isEqualTo("tnt");
        // The damage type names the cause (armor-stand-explosion on a server);
        // its registry does not exist in a unit test.
        assertThat(record.origin().detail()).startsWith("armor-stand-");
        assertThat(record.rollbackEffect()).isEqualTo(new RollbackEffect.EntitySpawn(record.location(),
                "armor_stand", record.entityNbt(), stand.getUniqueId().toString()));
    }

    @Test
    void armorStandBlownUpByAPlayersTntCountsAsThatPlayer() {
        ArmorStand stand = armorStand();
        Player alice = player();
        listener.onArmorStandHit(hit(stand));
        DamageSource blast = damage("explosion", tnt(alice), alice);
        listener.onArmorStandDeath(new EntityDeathEvent(stand, blast, new ArrayList<>()));

        assertThat(recorder.records.get(0).source().playerId()).isEqualTo(ALICE);
    }

    @Test
    void armorStandAPlayerKnockedDownIsLeftToItsDeathRecord() {
        ArmorStand stand = armorStand();
        Player alice = player();
        when(stand.getKiller()).thenReturn(alice);
        listener.onArmorStandHit(hit(stand));
        DamageSource punch = damage("player_attack", alice, alice);
        listener.onArmorStandDeath(new EntityDeathEvent(stand, punch, new ArrayList<>()));

        assertThat(recorder.records).as("the death record restores it; not twice").isEmpty();
    }

    @Test
    void destroyedChestMinecartIsRecordedOnceAfterItIsGone() {
        AtomicBoolean valid = new AtomicBoolean(true);
        StorageMinecart cart = mock(StorageMinecart.class);
        when(cart.getUniqueId()).thenReturn(UUID.randomUUID());
        when(cart.getType()).thenReturn(EntityType.CHEST_MINECART);
        when(cart.getLocation()).thenReturn(new Location(world, 3.5, 64, 4.5));
        when(cart.isValid()).thenAnswer(inv -> valid.get());
        VehicleDestroyEvent event = mock(VehicleDestroyEvent.class);
        when(event.getVehicle()).thenReturn(cart);
        DamageSource blast = damage("explosion", tnt(null), null);
        when(event.getDamageSource()).thenReturn(blast);

        listener.onVehicleDestroy(event);
        listener.onVehicleDestroy(event);          // a second hit in the same tick
        assertThat(recorder.records).isEmpty();
        valid.set(false);
        nextTick.forEach(Runnable::run);

        assertThat(recorder.records).hasSize(1);
        EntityLifecycleRecord record = (EntityLifecycleRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("vehicle-break");
        assertThat(record.target()).isEqualTo("CHEST_MINECART");
        assertThat(record.entityType()).isEqualTo("chest_minecart");
        assertThat(record.source().entityType()).isEqualTo("tnt");
        assertThat(record.entityNbt()).isNotNull();
    }

    @Test
    void vehicleThatSurvivedItsDestroyEventIsNotRecorded() {
        StorageMinecart cart = mock(StorageMinecart.class);
        when(cart.getUniqueId()).thenReturn(UUID.randomUUID());
        when(cart.getType()).thenReturn(EntityType.CHEST_MINECART);
        when(cart.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        when(cart.isValid()).thenReturn(true);
        VehicleDestroyEvent event = mock(VehicleDestroyEvent.class);
        when(event.getVehicle()).thenReturn(cart);
        listener.onVehicleDestroy(event);
        nextTick.forEach(Runnable::run);
        assertThat(recorder.records).isEmpty();
    }

    // ---- fixtures ---------------------------------------------------------

    private ArmorStand armorStand() {
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getUniqueId()).thenReturn(UUID.randomUUID());
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        when(stand.getLocation()).thenReturn(new Location(world, 1.5, 64, 1.5));
        return stand;
    }

    private static EntityDamageEvent hit(ArmorStand stand) {
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(stand);
        return event;
    }

    private static TNTPrimed tnt(Player igniter) {
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getUniqueId()).thenReturn(UUID.randomUUID());
        when(tnt.getType()).thenReturn(EntityType.TNT);
        when(tnt.getSource()).thenReturn(igniter);
        return tnt;
    }

    private static Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(ALICE);
        when(player.getName()).thenReturn("Alice");
        return player;
    }

    private static DamageSource damage(String type, org.bukkit.entity.Entity direct,
                                       org.bukkit.entity.Entity causing) {
        // DamageType cannot be mocked outside a server (registry-backed), so
        // the type is left unstubbed: causeOf falls back to "unknown".
        DamageSource source = mock(DamageSource.class);
        when(source.getDirectEntity()).thenReturn(direct);
        when(source.getCausingEntity()).thenReturn(causing);
        return source;
    }
}
