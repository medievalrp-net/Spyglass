package net.medievalrp.spyglass.plugin.listener.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Dispenser;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** #397: fluid a dispenser pours or scoops rolls back like a player's bucket. */
class DispenserBucketListenerTest {

    private static final UUID LOADER = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final Plugin plugin = mock(Plugin.class);
    private final List<Source> flowOwners = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;
    private DispenserBucketListener listener;
    private World world;
    private Block dispenser;
    private Block target;

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("Loader");
        bukkit.when(() -> Bukkit.getOfflinePlayer(LOADER)).thenReturn(offline);
        world = TestBlocks.stoneWorld();
        target = TestBlocks.block(world, Material.AIR, 0, 64, 0);
        dispenser = TestBlocks.block(world, Material.DISPENSER, 0, 65, 0);
        Dispenser facing = mock(Dispenser.class);
        when(facing.getFacing()).thenReturn(BlockFace.DOWN);
        when(facing.getMaterial()).thenReturn(Material.DISPENSER);
        when(dispenser.getBlockData()).thenReturn(facing);
        when(dispenser.getRelative(BlockFace.DOWN)).thenReturn(target);
        when(dispenser.getMetadata(anyString())).thenReturn(List.of());
        listener = new DispenserBucketListener(recorder, TestBlocks.support(), Runnable::run,
                Set.of("bucket-empty", "bucket-fill"), plugin,
                (BlockLocation location, Source source) -> flowOwners.add(source));
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void pouredLavaIsABucketEmptyThatRollsBackToTheOldBlock() {
        listener.onDispense(dispense(Material.LAVA_BUCKET));
        TestBlocks.setType(target, Material.LAVA);
        listener.drain();

        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("bucket-empty");
        assertThat(record.target()).isEqualTo("LAVA");
        assertThat(record.source().description()).isEqualTo("dispenser");
        assertThat(record.origin().detail()).isEqualTo("dispenser");
        assertThat(((RollbackEffect.BlockReplace) record.rollbackEffect()).replacement().material())
                .as("the rollback removes the lava").isEqualTo(Material.AIR);
        assertThat(flowOwners).as("no player behind it").isEmpty();
    }

    @Test
    void scoopedWaterIsABucketFillThatPutsTheSourceBack() {
        TestBlocks.setType(target, Material.WATER);
        listener.onDispense(dispense(Material.BUCKET));
        TestBlocks.setType(target, Material.AIR);
        listener.drain();

        BlockBreakRecord record = (BlockBreakRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("bucket-fill");
        assertThat(((RollbackEffect.BlockReplace) record.rollbackEffect()).replacement().material())
                .isEqualTo(Material.WATER);
    }

    @Test
    void aDispenseThatChangedNothingIsNotRecorded() {
        listener.onDispense(dispense(Material.WATER_BUCKET)); // evaporated, refused, ...
        listener.drain();
        listener.onDispense(dispense(Material.ARROW));
        assertThat(recorder.records).isEmpty();
        assertThat(listener.pendingCount()).isZero();
    }

    @Test
    void thePlayerWhoLoadedTheDispenserIsCreditedAndOwnsTheFlow() {
        MetadataValue tag = mock(MetadataValue.class);
        when(tag.getOwningPlugin()).thenReturn(plugin);
        when(tag.asString()).thenReturn(LOADER.toString());
        when(dispenser.getMetadata(DispenserBucketListener.LOADER_KEY)).thenReturn(List.of(tag));

        listener.onDispense(dispense(Material.WATER_BUCKET));
        TestBlocks.setType(target, Material.WATER);
        listener.drain();

        assertThat(recorder.records.get(0).source().playerId()).isEqualTo(LOADER);
        assertThat(flowOwners).extracting(Source::playerId).containsExactly(LOADER);
    }

    @Test
    void closingADispenserWithMoreBucketsTagsTheLoader() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(LOADER);
        Inventory inventory = mock(Inventory.class);
        org.bukkit.block.Dispenser holder = mock(org.bukkit.block.Dispenser.class);
        when(inventory.getHolder(false)).thenReturn(holder);
        when(inventory.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        when(world.getBlockAt(any(Location.class))).thenReturn(dispenser);
        when(inventory.getContents()).thenReturn(new ItemStack[]{});
        InventoryView view = mock(InventoryView.class);
        when(view.getPlayer()).thenReturn(player);
        when(view.getTopInventory()).thenReturn(inventory);

        listener.onOpen(new InventoryOpenEvent(view));
        ItemStack lava = mock(ItemStack.class);
        when(lava.getType()).thenReturn(Material.LAVA_BUCKET);
        when(lava.getAmount()).thenReturn(1);
        when(inventory.getContents()).thenReturn(new ItemStack[]{lava});
        listener.onClose(new InventoryCloseEvent(view));

        verify(dispenser).setMetadata(eq(DispenserBucketListener.LOADER_KEY), any());
    }

    @Test
    void filledBucketsPourAndEmptyOnesScoop() {
        assertThat(DispenserBucketListener.eventFor(Material.LAVA_BUCKET)).isEqualTo("bucket-empty");
        assertThat(DispenserBucketListener.eventFor(Material.POWDER_SNOW_BUCKET)).isEqualTo("bucket-empty");
        assertThat(DispenserBucketListener.eventFor(Material.AXOLOTL_BUCKET)).isEqualTo("bucket-empty");
        assertThat(DispenserBucketListener.eventFor(Material.BUCKET)).isEqualTo("bucket-fill");
        assertThat(DispenserBucketListener.eventFor(Material.MILK_BUCKET)).isNull();
        assertThat(DispenserBucketListener.eventFor(Material.TNT)).isNull();
    }

    private BlockDispenseEvent dispense(Material item) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(item);
        when(stack.clone()).thenReturn(stack); // getItem() hands out a copy
        return new BlockDispenseEvent(dispenser, stack, new Vector());
    }
}
