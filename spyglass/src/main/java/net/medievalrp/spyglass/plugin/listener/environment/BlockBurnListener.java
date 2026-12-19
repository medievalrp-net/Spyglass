package net.medievalrp.spyglass.plugin.listener.environment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockDependents;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import net.medievalrp.spyglass.plugin.util.MultiBlockPartners;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.plugin.util.PlayerSourceMetadata;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.ApiStatus;

/**
 * Logs blocks destroyed by fire. If the igniting fire block was tagged
 * via {@link PlayerSourceMetadata} (which happens when a player lit the
 * original fire), the burn is attributed back to that player instead of
 * generic environment. This is the downstream half of the ignite-chain
 * propagation started in {@link BlockIgniteListener}.
 *
 * <p>v1 did not attribute burns — it always logged them as environment.
 * This is a v2 improvement.
 */
@ApiStatus.Internal
public final class BlockBurnListener implements RecordingListener {

    private final Recorder recorder;
    private final RecordingSupport support;
    private final JavaPlugin plugin;

    public BlockBurnListener(Recorder recorder, RecordingSupport support, JavaPlugin plugin) {
        this.recorder = recorder;
        this.support = support;
        this.plugin = plugin;
    }

    @Override
    public Set<String> events() {
        return Set.of("break");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        BlockSnapshot original = BlockSnapshots.capture(event.getBlock().getState());
        BlockSnapshot after = BlockSnapshots.air();
        BlockLocation location = BlockLocations.fromLocation(event.getBlock().getLocation());

        Origin origin;
        Source source;
        if (event.getIgnitingBlock() != null) {
            PlayerSourceMetadata.Attribution attribution =
                    PlayerSourceMetadata.attributionOf(event.getIgnitingBlock(), plugin);
            if (attribution.isPresent()) {
                origin = support.environmentOrigin("fire-spread");
                source = Source.player(attribution.id(), attribution.name());
            } else {
                origin = support.environmentOrigin("burn");
                source = support.environmentSource("fire");
            }
        } else {
            origin = support.environmentOrigin("burn");
            source = support.environmentSource("fire");
        }

        RecordContext ctx = support.context(origin, source, location);
        recorder.record(BlockBreakRecord.of(ctx, "break", original.material().name(), original, after));

        // Cascade: attachments on the burning block fall via physics
        // without firing their own BurnEvent (non-flammable wall torches,
        // pressure plates atop a burning plank, etc.). v1 walked these
        // via saveDependantBreaks from onBlockBurn; v2 was missing it.
        // The other half of a door, bed or tall plant drops through physics
        // when fire burns one half, again without a BurnEvent of its own, so
        // a rollback restored a lone half that then fell apart (#400).
        List<Block> extras = new ArrayList<>(BlockDependents.collectDependents(event.getBlock()));
        extras.addAll(MultiBlockPartners.partnersBeyond(List.of(event.getBlock())));
        Set<BlockLocation> seen = new HashSet<>();
        seen.add(location);
        for (Block dependent : extras) {
            if (!seen.add(BlockLocations.fromLocation(dependent.getLocation()))) {
                continue;
            }
            BlockSnapshot depOriginal = BlockSnapshots.capture(dependent.getState());
            BlockLocation depLocation = BlockLocations.fromLocation(dependent.getLocation());
            RecordContext depCtx = support.context(origin, source, depLocation);
            recorder.record(BlockBreakRecord.of(
                    depCtx, "break", depOriginal.material().name(), depOriginal, BlockSnapshots.air()));
        }
    }
}
