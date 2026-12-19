package net.medievalrp.spyglass.plugin.listener.block;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockCaptureCache;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import net.medievalrp.spyglass.plugin.util.PendingBlockChecks;
import net.medievalrp.spyglass.plugin.util.PlayerSourceMetadata;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Fluid a dispenser pours or scoops (#397), logged as the same
 * {@code bucket-empty} / {@code bucket-fill} records a player's bucket writes
 * ({@link BucketListener}), so it rolls back the same way: a rollback removes
 * the poured source (the flow it fed drains on its own once the source is
 * gone, as with a player's pour) and puts a scooped source back. Without this
 * the only trace of a dispenser lava trap was an item {@code drop}.
 *
 * <p>{@link BlockDispenseEvent} fires before the dispenser acts and does not
 * say whether it will place anything (water evaporates in the Nether, a full
 * cell refuses the pour, an empty bucket in front of nothing does nothing), so
 * the cell in front is captured when the event fires and compared with the
 * live block at tick end ({@link PendingBlockChecks}); only a real change is
 * recorded, with the live block as its after. Waterlogging a block counts.
 *
 * <p><b>Attribution.</b> Origin {@code dispenser}. The source is the player who
 * last put buckets into that dispenser by hand (the same open/close count the
 * TNT tracing uses, kept under its own tag), else the environment cause
 * {@code dispenser}. Fluid that flows out of a poured source washes blocks
 * away under that player too ({@code FluidFlowListener}). Hopper-fed
 * dispensers and loaders lost to a restart stay {@code dispenser}.
 */
@ApiStatus.Internal
public final class DispenserBucketListener implements RecordingListener {

    /** In-memory tag on a dispenser: who last loaded it with buckets by hand. */
    public static final String LOADER_KEY = "spyglass.bucket-loader";
    static final String CAUSE = "dispenser";

    private final Recorder recorder;
    private final RecordingSupport support;
    private final Executor serializer;
    private final Set<String> enabledEvents;
    private final Plugin plugin;
    // Hands a poured source's owner to the flow listener so what the flow
    // washes away is filed under the same player. May be a no-op.
    private final BiConsumer<BlockLocation, Source> flowOwner;
    private final PendingBlockChecks pending = new PendingBlockChecks();
    private final Map<UUID, Integer> openedWithBuckets = new HashMap<>();

    public DispenserBucketListener(Recorder recorder, RecordingSupport support, Executor serializer,
                                   Set<String> enabledEvents, Plugin plugin,
                                   BiConsumer<BlockLocation, Source> flowOwner) {
        this.recorder = recorder;
        this.support = support;
        this.serializer = serializer;
        this.enabledEvents = enabledEvents;
        this.plugin = plugin;
        this.flowOwner = flowOwner;
    }

    @Override
    public Set<String> events() {
        return Set.of("bucket-empty", "bucket-fill");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        Block dispenser = event.getBlock();
        if (dispenser.getType() != Material.DISPENSER) {
            return; // droppers throw buckets as items
        }
        ItemStack item = event.getItem();
        String eventName = eventFor(item == null ? null : item.getType());
        if (eventName == null || !enabledEvents.contains(eventName)
                || !(dispenser.getBlockData() instanceof Directional directional)) {
            return;
        }
        Block target = dispenser.getRelative(directional.getFacing());
        PlayerSourceMetadata.Attribution loader =
                PlayerSourceMetadata.attributionOf(dispenser, LOADER_KEY, plugin);
        Source source = loader.isPresent()
                ? Source.player(loader.id(), loader.name())
                : support.environmentSource(CAUSE);
        pending.add(new PendingBlockChecks.Check(target, BlockLocations.fromBlock(target),
                BlockCaptureCache.captureRawCached(target), support.now(),
                support.environmentOrigin(CAUSE), source, eventName));
    }

    /** MAIN THREAD, tick end: record the cells a dispenser really changed. */
    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        drain();
    }

    void drain() {
        for (PendingBlockChecks.Check check : pending.drain()) {
            BlockData now = check.block().getBlockData();
            if (!PendingBlockChecks.changed(check.before(), now)) {
                continue;
            }
            if ("bucket-empty".equals(check.event()) && check.source().playerId() != null) {
                flowOwner.accept(check.location(), check.source());
            }
            BlockSnapshots.RawCapture rawAfter = PendingBlockChecks.isAir(now.getMaterial())
                    ? null
                    : BlockSnapshots.plainCapture(now.getMaterial(), now);
            RecordContext ctx = support.context(check.occurred(), check.origin(), check.source(),
                    check.location());
            serializer.execute(() -> {
                BlockSnapshot before = BlockSnapshots.finishCapture(check.before());
                BlockSnapshot after = rawAfter == null
                        ? BlockSnapshots.air() : BlockSnapshots.finishCapture(rawAfter);
                if ("bucket-empty".equals(check.event())) {
                    recorder.record(BlockPlaceRecord.of(ctx, "bucket-empty",
                            after.material().name(), before, after));
                } else {
                    recorder.record(BlockBreakRecord.of(ctx, "bucket-fill",
                            before.material().name(), before, after));
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (isDispenser(event.getInventory()) && event.getPlayer() instanceof Player player) {
            openedWithBuckets.put(player.getUniqueId(), bucketsIn(event.getInventory()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Integer before = openedWithBuckets.remove(player.getUniqueId());
        Inventory inventory = event.getInventory();
        if (before == null || !isDispenser(inventory) || inventory.getLocation() == null) {
            return;
        }
        if (bucketsIn(inventory) > before) {
            PlayerSourceMetadata.tag(inventory.getLocation().getBlock(), LOADER_KEY,
                    player.getUniqueId(), plugin);
        }
    }

    /**
     * The record a dispensed item writes when it changes the cell in front:
     * a filled bucket pours ({@code bucket-empty}), an empty one scoops
     * ({@code bucket-fill}). Null for anything else.
     */
    static @Nullable String eventFor(@Nullable Material item) {
        if (item == null) {
            return null;
        }
        return switch (item) {
            case WATER_BUCKET, LAVA_BUCKET, POWDER_SNOW_BUCKET, COD_BUCKET, SALMON_BUCKET,
                    PUFFERFISH_BUCKET, TROPICAL_FISH_BUCKET, AXOLOTL_BUCKET, TADPOLE_BUCKET -> "bucket-empty";
            case BUCKET -> "bucket-fill";
            default -> null;
        };
    }

    private static boolean isDispenser(Inventory inventory) {
        return inventory.getHolder(false) instanceof org.bukkit.block.Dispenser;
    }

    private static int bucketsIn(Inventory inventory) {
        int count = 0;
        for (ItemStack stack : inventory.getContents()) {
            if (stack != null && eventFor(stack.getType()) != null) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    int pendingCount() {
        return pending.size();
    }
}
