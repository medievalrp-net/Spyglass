package net.medievalrp.spyglass.plugin.listener.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import net.medievalrp.spyglass.plugin.util.FallingBlockCascade;
import net.medievalrp.spyglass.plugin.util.FallingBlockTracker;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #398: sand knocked loose by an explosion (and by any other support loss)
 * is logged where it started and where it landed, with what sat on it, under
 * the cause of the fall.
 */
class FallingBlockExplosionTest {

    private final Map<String, Block> cells = new HashMap<>();
    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private World world;
    private FallingBlockLandListener listener;

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    @BeforeEach
    void setUp() {
        FallingBlockTracker.clear();
        world = mock(World.class);
        when(world.getUID()).thenReturn(TestBlocks.WORLD_ID);
        when(world.getName()).thenReturn("world");
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getType(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                at(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)).getType());
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                at(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        listener = new FallingBlockLandListener(recorder, TestBlocks.support());
    }

    @AfterEach
    void tearDown() {
        FallingBlockTracker.clear();
    }

    @Test
    void columnOverACraterFallsUnderTheExplosionWithTheTorchOnTop() {
        put(0, 64, 0, Material.STONE);              // blown away
        put(0, 65, 0, Material.SAND);               // blown away
        for (int y = 66; y <= 68; y++) {
            put(0, y, 0, Material.SAND);            // knocked loose
        }
        put(0, 69, 0, Material.TORCH);              // pops off the top
        put(0, 70, 0, Material.STONE);
        Source tnt = Source.entity(UUID.randomUUID(), "tnt");
        Origin origin = Origin.environment("entity-explode:tnt");
        List<Block> destroyed = List.of(at(0, 64, 0), at(0, 65, 0));

        List<Block> logged = new ArrayList<>();
        FallingBlockCascade.collectLoose(destroyed, destroyed, logged, tnt, origin, b -> b);

        assertThat(logged).extracting(Block::getY).containsExactly(66, 67, 68, 69);
        assertThat(FallingBlockTracker.isTracked(TestBlocks.WORLD_ID, 0, 66, 0)).isTrue();
        assertThat(FallingBlockTracker.isTracked(TestBlocks.WORLD_ID, 0, 69, 0))
                .as("the torch does not fall").isFalse();

        // The cascade already logged these cells: their fall start adds nothing.
        listener.onFallStart(at(0, 66, 0));
        assertThat(recorder.records).isEmpty();

        // The sand from y=66 lands in the crater at y=64: a place under TNT.
        put(0, 64, 0, Material.AIR);
        listener.onEntityChangeBlock(landing(0, 66, 0, 0, 64, 0, Material.SAND));
        BlockPlaceRecord place = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(place.location().y()).isEqualTo(64);
        assertThat(place.source()).isEqualTo(tnt);
        assertThat(place.origin()).isEqualTo(origin);
        assertThat(place.originalBlock().material()).isEqualTo(Material.AIR);
    }

    @Test
    void fallWithNothingBehindItIsLoggedUnderGravityAndItsLandingToo() {
        put(3, 65, 3, Material.GRAVEL);
        put(3, 66, 3, Material.SHORT_GRASS);

        listener.onFallStart(at(3, 65, 3));

        assertThat(recorder.records).hasSize(2);
        assertThat(recorder.records).allSatisfy(r -> {
            assertThat(r).isInstanceOf(BlockBreakRecord.class);
            assertThat(r.source().description()).isEqualTo("gravity");
        });
        assertThat(((BlockBreakRecord) recorder.records.get(1)).originalBlock().material())
                .isEqualTo(Material.SHORT_GRASS);
        assertThat(FallingBlockTracker.isTracked(TestBlocks.WORLD_ID, 3, 65, 3)).isTrue();

        listener.onEntityChangeBlock(landing(3, 65, 3, 3, 60, 3, Material.GRAVEL));
        EventRecord landed = recorder.records.get(2);
        assertThat(landed).isInstanceOf(BlockPlaceRecord.class);
        assertThat(landed.source().description()).isEqualTo("gravity");
    }

    // ---- fixtures ---------------------------------------------------------

    private EntityChangeBlockEvent landing(int ox, int oy, int oz, int x, int y, int z, Material type) {
        FallingBlock entity = mock(FallingBlock.class);
        when(entity.getOrigin()).thenReturn(new Location(world, ox, oy, oz));
        BlockData data = TestBlocks.data(type);
        when(data.clone()).thenReturn(data); // the event hands out a copy
        return new EntityChangeBlockEvent(entity, at(x, y, z), data);
    }

    private Block at(int x, int y, int z) {
        return cells.computeIfAbsent(x + "," + y + "," + z, k -> {
            Block block = TestBlocks.block(world, Material.AIR, x, y, z);
            when(block.getRelative(any(BlockFace.class))).thenAnswer(inv -> {
                BlockFace face = inv.getArgument(0);
                return at(x + face.getModX(), y + face.getModY(), z + face.getModZ());
            });
            return block;
        });
    }

    private void put(int x, int y, int z, Material type) {
        TestBlocks.setType(at(x, y, z), type);
    }
}
