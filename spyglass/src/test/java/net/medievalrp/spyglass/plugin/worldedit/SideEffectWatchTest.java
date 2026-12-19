package net.medievalrp.spyglass.plugin.worldedit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.type.Bed;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #401: a WorldEdit write knocks out a neighbour through WorldEdit's own
 * side effects (the bed head whose partner side is the replaced wall), and
 * the neighbour has no setBlock of its own. The watch must turn that into a
 * record with the neighbour's real before state, exactly once.
 */
class SideEffectWatchTest {

    private static final Instant T = Instant.parse("2026-12-19T12:00:00Z");

    private final Map<String, Block> cells = new HashMap<>();
    private World world;

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        when(world.getUID()).thenReturn(TestBlocks.WORLD_ID);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getType(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                at(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)).getType());
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                at(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
    }

    @Test
    void bedHeadWhosePartnerSideIsTheReplacedWallIsRecordedWhenItVanishes() {
        // The checker's bed (#401): facing north, but the head was set one
        // block SOUTH of the foot, so its partner side is the wall at z=1.
        Block wall = put(0, 64, 1, Material.COBBLESTONE);
        Block head = bed(0, 64, 0, Bed.Part.HEAD, BlockFace.NORTH);
        bed(0, 64, -1, Bed.Part.FOOT, BlockFace.NORTH);
        SideEffectWatch watch = new SideEffectWatch(world);

        // //replace cobblestone glass writes the wall; vanilla shape updates
        // then remove the head without WorldEdit writing it.
        watch.watchAround(0, 64, 1, T);
        TestBlocks.setType(wall, Material.GLASS);
        TestBlocks.setType(head, Material.AIR);

        List<SideEffectWatch.Change> changes = watch.resolve();
        assertThat(changes).hasSize(1);
        SideEffectWatch.Change change = changes.get(0);
        assertThat(change.z()).isZero();
        assertThat(change.before().type()).isEqualTo(Material.RED_BED);
        assertThat(change.after().getMaterial()).isEqualTo(Material.AIR);
        assertThat(change.occurred()).isEqualTo(T);
        assertThat(watch.resolve()).as("resolved once").isEmpty();
    }

    @Test
    void halfRemovedBeforeWorldEditReachesItIsClaimedWithItsRealBefore() {
        // A well-formed bed cleared foot first: the head goes with the foot,
        // and WorldEdit's own write of the head then sees air.
        Block foot = bed(0, 64, 0, Bed.Part.FOOT, BlockFace.NORTH);
        Block head = bed(0, 64, -1, Bed.Part.HEAD, BlockFace.NORTH);
        SideEffectWatch watch = new SideEffectWatch(world);

        watch.watchAround(0, 64, 0, T);
        TestBlocks.setType(foot, Material.AIR);
        TestBlocks.setType(head, Material.AIR);

        SideEffectWatch.Change claimed = watch.claim(0, 64, -1);
        assertThat(claimed).isNotNull();
        assertThat(claimed.before().type()).isEqualTo(Material.RED_BED);
        assertThat(watch.resolve()).as("claimed cells are not reported twice").isEmpty();
    }

    @Test
    void neighbourWorldEditWritesItselfWhileIntactIsLeftToWorldEdit() {
        put(0, 64, 1, Material.COBBLESTONE);
        bed(0, 64, 0, Bed.Part.HEAD, BlockFace.NORTH);
        SideEffectWatch watch = new SideEffectWatch(world);

        watch.watchAround(0, 64, 1, T);
        assertThat(watch.size()).isEqualTo(1);
        // Still a bed when WorldEdit gets to it: its own record has the before.
        assertThat(watch.claim(0, 64, 0)).isNull();
        assertThat(watch.resolve()).isEmpty();
    }

    @Test
    void unchangedNeighboursAndPlainBlocksProduceNothing() {
        put(0, 64, 1, Material.COBBLESTONE);
        put(0, 64, 0, Material.STONE);
        bed(5, 64, 5, Bed.Part.HEAD, BlockFace.NORTH);
        SideEffectWatch watch = new SideEffectWatch(world);

        watch.watchAround(0, 64, 1, T);
        assertThat(watch.size()).isZero();
        assertThat(watch.resolve()).isEmpty();
    }

    @Test
    void pairMaterialsAreBedsDoorsAndTallPlants() {
        assertThat(SideEffectWatch.isPair(Material.RED_BED)).isTrue();
        assertThat(SideEffectWatch.isPair(Material.OAK_DOOR)).isTrue();
        assertThat(SideEffectWatch.isPair(Material.SUNFLOWER)).isTrue();
        assertThat(SideEffectWatch.isPair(Material.OAK_TRAPDOOR)).isFalse();
        assertThat(SideEffectWatch.isPair(Material.STONE)).isFalse();
    }

    // ---- fake world -------------------------------------------------------

    private Block at(int x, int y, int z) {
        return cells.computeIfAbsent(x + "," + y + "," + z, k -> newBlock(x, y, z, Material.AIR));
    }

    private Block put(int x, int y, int z, Material type) {
        Block block = at(x, y, z);
        TestBlocks.setType(block, type);
        return block;
    }

    private Block bed(int x, int y, int z, Bed.Part part, BlockFace facing) {
        Block block = put(x, y, z, Material.RED_BED);
        Bed data = mock(Bed.class);
        when(data.getMaterial()).thenReturn(Material.RED_BED);
        when(data.getPart()).thenReturn(part);
        when(data.getFacing()).thenReturn(facing);
        when(data.getAsString()).thenReturn("minecraft:red_bed[facing=" + facing.name().toLowerCase()
                + ",part=" + part.name().toLowerCase() + "]");
        when(block.getBlockData()).thenReturn(data);
        BlockState state = block.getState();
        when(state.getBlockData()).thenReturn(data);
        return block;
    }

    private Block newBlock(int x, int y, int z, Material type) {
        Block block = TestBlocks.block(world, type, x, y, z);
        when(block.getRelative(any(BlockFace.class))).thenAnswer(inv -> {
            BlockFace face = inv.getArgument(0);
            return at(x + face.getModX(), y + face.getModY(), z + face.getModZ());
        });
        return block;
    }
}
