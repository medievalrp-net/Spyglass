package net.medievalrp.spyglass.plugin.listener.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.papermc.paper.entity.EntitySerializationFlag;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.ItemDropRecord;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.AsyncRecorder;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class EntityDeathListenerTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID VICTIM = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID MOB = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID WORLD_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");

    private static final Set<String> ALL = Set.of("death", "drop", "kill", "mob-kill");

    // Most tests don't care about the threading boundary, so they run the
    // deferred drop-serialization inline; the deferral-specific tests below
    // inject a collecting executor to pin that the heavy work is handed off.
    private static final Executor INLINE = Runnable::run;

    private CapturingRecorder recorder;
    private RecordingSupport support;

    @BeforeEach
    void setUp() {
        recorder = new CapturingRecorder();
        support = new RecordingSupport(new Duration(3600), "test");
    }

    @Test
    void declaresAllDeathFamilyEvents() {
        EntityDeathListener listener = new EntityDeathListener(recorder, support, ALL, INLINE);
        assertThat(listener.events()).isEqualTo(Set.of("death", "drop", "kill", "mob-kill"));
    }

    @Test
    void playerKillingMobEmitsDeathFromVictimAndKillFromPlayer() {
        Player alice = mockPlayer(ALICE, "Alice");
        LivingEntity zombie = mockLiving(VICTIM, EntityType.ZOMBIE);
        when(zombie.getKiller()).thenReturn(alice);
        stubDamageByEntity(zombie, alice, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 6.0);
        EntityDeathEvent event = mockDeath(zombie);

        new EntityDeathListener(recorder, support, ALL, INLINE).onEntityDeath(event);

        EntityDeathRecord death = (EntityDeathRecord) findEvent("death");
        assertThat(death.source().entityType()).isEqualTo("zombie");
        assertThat(death.target()).isEqualTo("Alice");
        assertThat(death.killerType()).isEqualTo("player");

        EntityHitRecord kill = (EntityHitRecord) findEvent("kill");
        assertThat(kill.source().playerName()).isEqualTo("Alice");
        assertThat(kill.target()).isEqualTo("zombie");
        assertThat(kill.victimType()).isEqualTo("zombie");
    }

    @Test
    void mobKillingPlayerEmitsDeathFromVictimAndMobKillFromMob() {
        Player bob = mockPlayer(BOB, "Bob");
        when(bob.getKiller()).thenReturn(null);
        LivingEntity zombie = mockLiving(MOB, EntityType.ZOMBIE);
        stubDamageByEntity(bob, zombie, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 4.0);
        EntityDeathEvent event = mockDeath(bob);

        new EntityDeathListener(recorder, support, ALL, INLINE).onEntityDeath(event);

        EntityDeathRecord death = (EntityDeathRecord) findEvent("death");
        assertThat(death.source().playerName()).isEqualTo("Bob");
        assertThat(death.target()).isEqualTo("zombie");

        EntityHitRecord mobKill = (EntityHitRecord) findEvent("mob-kill");
        assertThat(mobKill.source().entityType()).isEqualTo("zombie");
        assertThat(mobKill.target()).isEqualTo("Bob");
        assertThat(mobKill.victimType()).isEqualTo("player");
    }

    @Test
    void environmentDeathEmitsOnlyDeathFromVictim() {
        Player bob = mockPlayer(BOB, "Bob");
        when(bob.getKiller()).thenReturn(null);
        EntityDamageEvent fall = mock(EntityDamageEvent.class);
        when(fall.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        when(fall.getFinalDamage()).thenReturn(8.0);
        when(bob.getLastDamageCause()).thenReturn(fall);
        EntityDeathEvent event = mockDeath(bob);

        new EntityDeathListener(recorder, support, ALL, INLINE).onEntityDeath(event);

        assertThat(recorder.records).hasSize(1);
        EntityDeathRecord death = (EntityDeathRecord) recorder.records.get(0);
        assertThat(death.event()).isEqualTo("death");
        assertThat(death.source().playerName()).isEqualTo("Bob");
        assertThat(death.target()).isEqualTo("FALL");
        assertThat(death.damageCause()).isEqualTo("FALL");
    }

    @Test
    void killToggleDisabledSuppressesKillButKeepsDeath() {
        Player alice = mockPlayer(ALICE, "Alice");
        LivingEntity zombie = mockLiving(VICTIM, EntityType.ZOMBIE);
        when(zombie.getKiller()).thenReturn(alice);
        stubDamageByEntity(zombie, alice, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 6.0);
        EntityDeathEvent event = mockDeath(zombie);

        new EntityDeathListener(recorder, support, Set.of("death", "drop"), INLINE)
                .onEntityDeath(event);

        assertThat(recorder.records).hasSize(1);
        assertThat(recorder.records.get(0).event()).isEqualTo("death");
    }

    @Test
    void playerDeathDropsRecordedAsDropAttributedToVictim() {
        // A player's inventory spills via EntityDeathEvent.getDrops(), not
        // PlayerDropItemEvent, so these must be captured here, attributed to
        // the dead player so `p:<name> a:drop` finds them.
        Player bob = mockPlayer(BOB, "Bob");
        when(bob.getKiller()).thenReturn(null);
        EntityDamageEvent fall = mock(EntityDamageEvent.class);
        when(fall.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        when(fall.getFinalDamage()).thenReturn(8.0);
        when(bob.getLastDamageCause()).thenReturn(fall);
        ItemStack diamond = mockStack(Material.DIAMOND, 2);
        ItemStack iron = mockStack(Material.IRON_INGOT, 5);
        EntityDeathEvent event = mockDeath(bob);
        when(event.getDrops()).thenReturn(List.of(diamond, iron));

        new EntityDeathListener(recorder, support, ALL, INLINE).onEntityDeath(event);

        List<EventRecord> drops = recorder.records.stream()
                .filter(r -> r.event().equals("drop")).toList();
        assertThat(drops).hasSize(2);
        assertThat(drops).allSatisfy(r ->
                assertThat(r.source().playerName()).isEqualTo("Bob"));
        assertThat(((ItemDropRecord) drops.get(0)).target()).isEqualTo("DIAMOND");
        assertThat(((ItemDropRecord) drops.get(1)).target()).isEqualTo("IRON_INGOT");
    }

    @Test
    void dropSerializationDeferredToExecutorNotInline() {
        // The drop projection (getItemMeta + Adventure text + custom-data
        // render) is the per-item cost a JFR profile flagged on the main
        // thread. It must be handed to the serializer, while the victim's
        // death record (which carries the main-thread-only entity NBT) is
        // still recorded inline at event time.
        Player bob = mockPlayer(BOB, "Bob");
        when(bob.getKiller()).thenReturn(null);
        EntityDamageEvent fall = mock(EntityDamageEvent.class);
        when(fall.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        when(fall.getFinalDamage()).thenReturn(8.0);
        when(bob.getLastDamageCause()).thenReturn(fall);
        ItemStack diamond = mockStack(Material.DIAMOND, 2);
        ItemStack iron = mockStack(Material.IRON_INGOT, 5);
        EntityDeathEvent event = mockDeath(bob);
        when(event.getDrops()).thenReturn(List.of(diamond, iron));

        List<Runnable> deferred = new ArrayList<>();
        new EntityDeathListener(recorder, support, ALL, deferred::add).onEntityDeath(event);

        // The snapshot is taken synchronously, before any deferred task could
        // observe a mutated/consumed live stack.
        verify(diamond).clone();
        verify(iron).clone();
        // One deferred task per drop; only the death record is recorded inline.
        assertThat(deferred).hasSize(2);
        assertThat(recorder.records.stream().map(EventRecord::event).toList())
                .containsExactly("death");

        deferred.forEach(Runnable::run);

        List<EventRecord> drops = recorder.records.stream()
                .filter(r -> r.event().equals("drop")).toList();
        assertThat(drops).hasSize(2);
        assertThat(drops).allSatisfy(r ->
                assertThat(r.source().playerName()).isEqualTo("Bob"));
        assertThat(((ItemDropRecord) drops.get(0)).target()).isEqualTo("DIAMOND");
        assertThat(((ItemDropRecord) drops.get(1)).target()).isEqualTo("IRON_INGOT");
    }

    // -- #381: snapshot taken on the lethal hit, while the entity lives --

    private static final byte[] ALIVE_NBT = {1, 1, 1};
    private static final byte[] FORCED_NBT = {2, 2, 2};

    private UnsafeValues unsafeFor(LivingEntity victim) {
        UnsafeValues unsafe = mock(UnsafeValues.class);
        when(unsafe.serializeEntity(victim)).thenReturn(ALIVE_NBT);
        when(unsafe.serializeEntity(eq(victim), any(EntitySerializationFlag.class))).thenReturn(FORCED_NBT);
        return unsafe;
    }

    private static EntityDamageEvent hit(LivingEntity victim, double finalDamage) {
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getFinalDamage()).thenReturn(finalDamage);
        return event;
    }

    private EntityDeathRecord killedByAlice(EntityDeathListener listener, LivingEntity victim) {
        Player alice = mockPlayer(ALICE, "Alice");
        when(victim.getKiller()).thenReturn(alice);
        stubDamageByEntity(victim, alice, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 30.0);
        listener.onEntityDeath(mockDeath(victim));
        return (EntityDeathRecord) findEvent("death");
    }

    @Test
    void lethalHitSnapshotIsCarriedByTheDeathRecord() {
        LivingEntity horse = mockLiving(VICTIM, EntityType.HORSE);
        when(horse.getHealth()).thenReturn(20.0);
        UnsafeValues unsafe = unsafeFor(horse);
        EntityDeathListener listener = new EntityDeathListener(recorder, support, ALL, INLINE);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            listener.onLethalDamage(hit(horse, 5.0));
            verify(unsafe, never()).serializeEntity(horse);
            listener.onLethalDamage(hit(horse, 30.0));
            EntityDeathRecord death = killedByAlice(listener, horse);

            assertThat(death.entityNbt()).isEqualTo(Base64.getEncoder().encodeToString(ALIVE_NBT));
            verify(unsafe).serializeEntity(horse);
            verify(unsafe, never()).serializeEntity(eq(horse), any(EntitySerializationFlag.class));
            assertThat(death.rollbackEffect()).isEqualTo(new net.medievalrp.spyglass.api.rollback.RollbackEffect
                    .EntitySpawn(death.location(), "horse", death.entityNbt(), VICTIM.toString()));
        }
    }

    @Test
    void deathWithoutASeenLethalHitForcesASnapshotOfTheDyingEntity() {
        LivingEntity horse = mockLiving(VICTIM, EntityType.HORSE);
        UnsafeValues unsafe = unsafeFor(horse);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            EntityDeathRecord death = killedByAlice(new EntityDeathListener(recorder, support, ALL, INLINE), horse);
            assertThat(death.entityNbt()).isEqualTo(Base64.getEncoder().encodeToString(FORCED_NBT));
        }
    }

    @Test
    void staleSnapshotFromASurvivedHitIsNotUsed() {
        LivingEntity horse = mockLiving(VICTIM, EntityType.HORSE);
        when(horse.getHealth()).thenReturn(4.0);
        UnsafeValues unsafe = unsafeFor(horse);
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        EntityDeathListener listener = new EntityDeathListener(recorder, support, ALL, INLINE, clock::get);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            listener.onLethalDamage(hit(horse, 10.0)); // a totem saved it
            clock.addAndGet(EntityDeathListener.SNAPSHOT_TTL_NANOS + 1);
            EntityDeathRecord death = killedByAlice(listener, horse);
            assertThat(death.entityNbt()).isEqualTo(Base64.getEncoder().encodeToString(FORCED_NBT));
        }
    }

    @Test
    void playersAndHostileMobsAreNeverSnapshotted() {
        org.bukkit.entity.Zombie zombie = mock(org.bukkit.entity.Zombie.class);
        when(zombie.getUniqueId()).thenReturn(VICTIM);
        when(zombie.getType()).thenReturn(EntityType.ZOMBIE);
        stubLocation(zombie);
        when(zombie.getHealth()).thenReturn(2.0);
        Player bob = mockPlayer(BOB, "Bob");
        when(bob.getHealth()).thenReturn(2.0);
        UnsafeValues unsafe = mock(UnsafeValues.class);
        EntityDeathListener listener = new EntityDeathListener(recorder, support, ALL, INLINE);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            listener.onLethalDamage(hit(zombie, 20.0));
            listener.onLethalDamage(hit(bob, 20.0));
            EntityDeathRecord death = killedByAlice(listener, zombie);
            assertThat(death.entityNbt()).isNull();
        }
        org.mockito.Mockito.verifyNoInteractions(unsafe);
    }

    @Test
    void noSnapshotWorkWhenDeathIsNotLogged() {
        LivingEntity horse = mockLiving(VICTIM, EntityType.HORSE);
        when(horse.getHealth()).thenReturn(1.0);
        UnsafeValues unsafe = unsafeFor(horse);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            EntityDeathListener listener = new EntityDeathListener(recorder, support, Set.of("drop"), INLINE);
            listener.onLethalDamage(hit(horse, 20.0));
            listener.onEntityDeath(mockDeath(horse));
        }
        org.mockito.Mockito.verifyNoInteractions(unsafe);
    }

    // -- #389: equipment rides on getDrops() --

    @Test
    void saddleAndHorseArmorInTheDeathDropsAreRecordedOnceEach() {
        // On this Paper line every death-time drop - loot table, mob
        // equipment slots (saddle, body armour) and a horse's inventory -
        // goes through Entity.spawnAtLocation while LivingEntity
        // deathDropItems is collecting, so it is in getDrops() before the
        // event fires. One record per entry, nothing else.
        LivingEntity horse = mockLiving(VICTIM, EntityType.HORSE);
        EntityDamageEvent fall = mock(EntityDamageEvent.class);
        when(fall.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        when(horse.getLastDamageCause()).thenReturn(fall);
        EntityDeathEvent event = mockDeath(horse);
        List<ItemStack> drops = List.of(mockStack(Material.LEATHER, 1),
                mockStack(Material.SADDLE, 1), mockStack(Material.IRON_HORSE_ARMOR, 1));
        when(event.getDrops()).thenReturn(drops);

        new EntityDeathListener(recorder, support, ALL, INLINE).onEntityDeath(event);

        assertThat(recorder.records.stream().filter(r -> r.event().equals("drop"))
                .map(r -> ((ItemDropRecord) r).target()).toList())
                .containsExactly("LEATHER", "SADDLE", "IRON_HORSE_ARMOR");
    }

    private EventRecord findEvent(String name) {
        return recorder.records.stream()
                .filter(r -> r.event().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no record for event " + name
                        + " in " + recorder.records.stream().map(EventRecord::event).toList()));
    }

    private static Player mockPlayer(UUID id, String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.getType()).thenReturn(EntityType.PLAYER);
        stubLocation(player);
        return player;
    }

    private static LivingEntity mockLiving(UUID id, EntityType type) {
        LivingEntity entity = mock(LivingEntity.class);
        when(entity.getUniqueId()).thenReturn(id);
        when(entity.getType()).thenReturn(type);
        stubLocation(entity);
        return entity;
    }

    private static void stubLocation(LivingEntity entity) {
        World world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn("world");
        Location location = new Location(world, 10, 64, 20);
        when(entity.getLocation()).thenReturn(location);
        // Location holds the world weakly; stub getWorld() so Mockito keeps a
        // strong reference and a mid-test GC can't clear it (mirrors
        // ChatListenerTest's "World unloaded" fix).
        when(entity.getWorld()).thenReturn(world);
    }

    private static void stubDamageByEntity(LivingEntity victim, org.bukkit.entity.Entity damager,
                                           EntityDamageEvent.DamageCause cause, double finalDamage) {
        EntityDamageByEntityEvent dmg = mock(EntityDamageByEntityEvent.class);
        when(dmg.getCause()).thenReturn(cause);
        when(dmg.getDamager()).thenReturn(damager);
        when(dmg.getFinalDamage()).thenReturn(finalDamage);
        when(victim.getLastDamageCause()).thenReturn(dmg);
    }

    private static ItemStack mockStack(Material material, int amount) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        when(stack.getItemMeta()).thenReturn(null);
        // The listener clones each drop on the handling thread before the
        // off-main projection touches it, so the clone must serialize like
        // the live stack (mirrors ItemPickupListenerTest).
        ItemStack clone = mock(ItemStack.class);
        when(clone.getType()).thenReturn(material);
        when(clone.getAmount()).thenReturn(amount);
        when(clone.getItemMeta()).thenReturn(null);
        when(stack.clone()).thenReturn(clone);
        return stack;
    }

    private static EntityDeathEvent mockDeath(LivingEntity victim) {
        EntityDeathEvent event = mock(EntityDeathEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getDrops()).thenReturn(List.of());
        return event;
    }

    private static final class CapturingRecorder implements Recorder {
        final List<EventRecord> records = new java.util.ArrayList<>();

        @Override
        public void record(EventRecord record) {
            records.add(record);
        }

        @Override
        public AsyncRecorder.ShutdownReport shutdown(Duration timeout) {
            return new AsyncRecorder.ShutdownReport(records.size(), 0, 0);
        }

        @Override
        public boolean flush(Duration timeout) {
            return true;
        }
    }
}
