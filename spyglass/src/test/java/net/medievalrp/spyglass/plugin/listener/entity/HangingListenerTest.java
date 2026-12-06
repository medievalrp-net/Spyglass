package net.medievalrp.spyglass.plugin.listener.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.AsyncRecorder;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.LeashHitch;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class HangingListenerTest {
    private static final UUID WORLD_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final byte[] NBT = {1, 2, 3};

    private final List<EventRecord> records = new ArrayList<>();
    private final List<Runnable> nextTick = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000L);
    private RecordingSupport support;
    private HangingListener listener;
    private MockedStatic<Bukkit> bukkit;
    private World world;

    @BeforeEach
    void setUp() {
        support = new RecordingSupport(new Duration(3600), "test");
        listener = new HangingListener(new Recorder() {
            @Override public void record(EventRecord record) { records.add(record); }
            @Override public AsyncRecorder.ShutdownReport shutdown(Duration timeout) {
                return new AsyncRecorder.ShutdownReport(0, 0, 0);
            }
            @Override public boolean flush(Duration timeout) { return true; }
        }, support, nextTick::add, clock::get);
        world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn("world");
        UnsafeValues unsafe = mock(UnsafeValues.class);
        when(unsafe.serializeEntity(any())).thenReturn(NBT);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void playerBreakingAPaintingRecordsOneRestorableBreak() {
        AtomicBoolean valid = new AtomicBoolean(true);
        Painting painting = hanging(Painting.class, EntityType.PAINTING, valid);
        Player alice = player();
        HangingBreakByEntityEvent event = breakBy(painting, alice, HangingBreakEvent.RemoveCause.ENTITY);

        listener.onBreak(event);
        listener.onBreak(event); // a second damage source in the same tick
        assertThat(records).as("nothing until the server removed it").isEmpty();
        valid.set(false);
        runNextTick();

        assertThat(records).hasSize(1);
        EntityLifecycleRecord record = (EntityLifecycleRecord) records.get(0);
        assertThat(record.event()).isEqualTo("hanging-break");
        assertThat(record.target()).isEqualTo("PAINTING");
        assertThat(record.entityType()).isEqualTo("painting");
        assertThat(record.entityId()).isEqualTo(painting.getUniqueId());
        assertThat(record.entityNbt()).isEqualTo(Base64.getEncoder().encodeToString(NBT));
        assertThat(record.source().playerName()).isEqualTo("Alice");
        assertThat(record.origin().kind()).isEqualTo(net.medievalrp.spyglass.api.event.Origin.player().kind());
        assertThat(record.rollbackEffect()).isEqualTo(new RollbackEffect.EntitySpawn(record.location(),
                "painting", record.entityNbt(), painting.getUniqueId().toString()));
    }

    @Test
    void projectileAndTntBreaksAreAttributedToWhoeverFiredOrLitThem() {
        Player alice = player();
        AtomicBoolean arrowValid = new AtomicBoolean(true);
        GlowItemFrame frame = hanging(GlowItemFrame.class, EntityType.GLOW_ITEM_FRAME, arrowValid);
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(alice);
        listener.onBreak(breakBy(frame, arrow, HangingBreakEvent.RemoveCause.ENTITY));

        AtomicBoolean tntValid = new AtomicBoolean(true);
        Painting painting = hanging(Painting.class, EntityType.PAINTING, tntValid);
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(alice);
        listener.onBreak(breakBy(painting, tnt, HangingBreakEvent.RemoveCause.EXPLOSION));

        arrowValid.set(false);
        tntValid.set(false);
        runNextTick();

        assertThat(records).hasSize(2).allSatisfy(r -> assertThat(r.source().playerName()).isEqualTo("Alice"));
        assertThat(((EntityLifecycleRecord) records.get(0)).target()).isEqualTo("GLOW_ITEM_FRAME");
        assertThat(records.get(1).origin().detail()).isEqualTo("hanging-explosion");
    }

    @Test
    void supportRemovedBreakIsAttributedToThePlayerWhoBrokeTheBlockWithinTheWindow() {
        AtomicBoolean valid = new AtomicBoolean(true);
        Painting painting = hanging(Painting.class, EntityType.PAINTING, valid);
        Source alice = support.playerSource(player());
        listener.remember(painting.getUniqueId(), alice);

        listener.onBreak(plainBreak(painting, HangingBreakEvent.RemoveCause.PHYSICS));
        valid.set(false);
        runNextTick();

        assertThat(records).hasSize(1);
        assertThat(records.get(0).source().playerName()).isEqualTo("Alice");
        assertThat(records.get(0).origin().detail()).isEqualTo("hanging-physics");
    }

    @Test
    void supportActorExpiresAndUnattributedPhysicsBreaksAreEnvironmental() {
        AtomicBoolean valid = new AtomicBoolean(true);
        Painting painting = hanging(Painting.class, EntityType.PAINTING, valid);
        listener.remember(painting.getUniqueId(), support.playerSource(player()));
        clock.addAndGet(HangingListener.SUPPORT_ACTOR_WINDOW_NANOS + 1);

        listener.onBreak(plainBreak(painting, HangingBreakEvent.RemoveCause.PHYSICS));
        valid.set(false);
        runNextTick();

        assertThat(records).hasSize(1);
        assertThat(records.get(0).source().playerName()).isNull();
        assertThat(records.get(0).source().description()).isEqualTo("physics");
    }

    @Test
    void breakThatDidNotRemoveTheEntityIsNotRecorded() {
        Painting painting = hanging(Painting.class, EntityType.PAINTING, new AtomicBoolean(true));
        listener.onBreak(plainBreak(painting, HangingBreakEvent.RemoveCause.EXPLOSION));
        runNextTick();
        assertThat(records).isEmpty();
    }

    @Test
    void leashKnotsAreIgnored() {
        LeashHitch knot = hanging(LeashHitch.class, EntityType.LEASH_KNOT, new AtomicBoolean(false));
        listener.onBreak(plainBreak(knot, HangingBreakEvent.RemoveCause.ENTITY));
        HangingPlaceEvent place = mock(HangingPlaceEvent.class);
        when(place.getEntity()).thenReturn(knot);
        listener.onPlace(place);
        assertThat(nextTick).isEmpty();
    }

    @Test
    void placementIsRecordedWithItsSnapshotOnceTheEntityIsInTheWorld() {
        AtomicBoolean valid = new AtomicBoolean(false);
        Painting painting = hanging(Painting.class, EntityType.PAINTING, valid);
        HangingPlaceEvent event = mock(HangingPlaceEvent.class);
        when(event.getEntity()).thenReturn(painting);
        Player alice = player();
        when(event.getPlayer()).thenReturn(alice);

        listener.onPlace(event);
        valid.set(true);
        runNextTick();

        EntityLifecycleRecord record = (EntityLifecycleRecord) records.get(0);
        assertThat(record.event()).isEqualTo("hanging-place");
        assertThat(record.source().playerName()).isEqualTo("Alice");
        assertThat(record.rollbackEffect()).isEqualTo(new RollbackEffect.EntityRemove(record.location(),
                "painting", painting.getUniqueId().toString()));
        assertThat(record.restoreEffect()).isInstanceOf(RollbackEffect.EntitySpawn.class);
    }

    @Test
    void supportBlocksAreTheBlocksDirectlyBehindTheEntity() {
        // A 2x1 painting on the south face of a wall at z=0 (it faces south,
        // its attached face points north into the wall).
        Hanging painting = mock(Hanging.class);
        when(painting.getAttachedFace()).thenReturn(BlockFace.NORTH);
        when(painting.getBoundingBox()).thenReturn(new BoundingBox(0, 64, 1, 2, 65, 1.0625));

        assertThat(HangingListener.hangsOn(painting, new BoundingBox(0, 64, 0, 1, 65, 1))).isTrue();
        assertThat(HangingListener.hangsOn(painting, new BoundingBox(1, 64, 0, 2, 65, 1))).isTrue();
        assertThat(HangingListener.hangsOn(painting, new BoundingBox(2, 64, 0, 3, 65, 1)))
                .as("the wall block beside it").isFalse();
        assertThat(HangingListener.hangsOn(painting, new BoundingBox(0, 63, 0, 1, 64, 1)))
                .as("the block below the support").isFalse();
        assertThat(HangingListener.hangsOn(painting, new BoundingBox(0, 64, 1, 1, 65, 2)))
                .as("the air block the painting occupies").isFalse();
    }

    private void runNextTick() {
        List<Runnable> tasks = new ArrayList<>(nextTick);
        nextTick.clear();
        tasks.forEach(Runnable::run);
    }

    private <T extends Hanging> T hanging(Class<T> kind, EntityType type, AtomicBoolean valid) {
        T entity = mock(kind);
        UUID id = UUID.randomUUID();
        when(entity.getUniqueId()).thenReturn(id);
        when(entity.getType()).thenReturn(type);
        when(entity.getLocation()).thenReturn(new Location(world, 4, 65, 1));
        when(entity.getWorld()).thenReturn(world);
        when(entity.isValid()).thenAnswer(inv -> valid.get());
        return entity;
    }

    private Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(ALICE);
        when(player.getName()).thenReturn("Alice");
        when(player.getType()).thenReturn(EntityType.PLAYER);
        return player;
    }

    private static HangingBreakByEntityEvent breakBy(Hanging entity, Entity remover, HangingBreakEvent.RemoveCause cause) {
        HangingBreakByEntityEvent event = mock(HangingBreakByEntityEvent.class);
        when(event.getEntity()).thenReturn(entity);
        when(event.getRemover()).thenReturn(remover);
        when(event.getCause()).thenReturn(cause);
        return event;
    }

    private static HangingBreakEvent plainBreak(Hanging entity, HangingBreakEvent.RemoveCause cause) {
        HangingBreakEvent event = mock(HangingBreakEvent.class);
        when(event.getEntity()).thenReturn(entity);
        when(event.getCause()).thenReturn(cause);
        return event;
    }
}
