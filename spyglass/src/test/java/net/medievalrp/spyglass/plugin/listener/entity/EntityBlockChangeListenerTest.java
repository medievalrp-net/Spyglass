package net.medievalrp.spyglass.plugin.listener.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import net.medievalrp.spyglass.plugin.listener.entity.EntityBlockChangeListener.Kind;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Entity block changes (#377): mob and player-tool edits become rollbackable
 * {@code break} / {@code place} records with before/after snapshots, attributed
 * to the player when one is responsible and to the mob otherwise; paths owned
 * by other listeners and state-only changes record nothing.
 */
class EntityBlockChangeListenerTest {

    private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final World world = TestBlocks.stoneWorld();

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    private EntityBlockChangeListener listener(String... enabled) {
        return new EntityBlockChangeListener(recorder, TestBlocks.support(), Runnable::run,
                new HashSet<>(List.of(enabled)));
    }

    @Test
    void endermanPickupIsABreakAttributedToTheEnderman() {
        Block block = TestBlocks.block(world, Material.GRASS_BLOCK, 1, 64, 2);
        Enderman enderman = mock(Enderman.class);
        when(enderman.getType()).thenReturn(EntityType.ENDERMAN);
        UUID mobId = UUID.randomUUID();
        when(enderman.getUniqueId()).thenReturn(mobId);

        listener("break", "place").onEntityChangeBlock(change(enderman, block, Material.AIR));

        assertThat(recorder.records).hasSize(1);
        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("break");
        assertThat(record.target()).isEqualTo("GRASS_BLOCK");
        assertThat(record.originalBlock().material()).isEqualTo(Material.GRASS_BLOCK);
        assertThat(record.newBlock().isAir()).isTrue();
        assertThat(record.source().entityId()).isEqualTo(mobId);
        assertThat(record.source().entityType()).isEqualTo("enderman");
        assertThat(record.origin().kind()).isEqualTo(Origin.ENVIRONMENT);
        assertThat(record.origin().detail()).isEqualTo("entity-change:enderman");
        assertThat(record.location().x()).isEqualTo(1);
    }

    @Test
    void playerStrippingALogIsAPlaceAttributedToThePlayer() {
        Block block = TestBlocks.block(world, Material.OAK_LOG, 0, 70, 0);

        listener("break", "place").onEntityChangeBlock(change(player(), block, Material.STRIPPED_OAK_LOG));

        assertThat(recorder.records).hasSize(1);
        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("place");
        assertThat(record.target()).isEqualTo("STRIPPED_OAK_LOG");
        assertThat(record.originalBlock().material()).isEqualTo(Material.OAK_LOG);
        assertThat(record.newBlock().material()).isEqualTo(Material.STRIPPED_OAK_LOG);
        assertThat(record.newBlock().blockData()).isEqualTo("minecraft:stripped_oak_log");
        assertThat(record.source().playerId()).isEqualTo(PLAYER_ID);
        assertThat(record.origin().kind()).isEqualTo(Origin.PLAYER);
    }

    @Test
    void playerTramplingFarmlandIsABreak() {
        Block block = TestBlocks.block(world, Material.FARMLAND, 0, 63, 0);

        listener("break", "place").onEntityChangeBlock(change(player(), block, Material.DIRT));

        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.target()).isEqualTo("FARMLAND");
        assertThat(record.newBlock().material()).isEqualTo(Material.DIRT);
        assertThat(record.source().playerName()).isEqualTo("Alice");
    }

    @Test
    void stateOnlyChangesAreSkipped() {
        // Lit redstone ore, a tilting dripleaf, a composter level: same material.
        Block block = TestBlocks.block(world, Material.REDSTONE_ORE, 0, 10, 0);

        listener("break", "place").onEntityChangeBlock(change(player(), block, Material.REDSTONE_ORE));

        assertThat(recorder.records).isEmpty();
    }

    @Test
    void fallingBlocksDoorBreaksAndBrushingBelongToOtherListeners() {
        EntityBlockChangeListener listener = listener("break", "place");
        Block sand = TestBlocks.block(world, Material.SAND, 0, 70, 0);
        listener.onEntityChangeBlock(change(mock(FallingBlock.class), sand, Material.AIR));

        Block door = TestBlocks.block(world, Material.OAK_DOOR, 0, 64, 0);
        org.bukkit.block.data.BlockData air = TestBlocks.data(Material.AIR);
        EntityBreakDoorEvent doorEvent = mock(EntityBreakDoorEvent.class);
        when(doorEvent.getEntity()).thenReturn(mock(Zombie.class));
        when(doorEvent.getBlock()).thenReturn(door);
        when(doorEvent.getBlockData()).thenReturn(air);
        listener.onEntityChangeBlock(doorEvent);

        Block suspicious = TestBlocks.block(world, Material.SUSPICIOUS_SAND, 0, 40, 0);
        listener.onEntityChangeBlock(change(player(), suspicious, Material.SAND));

        assertThat(recorder.records).isEmpty();
    }

    @Test
    void playerShotProjectileIsAttributedToTheShooter() {
        Player shooter = player();
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(shooter);
        when(arrow.getType()).thenReturn(EntityType.ARROW);
        Block pot = TestBlocks.block(world, Material.DECORATED_POT, 0, 64, 0);

        listener("break", "place").onEntityChangeBlock(change(arrow, pot, Material.AIR));

        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.source().playerId()).isEqualTo(PLAYER_ID);
        assertThat(record.origin().detail()).isEqualTo("entity-change:arrow");
    }

    @Test
    void eachToggleGatesItsOwnRecords() {
        Block log = TestBlocks.block(world, Material.OAK_LOG, 0, 70, 0);
        EntityBlockChangeListener breakOnly = listener("break");

        breakOnly.onEntityChangeBlock(change(player(), log, Material.STRIPPED_OAK_LOG));
        assertThat(recorder.records).isEmpty();

        Block grass = TestBlocks.block(world, Material.SHORT_GRASS, 1, 70, 0);
        breakOnly.onEntityChangeBlock(change(player(), grass, Material.AIR));
        assertThat(recorder.records).hasSize(1);
    }

    @Test
    void classifyMatchesTheDocumentedShapes() {
        assertThat(EntityBlockChangeListener.classify(Material.STONE, Material.AIR, false)).isEqualTo(Kind.BREAK);
        assertThat(EntityBlockChangeListener.classify(Material.AIR, Material.GRASS_BLOCK, false)).isEqualTo(Kind.PLACE);
        assertThat(EntityBlockChangeListener.classify(Material.GRASS_BLOCK, Material.DIRT, false)).isEqualTo(Kind.BREAK);
        assertThat(EntityBlockChangeListener.classify(Material.STONE, Material.INFESTED_STONE, false)).isEqualTo(Kind.BREAK);
        assertThat(EntityBlockChangeListener.classify(Material.DIRT, Material.FARMLAND, true)).isEqualTo(Kind.PLACE);
        assertThat(EntityBlockChangeListener.classify(Material.GRASS_BLOCK, Material.DIRT_PATH, true)).isEqualTo(Kind.PLACE);
        assertThat(EntityBlockChangeListener.classify(Material.FARMLAND, Material.DIRT, true)).isEqualTo(Kind.BREAK);
    }

    @Test
    void trampledTurtleEggIsRecordedAtTickEndOnlyWhenItChanged() {
        EntityBlockChangeListener listener = listener("break", "place");
        Block egg = TestBlocks.block(world, Material.TURTLE_EGG, 5, 64, 5);
        Zombie zombie = mock(Zombie.class);
        when(zombie.getType()).thenReturn(EntityType.ZOMBIE);
        when(zombie.getUniqueId()).thenReturn(UUID.randomUUID());
        EntityInteractEvent event = mock(EntityInteractEvent.class);
        when(event.getBlock()).thenReturn(egg);
        when(event.getEntity()).thenReturn(zombie);

        // The roll left the egg alone: nothing.
        listener.onEntityInteract(event);
        listener.drainEggs();
        assertThat(recorder.records).isEmpty();

        // The zombie broke it.
        listener.onEntityInteract(event);
        TestBlocks.setType(egg, Material.AIR);
        listener.drainEggs();

        assertThat(recorder.records).hasSize(1);
        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.target()).isEqualTo("TURTLE_EGG");
        assertThat(record.newBlock().isAir()).isTrue();
        assertThat(record.source().entityType()).isEqualTo("zombie");
    }

    @Test
    void playerTramplingATurtleEggIsAttributedToThePlayer() {
        EntityBlockChangeListener listener = listener("break", "place");
        Block egg = TestBlocks.block(world, Material.TURTLE_EGG, 5, 64, 5);
        PlayerInteractEvent event = mock(PlayerInteractEvent.class);
        when(event.getAction()).thenReturn(Action.PHYSICAL);
        when(event.getClickedBlock()).thenReturn(egg);
        Player player = player();
        when(event.getPlayer()).thenReturn(player);

        listener.onPlayerTrample(event);
        TestBlocks.setType(egg, Material.AIR);
        listener.drainEggs();

        assertThat(recorder.records).hasSize(1);
        assertThat(recorder.records.get(0).source().playerId()).isEqualTo(PLAYER_ID);
    }

    // ── fixtures ─────────────────────────────────────────────────

    private static EntityChangeBlockEvent change(org.bukkit.entity.Entity entity, Block block, Material to) {
        EntityChangeBlockEvent event = mock(EntityChangeBlockEvent.class);
        org.bukkit.block.data.BlockData toData = TestBlocks.data(to);
        when(event.getEntity()).thenReturn(entity);
        when(event.getBlock()).thenReturn(block);
        when(event.getBlockData()).thenReturn(toData);
        when(event.getTo()).thenReturn(to);
        return event;
    }

    private static Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_ID);
        when(player.getName()).thenReturn("Alice");
        when(player.getType()).thenReturn(EntityType.PLAYER);
        return player;
    }
}
