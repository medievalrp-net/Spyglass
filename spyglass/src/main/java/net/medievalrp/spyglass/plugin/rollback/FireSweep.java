package net.medievalrp.spyglass.plugin.rollback;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.jetbrains.annotations.ApiStatus;

/**
 * Puts out fire still burning in an area a rollback is about to restore
 * (#400). Staff usually roll back while a fire is still going; fire left
 * next to the restored wood catches it again within seconds, so the area
 * ends up burned anyway. Spread fire is logged and removed by the rollback
 * itself when the query matches it (see {@code BlockIgniteListener}); this
 * sweep catches the rest: the fire that started it (lightning, lava, a
 * command), fire filed under a cause the query does not name, and fire on a
 * block the query's records never touched.
 *
 * <p>Only {@link Material#FIRE} is removed, never soul fire, and never fire
 * standing on a block it burns on forever (netherrack, magma, the End's
 * bedrock): that is a fireplace, not a fire. The sweep covers the area the
 * rollback writes, grown by one block so fire against its outside faces goes
 * too, skips chunks that are not loaded (no fire burns there), and is skipped
 * altogether for an area larger than {@link #MAX_CELLS}, where the per-cell
 * scan would cost the tick more than the leftover fire is worth.
 *
 * <p>Main thread only. The fire is removed without block updates, like the
 * rollback's own writes, and is not logged: the undo of a rollback does not
 * relight it.
 */
@ApiStatus.Internal
public final class FireSweep {

    /** Largest area (in cells, after growing it) the sweep scans. */
    static final long MAX_CELLS = 1L << 20;

    private FireSweep() {
    }

    /**
     * Remove fire inside the inclusive box grown by one block. Returns how
     * many fire blocks were removed.
     */
    public static int extinguish(World world, int minX, int minY, int minZ,
                                 int maxX, int maxY, int maxZ) {
        int x0 = minX - 1;
        int z0 = minZ - 1;
        int x1 = maxX + 1;
        int z1 = maxZ + 1;
        int y0 = Math.max(minY - 1, world.getMinHeight() + 1);
        int y1 = Math.min(maxY + 1, world.getMaxHeight() - 1);
        if (y1 < y0) {
            return 0;
        }
        long volume = (long) (x1 - x0 + 1) * (z1 - z0 + 1) * (y1 - y0 + 1);
        if (volume > MAX_CELLS) {
            return 0;
        }
        int removed = 0;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                if (!world.isChunkLoaded(cx, cz)) {
                    continue;
                }
                int fromX = Math.max(x0, cx << 4);
                int toX = Math.min(x1, (cx << 4) + 15);
                int fromZ = Math.max(z0, cz << 4);
                int toZ = Math.min(z1, (cz << 4) + 15);
                for (int x = fromX; x <= toX; x++) {
                    for (int z = fromZ; z <= toZ; z++) {
                        for (int y = y0; y <= y1; y++) {
                            if (world.getType(x, y, z) != Material.FIRE
                                    || burnsForever(world.getType(x, y - 1, z))) {
                                continue;
                            }
                            world.getBlockAt(x, y, z).setType(Material.AIR, false);
                            removed++;
                        }
                    }
                }
            }
        }
        return removed;
    }

    /** Blocks fire burns on forever: a fire on one of these was put there on purpose. */
    static boolean burnsForever(Material below) {
        if (below == Material.NETHERRACK || below == Material.MAGMA_BLOCK) {
            return true;
        }
        try {
            return Tag.INFINIBURN_OVERWORLD.isTagged(below)
                    || Tag.INFINIBURN_NETHER.isTagged(below)
                    || Tag.INFINIBURN_END.isTagged(below);
        } catch (RuntimeException registryNotReady) {
            return false;
        }
    }
}
