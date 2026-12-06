package net.medievalrp.spyglass.plugin.listener.block;

import java.util.List;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.medievalrp.spyglass.api.capture.BlockSnapshots;
import net.medievalrp.spyglass.api.capture.CaptureText;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.RecordContext;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.listener.RecordingListener;
import net.medievalrp.spyglass.plugin.listener.RecordingSupport;
import net.medievalrp.spyglass.plugin.pipeline.Recorder;
import net.medievalrp.spyglass.plugin.util.BlockLocations;
import org.bukkit.block.Block;
import org.bukkit.block.sign.Side;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.SignChangeEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * Logs a player editing a sign (#378) as {@code sign-edit}: a
 * {@link BlockPlaceRecord} whose before and after snapshots carry the sign's
 * text on both sides. Rolling it back writes the previous text through the
 * engine's normal tile-payload path ({@code RollbackEngine.applyTilePayload});
 * restoring it writes the edit again.
 *
 * <p>{@link SignChangeEvent} fires before the new text is written, so at
 * {@link EventPriority#MONITOR} the sign still holds the old text (the
 * before) and {@link SignChangeEvent#lines()} is the final new text for the
 * edited side, after every other plugin has had its say. The after snapshot is
 * the before with that one side replaced.
 *
 * <p>An edit that leaves the text unchanged (opening the editor and closing it)
 * records nothing. Placing a sign and typing its first text writes a
 * {@code place} (blank sign) and then a {@code sign-edit} (blank to text): the
 * place is untouched, so rolling back the place alone still removes the sign,
 * and rolling back both reverts the text and then removes the sign.
 */
@ApiStatus.Internal
public final class SignEditListener implements RecordingListener {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final Recorder recorder;
    private final RecordingSupport support;

    public SignEditListener(Recorder recorder, RecordingSupport support) {
        this.recorder = recorder;
        this.support = support;
    }

    @Override
    public Set<String> events() {
        return Set.of("sign-edit");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        Block block = event.getBlock();
        BlockSnapshot before = BlockSnapshots.capture(block.getState());
        Side side = event.getSide();
        List<String> newLines = plainLines(event.lines());
        BlockSnapshot after = withSide(before, side, newLines);
        if (after.signFront().equals(before.signFront()) && after.signBack().equals(before.signBack())) {
            return; // nothing changed
        }
        BlockLocation location = BlockLocations.fromBlock(block);
        RecordContext ctx = support.playerContext(event.getPlayer(), location);
        recorder.record(BlockPlaceRecord.of(ctx, "sign-edit", before.material().name(), before, after));
    }

    /** The event's lines as stored text: plain, sanitized, null lines as empty. */
    static List<String> plainLines(List<Component> lines) {
        return lines.stream()
                .map(line -> line == null ? "" : PLAIN.serialize(line))
                .map(CaptureText::safeText)
                .toList();
    }

    /**
     * {@code snapshot} with {@code side}'s text replaced by {@code lines}. A side
     * the capture had no text for (not a sign state) is padded from the new
     * lines alone; the other side is kept as captured.
     */
    static BlockSnapshot withSide(BlockSnapshot snapshot, Side side, List<String> lines) {
        List<String> front = side == Side.FRONT ? lines : snapshot.signFront();
        List<String> back = side == Side.BACK ? lines : snapshot.signBack();
        return new BlockSnapshot(snapshot.material(), snapshot.blockData(), snapshot.containerItems(),
                front, back, snapshot.bannerPatterns(), snapshot.jukeboxRecord(), snapshot.potSherds());
    }
}
