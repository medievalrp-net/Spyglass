package net.medievalrp.spyglass.plugin.listener;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.pipeline.AsyncRecorder;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockDependents;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.mockito.MockedStatic;

/**
 * Shared fixtures for listener tests that hand mocked blocks to code walking
 * {@code BlockDependents} / {@code MultiBlockPartners}: a world whose every
 * cell reads as stone (so no neighbour is an attachment), mutable mocked
 * blocks, and a capturing recorder.
 */
public final class TestBlocks {

    public static final UUID WORLD_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");

    private TestBlocks() {
    }

    /**
     * {@code Tag.*} constants initialise from the server registry on first
     * access and NPE in a plain JVM. Force that one-time init with
     * {@code Bukkit.getTag} stubbed to an empty tag (see BlockDependentsTest).
     */
    public static void initBukkitTags() {
        Tag<Material> emptyTag = new Tag<>() {
            @Override
            public boolean isTagged(Material item) {
                return false;
            }

            @Override
            public java.util.Set<Material> getValues() {
                return java.util.Set.of();
            }

            @Override
            public org.bukkit.NamespacedKey getKey() {
                return org.bukkit.NamespacedKey.minecraft("spyglass_test_empty");
            }
        };
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getTag(anyString(), any(), any())).thenAnswer(inv -> emptyTag);
            BlockDependents.styleOf(Material.STONE);
        }
    }

    /** A world where every probed cell is stone and every chunk is loaded. */
    public static World stoneWorld() {
        World world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn("world");
        when(world.getType(anyInt(), anyInt(), anyInt())).thenReturn(Material.STONE);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getMinHeight()).thenReturn(-64);
        return world;
    }

    /** A mocked block whose type can be changed later with {@link #setType}. */
    public static Block block(World world, Material type, int x, int y, int z) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getLocation()).thenReturn(new Location(world, x, y, z));
        setType(block, type);
        return block;
    }

    /** Point {@code block} at a new material (and a matching block data / state). */
    public static void setType(Block block, Material type) {
        BlockData data = data(type);
        BlockState state = mock(BlockState.class);
        when(state.getType()).thenReturn(type);
        when(state.getBlockData()).thenReturn(data);
        when(state.getBlock()).thenReturn(block);
        when(block.getType()).thenReturn(type);
        when(block.getBlockData()).thenReturn(data);
        when(block.getState()).thenReturn(state);
    }

    /** A block data mock of {@code type} whose string form is {@code minecraft:<type>}. */
    public static BlockData data(Material type) {
        BlockData data = mock(BlockData.class);
        when(data.getMaterial()).thenReturn(type);
        when(data.getAsString()).thenReturn("minecraft:" + type.name().toLowerCase(java.util.Locale.ROOT));
        return data;
    }

    public static RecordingSupport support() {
        return new RecordingSupport(Duration.parse("4w"), "test");
    }

    /** Collects every record handed to it. */
    public static final class CapturingRecorder implements Recorder {
        public final List<EventRecord> records = new ArrayList<>();

        @Override
        public synchronized void record(EventRecord record) {
            records.add(record);
        }

        @Override
        public boolean flush(Duration timeout) {
            return true;
        }

        @Override
        public AsyncRecorder.ShutdownReport shutdown(Duration timeout) {
            return null;
        }
    }
}
