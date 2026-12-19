package net.medievalrp.spyglass.plugin.rollback;

import java.util.EnumSet;
import java.util.Set;
import net.medievalrp.spyglass.plugin.util.FluidTickScheduler;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.jetbrains.annotations.ApiStatus;

/**
 * Drains the flow of a fluid source a rollback removes (#397). The rollback
 * takes the poured source away, but the water or lava that already flowed
 * out of it only recedes over the next ticks (lava over many seconds). The
 * blocks that flow washed away are restored in the same window, and the
 * receding flow washes them away again before it is gone.
 *
 * <p>So before a window writes: if one of its cells holds a water or lava
 * source right now that the window replaces with something else, every
 * flowing (non-source) block of that fluid inside the window's area, grown
 * by one block, is removed in the same main-thread task, ahead of the
 * writes. Only flowing water / lava blocks go: sources, waterlogged blocks,
 * bubble columns, kelp and every other fluid-holding block stay, and so does
 * every other fluid type. Anything a surviving source should still feed gets
 * a fluid tick, so legitimate water nearby re-flows on its own.
 *
 * <p>Same bounds as {@link FireSweep}: unloaded chunks are skipped and an
 * area larger than {@link FireSweep#MAX_CELLS} is not touched (the flow then
 * drains naturally, as before). Removal uses no block updates, like the
 * rollback's own writes, and is not logged. Main thread only.
 */
@ApiStatus.Internal
public final class FluidSweep {

    private FluidSweep() {
    }

    /**
     * The fluids whose source this window removes: cells whose live block is
     * a water or lava source and whose replacement is not that fluid.
     */
    static Set<Material> removedSources(World world, BlockColumns cols) {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (int i = 0; i < cols.count(); i++) {
            int x = cols.x(i);
            int y = cols.y(i);
            int z = cols.z(i);
            Material live = world.getType(x, y, z);
            if ((live != Material.WATER && live != Material.LAVA) || out.contains(live)
                    || writes(cols.replData(i), live)) {
                continue;
            }
            if (isSource(world.getBlockAt(x, y, z).getBlockData())) {
                out.add(live);
            }
        }
        return out;
    }

    /**
     * Remove the flowing blocks of every fluid whose source this window
     * removes, inside the box grown by one. Returns how many were removed.
     */
    public static int drain(World world, BlockColumns cols, int minX, int minY, int minZ,
                            int maxX, int maxY, int maxZ) {
        int x0 = minX - 1;
        int z0 = minZ - 1;
        int x1 = maxX + 1;
        int z1 = maxZ + 1;
        int y0 = Math.max(minY - 1, world.getMinHeight());
        int y1 = Math.min(maxY + 1, world.getMaxHeight() - 1);
        if (y1 < y0 || (long) (x1 - x0 + 1) * (z1 - z0 + 1) * (y1 - y0 + 1) > FireSweep.MAX_CELLS) {
            return 0;
        }
        Set<Material> fluids = removedSources(world, cols);
        if (fluids.isEmpty()) {
            return 0;
        }
        FluidTickScheduler.Pass ticks = FluidTickScheduler.begin(world);
        int removed = 0;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                if (!world.isChunkLoaded(cx, cz)) {
                    continue;
                }
                for (int x = Math.max(x0, cx << 4); x <= Math.min(x1, (cx << 4) + 15); x++) {
                    for (int z = Math.max(z0, cz << 4); z <= Math.min(z1, (cz << 4) + 15); z++) {
                        for (int y = y0; y <= y1; y++) {
                            if (!fluids.contains(world.getType(x, y, z))
                                    || isSource(world.getBlockAt(x, y, z).getBlockData())) {
                                continue;
                            }
                            world.getBlockAt(x, y, z).setType(Material.AIR, false);
                            ticks.touch(x, y, z);
                            removed++;
                        }
                    }
                }
            }
        }
        return removed;
    }

    /** A water or lava block at level 0: a source, never removed here. */
    static boolean isSource(BlockData data) {
        return !(data instanceof Levelled levelled) || levelled.getLevel() == 0;
    }

    // Whether the replacement block-data string is the same fluid.
    private static boolean writes(String blockData, Material fluid) {
        if (blockData == null) {
            return false;
        }
        String name = fluid == Material.WATER ? "minecraft:water" : "minecraft:lava";
        return blockData.equals(name) || blockData.startsWith(name + "[");
    }
}
