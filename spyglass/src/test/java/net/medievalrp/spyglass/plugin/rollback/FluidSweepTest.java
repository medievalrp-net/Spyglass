package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #397: when a rollback removes a poured water or lava source, the flow it
 * fed is drained before the washed-away blocks come back, so it cannot wash
 * them away again. Sources, waterlogged blocks and other fluids stay.
 */
class FluidSweepTest {

    private final Map<String, Material> types = new HashMap<>();
    private final Map<String, Integer> levels = new HashMap<>();
    private World world;

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(world.getType(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                types.getOrDefault(key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)), Material.AIR));
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
            String k = key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
            Block block = mock(Block.class);
            Material type = types.getOrDefault(k, Material.AIR);
            BlockData data;
            if (type == Material.WATER || type == Material.LAVA) {
                Levelled levelled = mock(Levelled.class);
                when(levelled.getLevel()).thenReturn(levels.getOrDefault(k, 0));
                data = levelled;
            } else {
                data = mock(BlockData.class);
            }
            when(data.getMaterial()).thenReturn(type);
            when(block.getBlockData()).thenReturn(data);
            doAnswer(set -> {
                types.put(k, set.getArgument(0));
                return null;
            }).when(block).setType(any(Material.class), anyBoolean());
            return block;
        });
    }

    @Test
    void removingAPouredSourceDrainsItsFlowButNothingElse() {
        fluid(5, 66, 5, Material.WATER, 0);          // the dispensed source
        fluid(5, 65, 5, Material.WATER, 8);          // falling water below it
        fluid(6, 64, 5, Material.WATER, 3);          // flowing water over the garden
        fluid(0, 63, 0, Material.WATER, 0);          // the garden's own source
        fluid(9, 64, 9, Material.LAVA, 2);           // unrelated lava flow
        types.put(key(7, 64, 5), Material.OAK_STAIRS); // waterlogged stairs are not water

        BlockColumns cols = new BlockColumns(16);
        cols.add(5, 66, 5, cols.intern("minecraft:air"), -1);       // rollback removes the source
        cols.add(6, 64, 6, cols.intern("minecraft:wheat[age=7]"), -1); // restores a washed-away crop

        int removed = FluidSweep.drain(world, cols, 0, 63, 0, 10, 70, 10);

        assertThat(removed).isEqualTo(2);
        assertThat(types.get(key(5, 65, 5))).isEqualTo(Material.AIR);
        assertThat(types.get(key(6, 64, 5))).isEqualTo(Material.AIR);
        assertThat(types.get(key(5, 66, 5))).as("the source is the rollback's own write").isEqualTo(Material.WATER);
        assertThat(types.get(key(0, 63, 0))).as("other sources stay").isEqualTo(Material.WATER);
        assertThat(types.get(key(9, 64, 9))).as("other fluids stay").isEqualTo(Material.LAVA);
        assertThat(types.get(key(7, 64, 5))).isEqualTo(Material.OAK_STAIRS);
    }

    @Test
    void nothingIsDrainedWhenTheWindowRemovesNoSource() {
        fluid(5, 65, 5, Material.WATER, 3);
        fluid(5, 66, 5, Material.WATER, 0);
        BlockColumns cols = new BlockColumns(16);
        cols.add(5, 66, 5, cols.intern("minecraft:water[level=0]"), -1); // writes the fluid back
        cols.add(4, 64, 4, cols.intern("minecraft:stone"), -1);

        assertThat(FluidSweep.drain(world, cols, 0, 63, 0, 10, 70, 10)).isZero();
        assertThat(types.get(key(5, 65, 5))).isEqualTo(Material.WATER);
    }

    @Test
    void oversizedAreasAreLeftToDrainOnTheirOwn() {
        fluid(5, 66, 5, Material.WATER, 0);
        fluid(5, 65, 5, Material.WATER, 8);
        BlockColumns cols = new BlockColumns(16);
        cols.add(5, 66, 5, cols.intern("minecraft:air"), -1);

        assertThat(FluidSweep.drain(world, cols, 0, -64, 0, 4000, 300, 4000)).isZero();
        assertThat(types.get(key(5, 65, 5))).isEqualTo(Material.WATER);
    }

    private void fluid(int x, int y, int z, Material type, int level) {
        types.put(key(x, y, z), type);
        levels.put(key(x, y, z), level);
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }
}
