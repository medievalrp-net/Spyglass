package net.medievalrp.spyglass.plugin.command.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockUseRecord;
import net.medievalrp.spyglass.api.event.ContainerDepositRecord;
import net.medievalrp.spyglass.api.event.ContainerWithdrawRecord;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.event.EventCatalog;
import net.medievalrp.spyglass.plugin.command.service.tool.ToolStateStore;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/** The /sg ptool item and its event allowlist (#402). */
class PlayerToolServiceTest {

    private static final byte STAFF = 1;

    private static ItemStack wand(byte kind) {
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.getType()).thenReturn(Material.GLOWSTONE);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        when(data.has(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(true);
        when(data.get(ToolService.WAND_KEY, PersistentDataType.BYTE)).thenReturn(kind);
        return item;
    }

    private static Player playerHolding(ItemStack... items) {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack[] contents = new ItemStack[41];
        System.arraycopy(items, 0, contents, 0, items.length);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(contents);
        when(inventory.getItemInMainHand()).thenReturn(contents[0]);
        when(inventory.getItem(anyInt())).thenAnswer(call -> contents[call.<Integer>getArgument(0)]);
        when(inventory.firstEmpty()).thenReturn(items.length);
        return player;
    }

    private static PlayerToolService service() {
        return new PlayerToolService(() -> Material.GLOWSTONE);
    }

    @Test
    void everyVisibleEventExistsAndIsStoredAsABlockContainerOrDecorationRecord() {
        assertThat(PlayerToolService.VISIBLE_EVENTS).doesNotHaveDuplicates()
                .allSatisfy(event -> assertThat(EventCatalog.recordTypes()).containsKey(event));
        // Listed by what is allowed, so join, quit, chat, command, teleport,
        // death, hit, custom and any later record type all fail here.
        assertThat(PlayerToolService.VISIBLE_EVENTS)
                .allSatisfy(event -> assertThat(EventCatalog.recordClassOf(event)).isIn(Set.of(
                        BlockBreakRecord.class, BlockPlaceRecord.class, BlockUseRecord.class,
                        ContainerDepositRecord.class, ContainerWithdrawRecord.class,
                        EntityLifecycleRecord.class)));
    }

    @Test
    void consoleCannotTakeTheTool() {
        CommandSender sender = mock(CommandSender.class);
        List<Component> messages = ServiceTestSupport.captureMessages(sender);

        service().toggle(sender);

        assertThat(ServiceTestSupport.plainTexts(messages))
                .anyMatch(line -> line.contains("non-players"));
    }

    @Test
    void togglingOnGivesAnItemTaggedAsThePlayerWand() {
        Player player = playerHolding();
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.getPersistentDataContainer()).thenReturn(data);

        try (var stacks = mockConstruction(ItemStack.class,
                (stack, context) -> when(stack.getItemMeta()).thenReturn(meta))) {
            service().toggle(player);

            verify(data).set(ToolService.WAND_KEY, PersistentDataType.BYTE, ToolService.PLAYER_WAND);
            verify(player.getInventory()).addItem(stacks.constructed().get(0));
        }
    }

    @Test
    void togglingOffRemovesOnlyPlayerWands() {
        ItemStack cursor = wand(ToolService.PLAYER_WAND);
        Player player = playerHolding(
                wand(STAFF), wand(ToolService.PLAYER_WAND), mock(ItemStack.class));
        when(player.getItemOnCursor()).thenReturn(cursor);

        service().toggle(player);

        PlayerInventory inventory = player.getInventory();
        verify(inventory).setItem(1, null);
        verify(inventory, never()).setItem(eq(0), any());
        verify(inventory, never()).setItem(eq(2), any());
        verify(inventory, never()).addItem(any());
        verify(player).setItemOnCursor(null);
    }

    @Test
    void aStaffWandDoesNotCountAsThePlayerTool() {
        ItemStack cursor = wand(STAFF);
        Player player = playerHolding(wand(STAFF));
        when(player.getItemOnCursor()).thenReturn(cursor);
        when(player.getInventory().firstEmpty()).thenReturn(-1);
        List<Component> messages = ServiceTestSupport.captureMessages(player);

        service().toggle(player);

        verify(player.getInventory(), never()).setItem(anyInt(), any());
        verify(player, never()).setItemOnCursor(any());
        assertThat(ServiceTestSupport.plainTexts(messages))
                .anyMatch(line -> line.contains("Make room"));
    }

    @Test
    void theStaffToolIgnoresThePlayerWand() {
        ItemStack playerWand = wand(ToolService.PLAYER_WAND);
        Player player = playerHolding(playerWand);
        when(player.getItemOnCursor()).thenReturn(playerWand);
        ToolStateStore store = mock(ToolStateStore.class);
        when(store.loadActive()).thenReturn(List.of());
        ToolService.WandHandout handout = mock(ToolService.WandHandout.class);

        // Holding only the player wand, turning inspection on hands out a staff one.
        new ToolService(store, Material.GLOWSTONE, handout).toggle(player);
        verify(handout).give(player, Material.GLOWSTONE);

        // Turning it off leaves the player wand where it is.
        ToolService.WandHandout.bukkit().take(player, Material.GLOWSTONE);
        verify(player.getInventory(), never()).setItem(anyInt(), any());
        verify(player, never()).setItemOnCursor(any());
    }
}
