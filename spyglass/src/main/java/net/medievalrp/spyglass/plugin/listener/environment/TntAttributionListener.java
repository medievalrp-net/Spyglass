package net.medievalrp.spyglass.plugin.listener.environment;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.util.PlayerSourceMetadata;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Carries the player behind TNT that no player lit directly (#382), so its
 * blast is filed under that player and {@code p:<name>} rolls it back.
 *
 * <p>Vanilla already credits TNT lit with flint and steel or a fire charge,
 * a flaming arrow, a player breaking unstable TNT, and chain reactions of
 * those ({@link TNTPrimed#getSource()}); {@link EntityExplodeListener}
 * keeps using that and this class never overrides it. The cases added here:
 *
 * <ul>
 *   <li><b>Redstone</b>: the TNT block is tagged with the player who placed
 *       it ({@link PlayerSourceMetadata}); priming by redstone credits them.</li>
 *   <li><b>Dispenser</b>: the dispenser is tagged with the last player who
 *       closed it holding more TNT than when they opened it; TNT it fires is
 *       credited to that player.</li>
 *   <li><b>Fire</b>: the arsonist tag on the fire block that lit the TNT,
 *       else the TNT's placer.</li>
 *   <li><b>Chain reaction</b> from TNT credited here: the same player,
 *       else the chained block's placer.</li>
 * </ul>
 *
 * <p>The credit is written to the primed TNT entity's persistent data, so it
 * survives a restart during the fuse. The block tags are in-memory block
 * metadata: they are lost on restart, do not follow a TNT block moved by a
 * piston, and are not set by WorldEdit or other plugins placing TNT; such
 * TNT, hopper-fed dispensers, TNT minecarts, creepers and other mobs stay
 * filed under the entity type ({@code c:tnt}, {@code c:creeper}).
 */
@ApiStatus.Internal
public final class TntAttributionListener implements RecordingListener {

    /** Persistent data on a primed TNT entity: {@code <uuid>|<name>}. */
    public static final NamespacedKey PLACER_KEY = NamespacedKey.fromString("spyglass:tnt-placer");
    /** In-memory tag on a dispenser: who last loaded it with TNT by hand. */
    public static final String LOADER_KEY = "spyglass.tnt-loader";

    private final Plugin plugin;
    private final IntSupplier currentTick;
    /** Block of a TNT prime this tick -> credit for the TNT entity about to spawn there. */
    private final Map<BlockKey, Pending> pending = new HashMap<>();
    /** TNT count when a player opened a dispenser, by player. */
    private final Map<UUID, Integer> openedWithTnt = new HashMap<>();

    public TntAttributionListener(Plugin plugin) {
        this(plugin, Bukkit::getCurrentTick);
    }

    TntAttributionListener(Plugin plugin, IntSupplier currentTick) {
        this.plugin = plugin;
        this.currentTick = currentTick;
    }

    @Override
    public Set<String> events() {
        // Only matters for the break records an explosion writes.
        return Set.of("break");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() == Material.TNT) {
            PlayerSourceMetadata.tag(event.getBlockPlaced(), event.getPlayer(), plugin);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPrime(TNTPrimeEvent event) {
        Block block = event.getBlock();
        PlayerSourceMetadata.Attribution credit = switch (event.getCause()) {
            case REDSTONE -> placerOf(block);
            case DISPENSER -> event.getPrimingBlock() == null
                    ? PlayerSourceMetadata.Attribution.EMPTY
                    : PlayerSourceMetadata.attributionOf(event.getPrimingBlock(), LOADER_KEY, plugin);
            case FIRE -> firstPresent(event.getPrimingBlock() == null
                    ? PlayerSourceMetadata.Attribution.EMPTY
                    : PlayerSourceMetadata.attributionOf(event.getPrimingBlock(), plugin), placerOf(block));
            case EXPLOSION -> firstPresent(creditOf(event.getPrimingEntity()), placerOf(block));
            // PLAYER, PROJECTILE, BLOCK_BREAK: vanilla sets the source itself.
            default -> PlayerSourceMetadata.Attribution.EMPTY;
        };
        // The block is about to become an entity; don't leave a stale tag
        // for whatever is put here next.
        PlayerSourceMetadata.clear(block, PlayerSourceMetadata.KEY, plugin);
        if (!credit.isPresent()) {
            return;
        }
        int tick = currentTick.getAsInt();
        if (pending.size() > 64) {
            pending.values().removeIf(p -> p.tick() != tick);
        }
        pending.put(BlockKey.of(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ()),
                new Pending(credit, tick));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(EntitySpawnEvent event) {
        if (event.getEntity() instanceof TNTPrimed primed) {
            claim(primed, event.getLocation());
        }
    }

    /** Paper fires this for every entity added to a world; a second chance if no spawn event fired. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onAddToWorld(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof TNTPrimed primed) {
            claim(primed, primed.getLocation());
        }
    }

    void claim(TNTPrimed primed, Location at) {
        if (pending.isEmpty() || at.getWorld() == null) {
            return;
        }
        Pending credit = pending.remove(BlockKey.of(at.getWorld().getUID(),
                at.getBlockX(), at.getBlockY(), at.getBlockZ()));
        if (credit == null || credit.tick() != currentTick.getAsInt()
                || primed.getSource() instanceof Player) {
            return;
        }
        PlayerSourceMetadata.Attribution who = credit.attribution();
        primed.getPersistentDataContainer().set(PLACER_KEY, PersistentDataType.STRING,
                who.id() + "|" + (who.name() == null ? "" : who.name()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (isDispenser(event.getInventory()) && event.getPlayer() instanceof Player player) {
            openedWithTnt.put(player.getUniqueId(), tntIn(event.getInventory()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Integer before = openedWithTnt.remove(player.getUniqueId());
        Inventory inventory = event.getInventory();
        if (before == null || !isDispenser(inventory) || inventory.getLocation() == null) {
            return;
        }
        if (tntIn(inventory) > before) {
            PlayerSourceMetadata.tag(inventory.getLocation().getBlock(), LOADER_KEY,
                    player.getUniqueId(), plugin);
        }
    }

    /**
     * The player credited for a primed TNT: vanilla's igniter first, then the
     * placer or loader this listener recorded. Null when neither is known.
     */
    public static @Nullable Source playerSourceOf(TNTPrimed primed) {
        if (primed.getSource() instanceof Player igniter) {
            return Source.player(igniter.getUniqueId(), igniter.getName());
        }
        PlayerSourceMetadata.Attribution stored = storedCredit(primed);
        return stored.isPresent() ? Source.player(stored.id(), stored.name()) : null;
    }

    static PlayerSourceMetadata.Attribution storedCredit(Entity entity) {
        PersistentDataContainer data = entity.getPersistentDataContainer();
        String value = data == null ? null : data.get(PLACER_KEY, PersistentDataType.STRING);
        if (value == null) {
            return PlayerSourceMetadata.Attribution.EMPTY;
        }
        int bar = value.indexOf('|');
        try {
            UUID id = UUID.fromString(bar < 0 ? value : value.substring(0, bar));
            String name = bar < 0 || bar == value.length() - 1
                    ? id.toString().substring(0, 8) : value.substring(bar + 1);
            return new PlayerSourceMetadata.Attribution(id, name);
        } catch (IllegalArgumentException ex) {
            return PlayerSourceMetadata.Attribution.EMPTY;
        }
    }

    private PlayerSourceMetadata.Attribution creditOf(@Nullable Entity primingEntity) {
        if (primingEntity instanceof TNTPrimed primed) {
            if (primed.getSource() instanceof Player igniter) {
                return new PlayerSourceMetadata.Attribution(igniter.getUniqueId(), igniter.getName());
            }
            return storedCredit(primed);
        }
        return PlayerSourceMetadata.Attribution.EMPTY;
    }

    private PlayerSourceMetadata.Attribution placerOf(Block block) {
        return PlayerSourceMetadata.attributionOf(block, plugin);
    }

    private static PlayerSourceMetadata.Attribution firstPresent(
            PlayerSourceMetadata.Attribution first, PlayerSourceMetadata.Attribution second) {
        return first.isPresent() ? first : second;
    }

    private static boolean isDispenser(Inventory inventory) {
        // Holder without a block-state snapshot; droppers are a different class.
        return inventory.getHolder(false) instanceof org.bukkit.block.Dispenser;
    }

    private static int tntIn(Inventory inventory) {
        int count = 0;
        for (ItemStack stack : inventory.getContents()) {
            if (stack != null && stack.getType() == Material.TNT) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    int pendingCount() {
        return pending.size();
    }

    private record Pending(PlayerSourceMetadata.Attribution attribution, int tick) {
    }

    private record BlockKey(UUID world, int x, int y, int z) {
        static BlockKey of(UUID world, int x, int y, int z) {
            return new BlockKey(world, x, y, z);
        }
    }
}
