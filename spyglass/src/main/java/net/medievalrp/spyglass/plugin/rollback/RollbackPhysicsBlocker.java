package net.medievalrp.spyglass.plugin.rollback;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;

// Cancels falling-block transitions inside an active rollback region.
//
// When the rollback restores sand/gravel/concrete-powder via
// setBlockData, the onPlace path still schedules a gravity tick. On
// the next world tick the block becomes a FallingBlock entity and
// drops. Cancelling the resulting EntityChangeBlockEvent keeps it
// in place.
//
// Fire spread and burning are cancelled inside an active region too
// (#400): a rollback of a burning area writes over several ticks, and fire
// still alight next to it must not catch the blocks already restored.
//
// Callers register a bounding box via enter() and release with the
// returned handle in exit(). Multiple concurrent rollbacks register
// independent regions.
public final class RollbackPhysicsBlocker implements Listener {

    private final ConcurrentHashMap<Long, RollbackRegion> activeRegions = new ConcurrentHashMap<>();
    private final AtomicLong nextHandle = new AtomicLong();

    public long enter(UUID worldId,
                      int minX, int minY, int minZ,
                      int maxX, int maxY, int maxZ) {
        long handle = nextHandle.getAndIncrement();
        activeRegions.put(handle, new RollbackRegion(
                worldId, minX, minY, minZ, maxX, maxY, maxZ));
        return handle;
    }

    public void exit(long handle) {
        activeRegions.remove(handle);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock)) {
            return;
        }
        if (inRegion(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFireSpread(BlockIgniteEvent event) {
        if (event.getCause() == BlockIgniteEvent.IgniteCause.SPREAD && inRegion(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        if (inRegion(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    boolean inRegion(Block block) {
        if (activeRegions.isEmpty()) {
            return false;
        }
        UUID worldId = block.getWorld().getUID();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        for (RollbackRegion region : activeRegions.values()) {
            if (region.contains(worldId, x, y, z)) {
                return true;
            }
        }
        return false;
    }

    private record RollbackRegion(UUID worldId,
                                  int minX, int minY, int minZ,
                                  int maxX, int maxY, int maxZ) {
        boolean contains(UUID world, int x, int y, int z) {
            return worldId.equals(world)
                    && x >= minX && x <= maxX
                    && y >= minY && y <= maxY
                    && z >= minZ && z <= maxZ;
        }
    }
}
