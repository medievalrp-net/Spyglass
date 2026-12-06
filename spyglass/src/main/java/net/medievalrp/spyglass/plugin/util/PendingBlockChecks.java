package net.medievalrp.spyglass.plugin.util;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.jetbrains.annotations.ApiStatus;

/**
 * Cells whose change an event announced but did not describe. Some Bukkit
 * events fire before the world changes and do not say what the block becomes
 * (a trampled turtle egg loses one egg or vanishes; a fluid flow replaces a
 * torch with water, or waterlogs a stair instead). The listener captures the
 * "before" state when the event fires and registers the cell here; at tick
 * end, after the change has happened, the live block is compared against it
 * and a record is written only when the cell really changed.
 *
 * <p>Thread-safe: Paper forks with parallel world ticking deliver events on
 * per-world threads, so registration is guarded by the map's monitor. The
 * drain runs on the main thread at tick end, when no world is ticking.
 *
 * <p>The first registration of a cell in a tick wins, so the oldest "before"
 * is kept when several events touch one cell before the drain.
 */
@ApiStatus.Internal
public final class PendingBlockChecks {

    /**
     * One announced change: the block, its pre-change capture and how the
     * resulting record is attributed.
     */
    public record Check(Block block, BlockLocation location, BlockSnapshots.RawCapture before,
                        Instant occurred, Origin origin, Source source, String event) {
    }

    private final Map<BlockLocation, Check> pending = new LinkedHashMap<>();

    /** Register {@code check} unless its cell is already pending this tick. */
    public void add(Check check) {
        synchronized (pending) {
            pending.putIfAbsent(check.location(), check);
        }
    }

    /** True when {@code location} already has a pending check this tick. */
    public boolean contains(BlockLocation location) {
        synchronized (pending) {
            return pending.containsKey(location);
        }
    }

    /** Take every pending check, leaving the set empty. */
    public List<Check> drain() {
        synchronized (pending) {
            if (pending.isEmpty()) {
                return List.of();
            }
            List<Check> out = new ArrayList<>(pending.values());
            pending.clear();
            return out;
        }
    }

    public int size() {
        synchronized (pending) {
            return pending.size();
        }
    }

    /**
     * Air of any kind. {@code Material#isAir()} resolves the block registry,
     * which a headless test JVM does not have; this is the same check for
     * the three air materials.
     */
    public static boolean isAir(org.bukkit.Material material) {
        return material == org.bukkit.Material.AIR
                || material == org.bukkit.Material.CAVE_AIR
                || material == org.bukkit.Material.VOID_AIR;
    }

    /**
     * Whether the block now holding {@code now} differs from {@code before}:
     * a different material, or the same material in a different state.
     */
    public static boolean changed(BlockSnapshots.RawCapture before, BlockData now) {
        if (now == null) {
            return false;
        }
        if (before.type() != now.getMaterial()) {
            return true;
        }
        return before.blockData() != null && !before.blockData().equals(now);
    }
}
