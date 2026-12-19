package net.medievalrp.spyglass.plugin.listener.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Fire burning one half of a door drops the other half through physics,
 * without a BurnEvent of its own. Both halves must be recorded, or a
 * rollback restores a lone half that falls apart (#400).
 */
class BlockBurnListenerTest {

    @BeforeAll
    static void tags() {
        TestBlocks.initBukkitTags();
    }

    private static void door(Block block, Bisected.Half half) {
        Door data = mock(Door.class);
        when(data.getMaterial()).thenReturn(Material.OAK_DOOR);
        when(data.getHalf()).thenReturn(half);
        when(data.getAsString()).thenReturn("minecraft:oak_door[half=" + half.name().toLowerCase() + "]");
        when(block.getBlockData()).thenReturn(data);
        when(block.getState().getBlockData()).thenReturn(data);
    }

    @Test
    void burningOneDoorHalfRecordsBothHalves() {
        World world = TestBlocks.stoneWorld();
        Block lower = TestBlocks.block(world, Material.OAK_DOOR, 10, 64, 10);
        Block upper = TestBlocks.block(world, Material.OAK_DOOR, 10, 65, 10);
        door(lower, Bisected.Half.BOTTOM);
        door(upper, Bisected.Half.TOP);
        when(lower.getRelative(BlockFace.UP)).thenReturn(upper);
        when(upper.getRelative(BlockFace.DOWN)).thenReturn(lower);

        TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
        BlockBurnListener listener = new BlockBurnListener(recorder, TestBlocks.support(), mock(JavaPlugin.class));
        listener.onBlockBurn(new BlockBurnEvent(lower, null));

        List<EventRecord> records = recorder.records;
        assertThat(records).hasSize(2).allMatch(r -> r instanceof BlockBreakRecord);
        assertThat(records).extracting(r -> r.location().y()).containsExactlyInAnyOrder(64, 65);
    }

    @Test
    void anOrdinaryBurnedBlockRecordsOnlyItself() {
        World world = TestBlocks.stoneWorld();
        Block plank = TestBlocks.block(world, Material.OAK_PLANKS, 10, 64, 10);

        TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
        BlockBurnListener listener = new BlockBurnListener(recorder, TestBlocks.support(), mock(JavaPlugin.class));
        listener.onBlockBurn(new BlockBurnEvent(plank, null));

        assertThat(recorder.records).hasSize(1);
    }
}
