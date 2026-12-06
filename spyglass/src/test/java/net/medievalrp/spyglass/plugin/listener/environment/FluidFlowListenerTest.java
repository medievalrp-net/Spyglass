package net.medievalrp.spyglass.plugin.listener.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Flow destruction (#380): only a flow into a non-air, non-fluid block that
 * really disappears is recorded, as a rollbackable {@code flow} break,
 * attributed to the player who poured the source when it can be traced along
 * the flow, else to the fluid.
 */
class FluidFlowListenerTest {

    private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final World world = TestBlocks.stoneWorld();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final FluidFlowListener listener =
            new FluidFlowListener(recorder, TestBlocks.support(), Runnable::run, clock::get);

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    @Test
    void flowIntoAirOrFluidDoesNothingBeyondATypeRead() {
        Block water = TestBlocks.block(world, Material.WATER, 0, 64, 0);
        Block air = TestBlocks.block(world, Material.AIR, 1, 64, 0);
        Block flowing = TestBlocks.block(world, Material.WATER, 2, 64, 0);

        listener.onFlow(flow(water, air));
        listener.onFlow(flow(water, flowing));
        listener.drain();

        assertThat(recorder.records).isEmpty();
        verify(air, never()).getBlockData();
        verify(water, never()).getBlockData();
    }

    @Test
    void waterWashingAwayATorchRecordsAFlowBreak() {
        Block water = TestBlocks.block(world, Material.WATER, 0, 64, 0);
        Block torch = TestBlocks.block(world, Material.TORCH, 1, 64, 0);

        listener.onFlow(flow(water, torch));
        assertThat(recorder.records).isEmpty(); // recorded at tick end, once it happened
        TestBlocks.setType(torch, Material.WATER);
        listener.drain();

        assertThat(recorder.records).hasSize(1);
        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("flow");
        assertThat(record.target()).isEqualTo("TORCH");
        assertThat(record.originalBlock().material()).isEqualTo(Material.TORCH);
        assertThat(record.newBlock().material()).isEqualTo(Material.WATER);
        assertThat(record.source().description()).isEqualTo("water");
        assertThat(record.origin().kind()).isEqualTo(Origin.ENVIRONMENT);
        assertThat(record.origin().detail()).isEqualTo("flow:water");
    }

    @Test
    void aBlockThatSurvivesIsNotRecorded() {
        Block lava = TestBlocks.block(world, Material.LAVA, 0, 64, 0);
        Block flower = TestBlocks.block(world, Material.POPPY, 1, 64, 0);

        listener.onFlow(flow(lava, flower));
        listener.drain(); // a later plugin cancelled, the poppy is still there

        assertThat(recorder.records).isEmpty();
    }

    @Test
    void waterloggableTargetsAndDragonEggsAreIgnored() {
        Block water = TestBlocks.block(world, Material.WATER, 0, 64, 0);
        Block stairs = TestBlocks.block(world, Material.OAK_STAIRS, 1, 64, 0);
        Stairs stairsData = mock(Stairs.class);
        when(stairsData.getMaterial()).thenReturn(Material.OAK_STAIRS);
        when(stairs.getBlockData()).thenReturn(stairsData);
        listener.onFlow(flow(water, stairs));

        Block egg = TestBlocks.block(world, Material.DRAGON_EGG, 5, 64, 0);
        Block torch = TestBlocks.block(world, Material.TORCH, 6, 64, 0);
        listener.onFlow(flow(egg, torch));

        TestBlocks.setType(torch, Material.AIR);
        listener.drain();
        assertThat(recorder.records).isEmpty();
    }

    @Test
    void aPouredSourceCarriesThePlayerAlongTheFlow() {
        Block source = TestBlocks.block(world, Material.LAVA, 0, 64, 0);
        Block middle = TestBlocks.block(world, Material.AIR, 1, 64, 0);
        Block torch = TestBlocks.block(world, Material.REDSTONE_WIRE, 2, 64, 0);
        listener.onBucketEmpty(pour(source));

        listener.onFlow(flow(source, middle));   // into air: propagates ownership only
        TestBlocks.setType(middle, Material.LAVA);
        listener.onFlow(flow(middle, torch));    // destroys the redstone
        TestBlocks.setType(torch, Material.LAVA);
        listener.drain();

        assertThat(recorder.records).hasSize(1);
        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.source().playerId()).isEqualTo(PLAYER_ID);
        assertThat(record.source().playerName()).isEqualTo("Alice");
        assertThat(record.origin().detail()).isEqualTo("flow:lava");
    }

    @Test
    void ownershipExpiresAfterTheTtl() {
        Block source = TestBlocks.block(world, Material.WATER, 0, 64, 0);
        listener.onBucketEmpty(pour(source));
        assertThat(listener.ownedCells()).isEqualTo(1);

        clock.addAndGet(FluidFlowListener.OWNER_TTL_MS + 60_000L);
        listener.purgeOwners();

        assertThat(listener.ownedCells()).isZero();
    }

    // ── fixtures ─────────────────────────────────────────────────

    private static BlockFromToEvent flow(Block from, Block to) {
        BlockFromToEvent event = mock(BlockFromToEvent.class);
        when(event.getBlock()).thenReturn(from);
        when(event.getToBlock()).thenReturn(to);
        when(event.getFace()).thenReturn(BlockFace.EAST);
        return event;
    }

    private static PlayerBucketEmptyEvent pour(Block block) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_ID);
        when(player.getName()).thenReturn("Alice");
        PlayerBucketEmptyEvent event = mock(PlayerBucketEmptyEvent.class);
        when(event.getBucket()).thenReturn(Material.LAVA_BUCKET);
        when(event.getBlock()).thenReturn(block);
        when(event.getPlayer()).thenReturn(player);
        return event;
    }
}
