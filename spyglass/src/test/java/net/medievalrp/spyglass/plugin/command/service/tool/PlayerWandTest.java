package net.medievalrp.spyglass.plugin.command.service.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import net.medievalrp.spyglass.api.query.QueryRequest;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.command.service.PlayerToolService;
import net.medievalrp.spyglass.plugin.command.service.SearchService;
import net.medievalrp.spyglass.plugin.command.service.ToolService;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** What a click with the /sg ptool wand looks up (#402). */
class PlayerWandTest {

    private static final byte STAFF = 1;

    private final SearchService search = mock(SearchService.class);
    private final ToolService tool = mock(ToolService.class);
    private final Player player = mock(Player.class);
    private final PlayerInventory inventory = mock(PlayerInventory.class);
    private final Block block = mock(Block.class);
    private WandInteractListener listener;

    @BeforeEach
    void setup() {
        SpyglassConfig config = mock(SpyglassConfig.class);
        when(config.limits()).thenReturn(new SpyglassConfig.Limits(
                250, 1_000, 50, 4_000, Duration.parse("30s"), 40L));
        when(config.tool()).thenReturn(new SpyglassConfig.Tool(
                Material.GLOWSTONE, Duration.parse("26w")));
        listener = new WandInteractListener(tool, search, config);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getName()).thenReturn("world");
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(block.getType()).thenReturn(Material.CHEST);
        when(block.getLocation()).thenReturn(new Location(world, 1, 64, 2));
        when(block.getRelative(any(BlockFace.class))).thenReturn(block);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    }

    private static ItemStack wand(byte kind) {
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        when(data.has(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(true);
        when(data.get(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(kind);
        return item;
    }

    private void click(Player who, Action action, byte kind) {
        ItemStack item = wand(kind);
        PlayerInteractEvent event = mock(PlayerInteractEvent.class);
        when(event.getPlayer()).thenReturn(who);
        when(event.getItem()).thenReturn(item);
        when(event.getClickedBlock()).thenReturn(block);
        when(event.getBlockFace()).thenReturn(BlockFace.UP);
        when(event.getAction()).thenReturn(action);
        when(event.getHand()).thenReturn(EquipmentSlot.HAND);
        listener.onInteract(event);
    }

    private void breakBlock() {
        ItemStack item = wand(ToolService.PLAYER_WAND);
        when(inventory.getItemInMainHand()).thenReturn(item);
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getBlock()).thenReturn(block);
        listener.onBreak(event);
    }

    private void placeBlock() {
        ItemStack item = wand(ToolService.PLAYER_WAND);
        BlockPlaceEvent event = mock(BlockPlaceEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItemInHand()).thenReturn(item);
        when(event.getBlock()).thenReturn(block);
        when(event.getBlockAgainst()).thenReturn(block);
        listener.onPlace(event);
    }

    private void assertOneLimitedQuery() {
        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(search).executePlayerRequest(any(), request.capture());
        verify(search, never()).executeRequest(any(), any());
        // Top level, so it is ANDed with the block and time predicates.
        assertThat(request.getValue().predicates())
                .contains(new QueryPredicate.In("event", PlayerToolService.VISIBLE_EVENTS));
    }

    private void staffWithInspectionOn() {
        when(player.hasPermission(anyString())).thenReturn(true);
        when(tool.isActive(any())).thenReturn(true);
    }

    @Test
    void leftClickIsLimitedToVisibleEventsEvenForStaff() {
        staffWithInspectionOn();
        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        assertOneLimitedQuery();
    }

    @Test
    void rightClickIsLimitedToVisibleEventsEvenForStaff() {
        staffWithInspectionOn();
        click(player, Action.RIGHT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        assertOneLimitedQuery();
    }

    @Test
    void breakingIsLimitedToVisibleEventsEvenForStaff() {
        staffWithInspectionOn();
        breakBlock();
        assertOneLimitedQuery();
    }

    @Test
    void placingIsLimitedToVisibleEventsEvenForStaff() {
        staffWithInspectionOn();
        placeBlock();
        assertOneLimitedQuery();
    }

    @Test
    void theToolPermissionAloneIsEnough() {
        when(player.hasPermission(PlayerToolService.PERMISSION)).thenReturn(true);
        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        assertOneLimitedQuery();
    }

    @Test
    void noPermissionMeansNoQuery() {
        // Someone else's wand, or one kept after the permission was removed.
        when(player.hasPermission("spyglass.tool")).thenReturn(true);
        when(tool.isActive(any())).thenReturn(true);
        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        click(player, Action.RIGHT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        breakBlock();
        placeBlock();
        verifyNoInteractions(search);
    }

    @Test
    void aStaffWandIsNoUseWithOnlyThePlayerPermission() {
        when(player.hasPermission(PlayerToolService.PERMISSION)).thenReturn(true);
        when(tool.isActive(any())).thenReturn(true);
        click(player, Action.LEFT_CLICK_BLOCK, STAFF);
        verifyNoInteractions(search);
    }

    @Test
    void theStaffWandKeepsItsFullQuery() {
        staffWithInspectionOn();
        click(player, Action.LEFT_CLICK_BLOCK, STAFF);

        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(search).executeRequest(any(), request.capture());
        verify(search, never()).executePlayerRequest(any(), any());
        assertThat(request.getValue().predicates())
                .noneMatch(p -> p instanceof QueryPredicate.In in && "event".equals(in.field()));
    }

    @Test
    void lookupsAreLimitedToOnePerHalfSecondPerPlayer() throws Exception {
        when(player.hasPermission(PlayerToolService.PERMISSION)).thenReturn(true);
        Player other = mock(Player.class);
        when(other.hasPermission(PlayerToolService.PERMISSION)).thenReturn(true);

        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        breakBlock();
        verify(search, times(1)).executePlayerRequest(any(), any());

        click(other, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        verify(search, times(2)).executePlayerRequest(any(), any());

        Thread.sleep(550);
        click(player, Action.LEFT_CLICK_BLOCK, ToolService.PLAYER_WAND);
        verify(search, times(3)).executePlayerRequest(any(), any());
    }

    @Test
    void droppingThePlayerWandRemovesItButLeavesStaffInspectionOn() {
        ItemStack item = wand(ToolService.PLAYER_WAND);
        Item dropped = mock(Item.class);
        PlayerDropItemEvent event = mock(PlayerDropItemEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItemDrop()).thenReturn(dropped);
        when(dropped.getItemStack()).thenReturn(item);

        listener.onDrop(event);

        verify(dropped).remove();
        verifyNoInteractions(tool);
    }
}
