package net.medievalrp.spyglass.plugin.listener.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.CustomRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.PistonMoveReaction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Piston coalescing (#384): a cell is settled once it has been quiet, and a
 * record is written only if its material differs from before the first move;
 * a clock nets to nothing, destroyed blocks are recorded, and a per-chunk cap
 * stops logging with one flood marker.
 */
class PistonListenerTest {

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final World world = TestBlocks.stoneWorld();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicReference<SpyglassConfig.Pistons> settings =
            new AtomicReference<>(new SpyglassConfig.Pistons(100, Duration.parse("5s")));

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    private PistonListener listener(String... enabled) {
        Set<String> events = new HashSet<>(List.of(enabled.length == 0
                ? new String[] {"piston", "piston-flood"} : enabled));
        return new PistonListener(recorder, TestBlocks.support(), Runnable::run, events, settings::get, clock::get);
    }

    /** A movable block at (x, 64, 0) with its destination one cell east. */
    private Block movable(Material type, int x) {
        Block block = TestBlocks.block(world, type, x, 64, 0);
        when(block.getPistonMoveReaction()).thenReturn(PistonMoveReaction.MOVE);
        return block;
    }

    @Test
    void aSinglePushIsRecordedOnceTheCellsGoQuiet() {
        PistonListener listener = listener();
        Block gold = movable(Material.GOLD_BLOCK, 0);
        Block next = TestBlocks.block(world, Material.AIR, 1, 64, 0);
        when(gold.getRelative(BlockFace.EAST)).thenReturn(next);

        listener.onMove(List.of(gold), BlockFace.EAST);
        // The move happens: head where the gold was, gold one cell on.
        TestBlocks.setType(gold, Material.PISTON_HEAD);
        TestBlocks.setType(next, Material.GOLD_BLOCK);

        clock.addAndGet(2_000L);
        listener.flush(false);
        assertThat(recorder.records).as("not quiet yet").isEmpty();

        clock.addAndGet(4_000L);
        listener.flush(false);
        assertThat(recorder.records).hasSize(2);
        assertThat(listener.pendingCells()).isZero();

        BlockPlaceRecord vacated = byX(0);
        assertThat(vacated.event()).isEqualTo("piston");
        assertThat(vacated.target()).isEqualTo("GOLD_BLOCK");
        assertThat(vacated.originalBlock().material()).isEqualTo(Material.GOLD_BLOCK);
        assertThat(vacated.newBlock().material()).isEqualTo(Material.PISTON_HEAD);
        assertThat(vacated.source().description()).isEqualTo("piston");
        BlockPlaceRecord filled = byX(1);
        assertThat(filled.originalBlock().isAir()).isTrue();
        assertThat(filled.newBlock().material()).isEqualTo(Material.GOLD_BLOCK);
    }

    @Test
    void aClockThatEndsWhereItStartedWritesNothing() {
        PistonListener listener = listener();
        Block a = movable(Material.DIAMOND_BLOCK, 0);
        Block b = movable(Material.AIR, 1);
        when(a.getRelative(BlockFace.EAST)).thenReturn(b);
        when(b.getRelative(BlockFace.WEST)).thenReturn(a);

        for (int stroke = 0; stroke < 50; stroke++) {
            listener.onMove(List.of(a), BlockFace.EAST);      // push
            TestBlocks.setType(a, Material.PISTON_HEAD);
            TestBlocks.setType(b, Material.DIAMOND_BLOCK);
            clock.addAndGet(500L);
            listener.flush(false);
            listener.onMove(List.of(b), BlockFace.WEST);      // sticky pull
            TestBlocks.setType(b, Material.AIR);
            TestBlocks.setType(a, Material.DIAMOND_BLOCK);
            clock.addAndGet(500L);
            listener.flush(false);
        }
        clock.addAndGet(10_000L);
        listener.flush(false);

        assertThat(recorder.records).isEmpty();
        assertThat(listener.pendingCells()).isZero();
    }

    @Test
    void aBlockThePistonDestroysIsRecorded() {
        PistonListener listener = listener();
        Block torch = TestBlocks.block(world, Material.TORCH, 0, 64, 0);
        when(torch.getPistonMoveReaction()).thenReturn(PistonMoveReaction.BREAK);

        listener.onMove(List.of(torch), BlockFace.EAST);
        TestBlocks.setType(torch, Material.PISTON_HEAD);
        clock.addAndGet(6_000L);
        listener.flush(false);

        assertThat(recorder.records).hasSize(1);
        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.target()).isEqualTo("TORCH");
        assertThat(record.originalBlock().material()).isEqualTo(Material.TORCH);
    }

    @Test
    void theChunkCapStopsLoggingAndWritesOneFloodMarker() {
        settings.set(new SpyglassConfig.Pistons(3, Duration.parse("5s")));
        PistonListener listener = listener();
        List<Block> blocks = new ArrayList<>();
        for (int x = 0; x < 6; x++) {
            Block block = TestBlocks.block(world, Material.POPPY, x, 64, 0);
            when(block.getPistonMoveReaction()).thenReturn(PistonMoveReaction.BREAK);
            blocks.add(block);
        }
        listener.onMove(blocks, BlockFace.EAST);
        blocks.forEach(block -> TestBlocks.setType(block, Material.AIR));
        clock.addAndGet(6_000L);
        listener.flush(false);

        long pistonRecords = recorder.records.stream().filter(r -> r.event().equals("piston")).count();
        List<EventRecord> markers = recorder.records.stream()
                .filter(r -> r.event().equals("piston-flood")).toList();
        assertThat(pistonRecords).isEqualTo(3);
        assertThat(markers).hasSize(1);
        assertThat(((CustomRecord) markers.get(0)).target()).isEqualTo("chunk 0,0");

        // Inside the same minute the flooded chunk is not even tracked.
        Block later = TestBlocks.block(world, Material.POPPY, 9, 64, 0);
        when(later.getPistonMoveReaction()).thenReturn(PistonMoveReaction.BREAK);
        listener.onMove(List.of(later), BlockFace.EAST);
        assertThat(listener.pendingCells()).isZero();

        // A minute later logging resumes.
        clock.addAndGet(61_000L);
        listener.flush(false);
        listener.onMove(List.of(later), BlockFace.EAST);
        assertThat(listener.pendingCells()).isEqualTo(1);
    }

    @Test
    void flushAllSettlesEverythingImmediately() {
        PistonListener listener = listener();
        Block torch = TestBlocks.block(world, Material.TORCH, 0, 64, 0);
        when(torch.getPistonMoveReaction()).thenReturn(PistonMoveReaction.BREAK);

        listener.onMove(List.of(torch), BlockFace.EAST);
        TestBlocks.setType(torch, Material.AIR);
        listener.flushAll(); // plugin disable, no waiting for quiet

        assertThat(recorder.records).hasSize(1);
    }

    @Test
    void disabledPistonEventTracksNothing() {
        PistonListener listener = listener("piston-flood");
        Block torch = TestBlocks.block(world, Material.TORCH, 0, 64, 0);
        when(torch.getPistonMoveReaction()).thenReturn(PistonMoveReaction.BREAK);

        listener.onMove(List.of(torch), BlockFace.EAST);

        assertThat(listener.pendingCells()).isZero();
    }

    @Test
    void pistonHeadsAndMovingPistonsCountAsAir() {
        assertThat(PistonListener.normalize(Material.PISTON_HEAD)).isEqualTo(Material.AIR);
        assertThat(PistonListener.normalize(Material.MOVING_PISTON)).isEqualTo(Material.AIR);
        assertThat(PistonListener.normalize(Material.CAVE_AIR)).isEqualTo(Material.AIR);
        assertThat(PistonListener.normalize(Material.STONE)).isEqualTo(Material.STONE);
    }

    private BlockPlaceRecord byX(int x) {
        return recorder.records.stream()
                .map(BlockPlaceRecord.class::cast)
                .filter(r -> r.location().x() == x)
                .findFirst().orElseThrow();
    }
}
