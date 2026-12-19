package net.medievalrp.spyglass.plugin.listener.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import net.medievalrp.spyglass.plugin.util.PlayerSourceMetadata;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * #400: spread fire is filed under the same cause as the blocks it burns, so
 * the query that rolls the burns back removes the fire as well.
 */
class BlockIgniteListenerTest {

    private static final UUID ARSONIST = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final JavaPlugin plugin = mock(JavaPlugin.class);
    private MockedStatic<Bukkit> bukkit;
    private BlockIgniteListener listener;
    private World world;

    @BeforeEach
    void setUp() {
        org.bukkit.block.data.BlockData fire = TestBlocks.data(Material.FIRE);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.createBlockData(Material.FIRE)).thenReturn(fire);
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("Arsonist");
        bukkit.when(() -> Bukkit.getOfflinePlayer(ARSONIST)).thenReturn(offline);
        world = TestBlocks.stoneWorld();
        listener = new BlockIgniteListener(recorder, TestBlocks.support(), plugin);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void untracedSpreadIsFiledUnderFireLikeItsBurns() {
        Block target = TestBlocks.block(world, Material.AIR, 0, 65, 0);
        Block from = TestBlocks.block(world, Material.FIRE, 1, 65, 0);
        when(from.getMetadata(anyString())).thenReturn(List.of());

        listener.onBlockIgnite(new BlockIgniteEvent(target, BlockIgniteEvent.IgniteCause.SPREAD, from));

        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("ignite");
        assertThat(record.source().description()).as("c:fire matches it").isEqualTo("fire");
        assertThat(record.origin().detail()).isEqualTo("fire-spread");
        // Rolling it back puts the air back, i.e. removes the fire.
        assertThat(((RollbackEffect.BlockReplace) record.rollbackEffect()).replacement().material())
                .isEqualTo(Material.AIR);
    }

    @Test
    void spreadFromAnArsonistsFireIsFiledUnderTheArsonistAndPassesTheTagOn() {
        Block target = TestBlocks.block(world, Material.AIR, 0, 65, 0);
        Block from = TestBlocks.block(world, Material.FIRE, 1, 65, 0);
        MetadataValue tag = mock(MetadataValue.class);
        when(tag.getOwningPlugin()).thenReturn(plugin);
        when(tag.asString()).thenReturn(ARSONIST.toString());
        when(from.getMetadata(PlayerSourceMetadata.KEY)).thenReturn(List.of(tag));

        listener.onBlockIgnite(new BlockIgniteEvent(target, BlockIgniteEvent.IgniteCause.SPREAD, from));

        Source source = recorder.records.get(0).source();
        assertThat(source.playerId()).isEqualTo(ARSONIST);
        assertThat(source.playerName()).isEqualTo("Arsonist");
        verify(target).setMetadata(eq(PlayerSourceMetadata.KEY), any());
    }
}
