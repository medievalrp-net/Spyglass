package net.medievalrp.spyglass.plugin.command.service.tool;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.medievalrp.spyglass.api.query.Flag;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import net.medievalrp.spyglass.api.query.QueryRequest;
import net.medievalrp.spyglass.api.query.Sort;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.api.util.Duration;
import net.medievalrp.spyglass.plugin.command.param.RadiusParam;
import net.medievalrp.spyglass.plugin.command.render.Feedback;
import net.medievalrp.spyglass.plugin.command.service.PlayerToolService;
import net.medievalrp.spyglass.plugin.command.service.SearchService;
import net.medievalrp.spyglass.plugin.command.service.ToolService;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import org.bukkit.Location;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class WandInteractListener implements Listener {

    private final ToolService tool;
    private final SearchService search;
    private volatile SpyglassConfig config;
    private static final long PLAYER_QUERY_INTERVAL_NANOS = 500_000_000L;
    // Main thread only; weak so a player who leaves is forgotten.
    private final Map<Player, Long> lastPlayerQuery = new WeakHashMap<>();


    public WandInteractListener(ToolService tool, SearchService search, SpyglassConfig config) {
        this.tool = tool;
        this.search = search;
        this.config = config;
        // tool.lookback, default 26w. The old hardcoded 7d silently hid
        // older history and read as "Spyglass cannot roll this back" (#271).

    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!isHoldingWand(event.getItem())) {
            return;
        }
        event.setCancelled(true);
        event.setUseItemInHand(Event.Result.DENY);
        Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            denyAndSync(event, player, block);
            if (event.getHand() == EquipmentSlot.HAND) inspect(player, event.getItem(), block.getLocation());
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            Block target = block.getRelative(event.getBlockFace());
            denyAndSync(event, player, block, target);
            if (event.getHand() == EquipmentSlot.HAND) inspect(player, event.getItem(), target.getLocation());
        }
    }

    private void denyAndSync(PlayerInteractEvent event, Player player, Block... blocks) {
        event.setCancelled(true);
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        // Paper's prediction places the wand client-side before the server cancels;
        // re-send the true block state so the client's ghost block disappears.
        for (Block block : blocks) {
            player.sendBlockChange(block.getLocation(), block.getBlockData());
        }
        player.updateInventory();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (!isHoldingWand(player.getInventory().getItemInMainHand())) {
            return;
        }
        event.setCancelled(true);
        Block block = event.getBlock();
        player.sendBlockChange(block.getLocation(), block.getBlockData());
        inspect(player, player.getInventory().getItemInMainHand(), block.getLocation());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (!isHoldingWand(event.getItemInHand())) {
            return;
        }
        event.setCancelled(true);
        Block placed = event.getBlock();
        Block against = event.getBlockAgainst();
        player.sendBlockChange(placed.getLocation(), placed.getBlockData());
        player.sendBlockChange(against.getLocation(), against.getBlockData());
        player.updateInventory();
        inspect(player, event.getItemInHand(), placed.getLocation());
    }

    private boolean isHoldingWand(ItemStack stack) {
        return net.medievalrp.spyglass.plugin.command.service.ToolService.WandHandout.isWandItem(stack);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityInteract(org.bukkit.event.player.PlayerInteractEntityEvent event) {
        ItemStack item = event.getHand() == EquipmentSlot.OFF_HAND
                ? event.getPlayer().getInventory().getItemInOffHand()
                : event.getPlayer().getInventory().getItemInMainHand();
        if (isHoldingWand(item)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCook(org.bukkit.event.block.BlockCookEvent event) {
        if (isHoldingWand(event.getSource())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(org.bukkit.event.player.PlayerDropItemEvent event) {
        if (event.isCancelled() || !isHoldingWand(event.getItemDrop().getItemStack())) return;
        // Do not cancel: Bukkit would put the tool back in the player's hand.
        boolean playerWand = ToolService.WandHandout.isPlayerWand(event.getItemDrop().getItemStack());
        event.getItemDrop().remove();
        if (playerWand) {
            event.getPlayer().sendMessage(Feedback.toolOk("Put away the Spyglass player tool."));
            return;
        }
        tool.deactivate(event.getPlayer());
    }

    // Death/container drops must not feed a wand to item-consuming mobs (such
    // as sulfur cubes, whose stored block does not retain the item's PDC).
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemSpawn(org.bukkit.event.entity.ItemSpawnEvent event) {
        if (isHoldingWand(event.getEntity().getItemStack())) event.setCancelled(true);
    }

    // Conversion stations must never consume a tagged wand as an ordinary item.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(org.bukkit.event.inventory.InventoryMoveItemEvent event) {
        if (isHoldingWand(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        // Inventory-window throws must reach PlayerDropItemEvent, just like Q in-world.
        var action = event.getAction();
        if (action == org.bukkit.event.inventory.InventoryAction.DROP_ALL_CURSOR
                || action == org.bukkit.event.inventory.InventoryAction.DROP_ONE_CURSOR
                || action == org.bukkit.event.inventory.InventoryAction.DROP_ALL_SLOT
                || action == org.bukkit.event.inventory.InventoryAction.DROP_ONE_SLOT) return;
        if (!processing(event.getView().getTopInventory().getType())) return;
        ItemStack hotbar = event.getHotbarButton() >= 0
                ? event.getWhoClicked().getInventory().getItem(event.getHotbarButton()) : null;
        ItemStack offhand = event.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND
                ? event.getWhoClicked().getInventory().getItemInOffHand() : null;
        if (isHoldingWand(event.getCursor()) || isHoldingWand(event.getCurrentItem())
                || isHoldingWand(hotbar) || isHoldingWand(offhand)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (processing(event.getView().getTopInventory().getType()) && isHoldingWand(event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < event.getView().getTopInventory().getSize())) {
            event.setCancelled(true);
        }
    }

    private static boolean processing(org.bukkit.event.inventory.InventoryType type) {
        return switch (type) {
            case ANVIL, WORKBENCH, CRAFTING, CRAFTER, FURNACE, BLAST_FURNACE, SMOKER,
                    GRINDSTONE, SMITHING, STONECUTTER, LOOM, ENCHANTING, BREWING, BEACON, CARTOGRAPHY -> true;
            default -> false;
        };
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAnvil(PrepareAnvilEvent event) {
        if (isHoldingWand(event.getInventory().getItem(0))
                || isHoldingWand(event.getInventory().getItem(1))) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCraft(PrepareItemCraftEvent event) {
        for (ItemStack ingredient : event.getInventory().getMatrix()) {
            if (isHoldingWand(ingredient)) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (isHoldingWand(event.getItem())) event.setCancelled(true);
    }

    public void setConfig(SpyglassConfig config) { this.config = config; }

    private void queryAt(Player player, Location location) {
        Duration lookbackWindow = config.tool().lookback();
        if (!tool.isActive(player.getUniqueId()) || !player.hasPermission("spyglass.tool")) return;
        query(player, location, lookbackWindow, null);
    }

    private void inspect(Player player, ItemStack wand, Location location) {
        if (ToolService.WandHandout.isPlayerWand(wand)) {
            queryAsPlayer(player, location);
        } else {
            queryAt(player, location);
        }
    }

    /** The /sg ptool path (#402): only {@link PlayerToolService#VISIBLE_EVENTS},
     *  and paced, since anyone may be holding one. Never falls back to the
     *  staff query, whatever other permissions the player has. */
    private void queryAsPlayer(Player player, Location location) {
        if (!player.hasPermission(PlayerToolService.PERMISSION)) return;
        long now = System.nanoTime();
        Long last = lastPlayerQuery.get(player);
        if (last != null && now - last < PLAYER_QUERY_INTERVAL_NANOS) return;
        lastPlayerQuery.put(player, now);
        query(player, location, config.tool().lookback(),
                new QueryPredicate.In("event", PlayerToolService.VISIBLE_EVENTS));
    }

    private void query(Player player, Location location, Duration lookbackWindow, QueryPredicate only) {
        BlockLocation anchor = BlockLocations.fromLocation(location);
        String target = location.getBlock().getType().name();
        player.sendMessage(Feedback.inspectHeader(target, anchor, lookbackWindow));
        List<QueryPredicate> predicates = new ArrayList<>();
        predicates.add(RadiusParam.groupAround(anchor, 0));
        predicates.add(new QueryPredicate.Range(
                "occurred", lookbackWindow.before(Instant.now()), null));
        if (only != null) {
            predicates.add(only);
        }
        QueryRequest request = new QueryRequest(
                predicates, Sort.NEWEST_FIRST,
                config.limits().searchResult(),
                EnumSet.of(Flag.NO_GROUP),
                false);
        if (only != null) {
            search.executePlayerRequest(player, request);
        } else {
            search.executeRequest(player, request);
        }
    }
}
