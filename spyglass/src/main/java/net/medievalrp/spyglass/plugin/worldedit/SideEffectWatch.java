package net.medievalrp.spyglass.plugin.worldedit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.plugin.util.BlockDependents;
import net.medievalrp.spyglass.plugin.util.FallingBlockCascade;
import net.medievalrp.spyglass.plugin.util.MultiBlockPartners;
import net.medievalrp.spyglass.plugin.util.PendingBlockChecks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Neighbours a WorldEdit write can change without WorldEdit writing them
 * (#401). WorldEdit applies its neighbour side effects below the logging
 * extent, so a block that vanilla shape updates remove when its neighbour
 * changes (a wall torch whose wall became air, the other half of a bed or
 * door) changes with no {@code setBlock} of its own, and the edit's records
 * never mention it. When WorldEdit later writes that cell itself its "before"
 * is already air, so nothing at all is recorded and a rollback cannot bring
 * it back.
 *
 * <p>Before each write that changes a block's material the extent asks this
 * class to remember those neighbours, captured as they are. A remembered cell
 * is resolved either when WorldEdit reaches it ({@link #claim}: if a side
 * effect already changed it, the captured state is the real "before") or at
 * the end of the edit ({@link #resolve}: whatever changed was a side effect).
 * Cells that did not change are forgotten.
 *
 * <p>Main thread only, one instance per edit session.
 */
@ApiStatus.Internal
final class SideEffectWatch {

    private static final BlockFace[] AXIAL_FACES = {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN,
    };

    /** A remembered neighbour that changed: its captured before and the live after. */
    record Change(int x, int y, int z, Instant occurred,
                  BlockSnapshots.RawCapture before, BlockData after) {
    }

    private record Watched(int x, int y, int z, Instant occurred, BlockSnapshots.RawCapture before) {
    }

    private final World world;
    private final Map<Long, Watched> watched = new HashMap<>();

    SideEffectWatch(World world) {
        this.world = world;
    }

    /**
     * Remember what a write at {@code (x, y, z)} may knock out: blocks attached
     * to it, the other half of a two-block block standing there, and any
     * neighbouring bed / door / tall-plant half whose partner side is this cell.
     * Call before the write, while the neighbours are still intact.
     */
    void watchAround(int x, int y, int z, Instant occurred) {
        Block host = world.getBlockAt(x, y, z);
        for (Block dependent : BlockDependents.collectDependents(host)) {
            watch(dependent, occurred);
        }
        if (isPair(host.getType())) {
            Block partner = MultiBlockPartners.partnerOf(host);
            if (partner != null) {
                watch(partner, occurred);
            }
        }
        for (BlockFace face : AXIAL_FACES) {
            int nx = x + face.getModX();
            int ny = y + face.getModY();
            int nz = z + face.getModZ();
            if (!isPair(world.getType(nx, ny, nz))) {
                continue;
            }
            Block neighbour = host.getRelative(face);
            Block partner = MultiBlockPartners.partnerOf(neighbour);
            if (partner != null && partner.getX() == x && partner.getY() == y && partner.getZ() == z) {
                watch(neighbour, occurred);
            }
        }
    }

    /**
     * WorldEdit is about to write {@code (x, y, z)} itself. Returns the change
     * a side effect already made to it, if any, and forgets the cell either
     * way: from here on WorldEdit's own record covers it.
     */
    @Nullable
    Change claim(int x, int y, int z) {
        if (watched.isEmpty()) {
            return null;
        }
        Watched entry = watched.remove(FallingBlockCascade.packCell(x, y, z));
        return entry == null ? null : changeOf(entry);
    }

    /** End of the edit: every remembered cell that changed, then forget them all. */
    List<Change> resolve() {
        if (watched.isEmpty()) {
            return List.of();
        }
        List<Change> out = new ArrayList<>();
        for (Watched entry : watched.values()) {
            Change change = changeOf(entry);
            if (change != null) {
                out.add(change);
            }
        }
        watched.clear();
        return out;
    }

    int size() {
        return watched.size();
    }

    private void watch(Block block, Instant occurred) {
        long key = FallingBlockCascade.packCell(block.getX(), block.getY(), block.getZ());
        if (watched.containsKey(key)) {
            return;
        }
        Material type = block.getType();
        if (PendingBlockChecks.isAir(type)) {
            return;
        }
        watched.put(key, new Watched(block.getX(), block.getY(), block.getZ(), occurred,
                BlockSnapshots.captureRaw(block.getState())));
    }

    @Nullable
    private Change changeOf(Watched entry) {
        BlockData now = world.getBlockAt(entry.x(), entry.y(), entry.z()).getBlockData();
        if (now == null || now.getMaterial() == entry.before().type()) {
            return null;
        }
        return new Change(entry.x(), entry.y(), entry.z(), entry.occurred(), entry.before(), now);
    }

    /** Beds, doors and tall plants: the blocks {@link MultiBlockPartners#partnerOf} pairs. */
    static boolean isPair(Material type) {
        if (type == null) {
            return false;
        }
        String name = type.name();
        return name.endsWith("_BED") || name.endsWith("_DOOR") || MultiBlockPartners.isTallPlant(type);
    }
}
