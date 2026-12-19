package net.medievalrp.spyglass.plugin.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.ApiStatus;

/**
 * Predictively log breaks for falling-block-type blocks (sand, gravel,
 * anvil, concrete powder, dragon egg, …) when their support is removed.
 * Without this, a {@code //set 0} that knocks out the bottom of a sand
 * column drops the column as falling-block entities — those land or
 * shatter into items, the original cells become un-rollback-able
 * because no listener captured the gravity-cascade falls, and a later
 * rollback of the {@code //set} restores only the support layer.
 *
 * <p>The cascade is captured at the point of the human-attributable
 * break (in {@link
 * net.medievalrp.spyglass.plugin.worldedit.WorldEditSubscriber} and
 * {@link
 * net.medievalrp.spyglass.plugin.listener.block.BlockBreakListener})
 * by walking up the column from the broken cell, recording one extra
 * break per falling-block-type block until we hit a non-falling-block.
 * Each cascade break is tagged with the same player/origin as the
 * trigger so a {@code /spyglass rollback p:player} pulls them in
 * together.
 */
@ApiStatus.Internal
public final class FallingBlockCascade {

    /** Hard cap to keep a freak vertical sand silo from bloating one
     *  break event into thousands of cascade rows. ~world height — if
     *  someone has a 256-block sand column, we still log it all. */
    private static final int MAX_DEPTH = 320;

    private FallingBlockCascade() {
    }

    /** Walk from {@code (x, y+1, z)} upward, logging a break record
     *  for every gravity-affected block until we hit a block that
     *  wouldn't fall. The record's context (player + timestamp +
     *  origin) is shared with the trigger break so a rollback of the
     *  trigger naturally pulls the cascade in too.
     *
     *  <p>{@code alreadyCascaded} (nullable) is a set of packed
     *  {@code (y << 56 | x << 28 | z)} coordinates the caller has
     *  already cascade-emitted in this session; prevents an N²
     *  blow-up when WE breaks every cell of an N-tall sand column
     *  in the same op (each break would otherwise re-cascade the
     *  remaining N-y cells above it). Pass {@code null} for one-shot
     *  usage where the column is broken at most once. */
    public static void emitCascadeAbove(Recorder recorder,
                                        RecordingSupport support,
                                        Player player,
                                        World world,
                                        int x, int yStart, int z,
                                        java.util.Set<Long> alreadyCascaded) {
        for (int y = yStart + 1, depth = 0; depth < MAX_DEPTH; y++, depth++) {
            if (y >= world.getMaxHeight()) {
                return;
            }
            // Stop walking once we hit a non-gravity-affected block —
            // anything above it has support and won't fall.
            Block above = world.getBlockAt(x, y, z);
            if (!isGravityAffected(above.getType())) {
                return;
            }
            // Dedup: if another cascade in this session already logged
            // this exact cell, skip but keep walking — there might be
            // un-logged gravity blocks further up.
            if (alreadyCascaded != null) {
                long packed = packCell(x, y, z);
                if (!alreadyCascaded.add(packed)) {
                    continue;
                }
            }
            BlockState state = above.getState();
            BlockSnapshot original = BlockSnapshots.capture(state);
            BlockSnapshot after = BlockSnapshots.air();
            BlockLocation location = BlockLocations.from(world, x, y, z);
            RecordContext ctx = support.playerContext(player, location);
            recorder.record(BlockBreakRecord.of(
                    ctx, "break", original.material().name(), original, after));
            // A torch or flower on the falling block pops off when it
            // leaves (#398); log it with the cascade.
            for (Block dependent : BlockDependents.collectDependents(above)) {
                if (isGravityAffected(dependent.getType())
                        || (alreadyCascaded != null && !alreadyCascaded.add(
                                packCell(dependent.getX(), dependent.getY(), dependent.getZ())))) {
                    continue;
                }
                BlockSnapshot attached = BlockSnapshots.capture(dependent.getState());
                recorder.record(BlockBreakRecord.of(
                        support.playerContext(player, BlockLocations.fromBlock(dependent)),
                        "break", attached.material().name(), attached, BlockSnapshots.air()));
            }
            // Register this cell with the landing-tracker so when its
            // falling-block entity lands somewhere, FallingBlockLandListener
            // can attribute the landing place back to the same player.
            // Without this, the cascade restores the original column on
            // rollback but the landed sand at the bottom stays orphaned.
            FallingBlockTracker.track(world.getUID(), x, y, z,
                    player.getUniqueId(), player.getName());
        }
    }

    /**
     * What an explosion leaves without support (#398): the gravity blocks
     * standing on its destroyed cells (the whole column, up to the first
     * block that would not fall) and the blocks attached to those (a torch or
     * flower on top of a sand column pops when the sand starts to fall).
     * Cells in {@code recorded} (already logged by the explosion) are walked
     * through but not returned. Main thread: reads the live world.
     *
     * @param destroyed the cells the explosion removes
     * @param recorded  every cell the caller already records
     */
    public static Unsupported unsupportedAbove(List<Block> destroyed, Collection<Block> recorded) {
        Set<Long> seen = new HashSet<>(recorded.size() * 2);
        for (Block block : recorded) {
            seen.add(packCell(block.getX(), block.getY(), block.getZ()));
        }
        for (Block block : destroyed) {
            seen.add(packCell(block.getX(), block.getY(), block.getZ()));
        }
        List<Block> falling = new ArrayList<>();
        for (Block base : destroyed) {
            World world = base.getWorld();
            int x = base.getX();
            int z = base.getZ();
            for (int y = base.getY() + 1, depth = 0; depth < MAX_DEPTH && y < world.getMaxHeight(); y++, depth++) {
                if (!isGravityAffected(world.getType(x, y, z))) {
                    break;
                }
                if (seen.add(packCell(x, y, z))) {
                    falling.add(world.getBlockAt(x, y, z));
                }
            }
        }
        if (falling.isEmpty()) {
            return Unsupported.NONE;
        }
        List<Block> attached = new ArrayList<>();
        for (Block block : falling) {
            for (Block dependent : BlockDependents.collectDependents(block)) {
                if (seen.add(packCell(dependent.getX(), dependent.getY(), dependent.getZ()))) {
                    attached.add(dependent);
                }
            }
        }
        return new Unsupported(falling, attached);
    }

    /**
     * Explosion support loss as records (#398): every cell
     * {@link #unsupportedAbove} finds is captured with {@code capture} into
     * {@code out}, and every falling one is tracked under the explosion's
     * {@code source} / {@code origin}, so the landed copy is logged as a place
     * under the same attribution. A rollback then restores the column and
     * removes the landed copies: a landing is later than the blast, so a cell
     * holding both a blast break and a landing resolves to the blast's
     * "before".
     */
    public static <T> void collectLoose(List<Block> destroyed, Collection<Block> recorded, List<T> out,
                                        Source source, Origin origin,
                                        java.util.function.Function<Block, T> capture) {
        Unsupported loose = unsupportedAbove(destroyed, recorded);
        for (Block falling : loose.falling()) {
            out.add(capture.apply(falling));
            FallingBlockTracker.track(falling.getWorld().getUID(),
                    falling.getX(), falling.getY(), falling.getZ(), source, origin);
        }
        for (Block attached : loose.attached()) {
            out.add(capture.apply(attached));
        }
    }

    /** Result of {@link #unsupportedAbove}: cells that will fall, and what pops off them. */
    public record Unsupported(List<Block> falling, List<Block> attached) {
        static final Unsupported NONE = new Unsupported(List.of(), List.of());
    }

    /** WorldEdit can apply support physics synchronously, so capture before writing its support. */
    public static java.util.Map<BlockLocation, BlockSnapshot> captureSulfurDependents(World world, int x, int y, int z) {
        var snapshots = new java.util.LinkedHashMap<BlockLocation, BlockSnapshot>();
        for (Block dependent : BlockDependents.collectDependents(world.getBlockAt(x, y, z))) {
            if (dependent.getType().name().equals("SULFUR_SPIKE"))
                snapshots.put(BlockLocations.fromBlock(dependent), BlockSnapshots.capture(dependent.getState()));
        }
        return snapshots;
    }

    public static void emitSulfurDependents(Recorder recorder, RecordingSupport support, Player player,
            java.util.Map<BlockLocation, BlockSnapshot> snapshots, java.util.Set<Long> seen) {
        snapshots.forEach((location, original) -> {
            if (seen != null && !seen.add(packCell(location.x(), location.y(), location.z()))) return;
            recorder.record(BlockBreakRecord.of(support.playerContext(player, location),
                    "break", original.material().name(), original, BlockSnapshots.air()));
        });
    }

    /**
     * Pack {@code (x, y, z)} into a collision-free long key for the
     * per-session dedup set: 26 bits each for x/z (covers the world
     * border's +/-33.5M range) and 12 bits for y. The low-12-bit y mask
     * is collision-free because a single world spans well under 4096
     * blocks vertically, so no two real y values differ by a multiple of
     * 4096. Same layout as {@link
     * net.medievalrp.spyglass.plugin.worldedit.FaweEditDedupe}'s key.
     *
     * <p>The previous {@code y << 56} packing left y only 8 bits and did
     * not mask it, so cells 256 apart at the same (x, z) collided and a
     * negative y sign-extended into the x field - both of which silently
     * dropped cascade break records for tall / low gravity columns.
     */
    public static long packCell(int x, int y, int z) {
        return ((long) x & 0x3FF_FFFFL) << 38
                | ((long) z & 0x3FF_FFFFL) << 12
                | ((long) y & 0xFFFL);
    }

    /** Convenience overload for callers that don't need session-level
     *  dedup (single block break, not a bulk WE op). */
    public static void emitCascadeAbove(Recorder recorder,
                                        RecordingSupport support,
                                        Player player,
                                        World world,
                                        int x, int yStart, int z) {
        emitCascadeAbove(recorder, support, player, world, x, yStart, z, null);
    }

    /** {@code true} for blocks that fall when their support is removed.
     *  Update if Mojang adds new gravity-affected materials in a 1.21+
     *  release — the list is small and stable. */
    public static boolean isGravityAffected(Material m) {
        return m == Material.SAND
                || m == Material.RED_SAND
                || m == Material.SUSPICIOUS_SAND
                || m == Material.GRAVEL
                || m == Material.SUSPICIOUS_GRAVEL
                || m == Material.ANVIL
                || m == Material.CHIPPED_ANVIL
                || m == Material.DAMAGED_ANVIL
                || m == Material.DRAGON_EGG
                || m == Material.WHITE_CONCRETE_POWDER
                || m == Material.ORANGE_CONCRETE_POWDER
                || m == Material.MAGENTA_CONCRETE_POWDER
                || m == Material.LIGHT_BLUE_CONCRETE_POWDER
                || m == Material.YELLOW_CONCRETE_POWDER
                || m == Material.LIME_CONCRETE_POWDER
                || m == Material.PINK_CONCRETE_POWDER
                || m == Material.GRAY_CONCRETE_POWDER
                || m == Material.LIGHT_GRAY_CONCRETE_POWDER
                || m == Material.CYAN_CONCRETE_POWDER
                || m == Material.PURPLE_CONCRETE_POWDER
                || m == Material.BLUE_CONCRETE_POWDER
                || m == Material.BROWN_CONCRETE_POWDER
                || m == Material.GREEN_CONCRETE_POWDER
                || m == Material.RED_CONCRETE_POWDER
                || m == Material.BLACK_CONCRETE_POWDER
                || m == Material.POINTED_DRIPSTONE
                || m == Material.SCAFFOLDING;
    }
}
