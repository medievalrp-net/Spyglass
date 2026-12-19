package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** #400: fire still burning where a rollback restores blocks is put out first. */
class FireSweepTest {

    private final Map<String, Material> types = new HashMap<>();
    private final Map<String, Block> blocks = new HashMap<>();
    private World world;

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(world.getType(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                types.getOrDefault(key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)), Material.AIR));
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
            int x = inv.getArgument(0);
            int y = inv.getArgument(1);
            int z = inv.getArgument(2);
            return blocks.computeIfAbsent(key(x, y, z), k -> {
                Block block = mock(Block.class);
                org.mockito.Mockito.doAnswer(set -> {
                    types.put(k, set.getArgument(0));
                    return null;
                }).when(block).setType(org.mockito.ArgumentMatchers.any(Material.class),
                        org.mockito.ArgumentMatchers.anyBoolean());
                return block;
            });
        });
    }

    @Test
    void removesFireInsideTheAreaAndAgainstItsOutsideFaces() {
        types.put(key(5, 65, 5), Material.FIRE);       // inside, on burned planks
        types.put(key(5, 64, 5), Material.OAK_PLANKS);
        types.put(key(-1, 65, 3), Material.FIRE);      // one block outside the area
        types.put(key(-3, 65, 3), Material.FIRE);      // two blocks outside: left alone

        int removed = FireSweep.extinguish(world, 0, 64, 0, 10, 70, 10);

        assertThat(removed).isEqualTo(2);
        assertThat(types.get(key(5, 65, 5))).isEqualTo(Material.AIR);
        assertThat(types.get(key(-1, 65, 3))).isEqualTo(Material.AIR);
        assertThat(types.get(key(-3, 65, 3))).isEqualTo(Material.FIRE);
    }

    @Test
    void keepsFireplacesAndSoulFire() {
        types.put(key(2, 65, 2), Material.FIRE);
        types.put(key(2, 64, 2), Material.NETHERRACK);
        types.put(key(3, 65, 3), Material.SOUL_FIRE);

        assertThat(FireSweep.extinguish(world, 0, 64, 0, 10, 70, 10)).isZero();
        assertThat(types.get(key(2, 65, 2))).isEqualTo(Material.FIRE);
        assertThat(types.get(key(3, 65, 3))).isEqualTo(Material.SOUL_FIRE);
    }

    @Test
    void skipsUnloadedChunksAndOversizedAreas() {
        types.put(key(20, 65, 20), Material.FIRE);
        when(world.isChunkLoaded(1, 1)).thenReturn(false);
        assertThat(FireSweep.extinguish(world, 16, 64, 16, 30, 70, 30)).isZero();

        types.put(key(5, 65, 5), Material.FIRE);
        assertThat(FireSweep.extinguish(world, 0, -64, 0, 4000, 300, 4000)).isZero();
        verify(world, never()).getBlockAt(5, 65, 5);
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }
}
