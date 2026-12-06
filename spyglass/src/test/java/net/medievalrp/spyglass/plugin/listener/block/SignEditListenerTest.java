package net.medievalrp.spyglass.plugin.listener.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.plugin.listener.TestBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.junit.jupiter.api.Test;

/**
 * Sign edits (#378): one rollbackable {@code sign-edit} with the old text as
 * the before and the new text on the edited side as the after; the other side
 * is carried unchanged, and a no-op edit records nothing.
 */
class SignEditListenerTest {

    private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final TestBlocks.CapturingRecorder recorder = new TestBlocks.CapturingRecorder();
    private final SignEditListener listener = new SignEditListener(recorder, TestBlocks.support());
    private final World world = TestBlocks.stoneWorld();

    @Test
    void editingTheFrontRecordsBeforeAndAfterText() {
        Block block = sign(List.of("old", "", "", ""), List.of("back", "", "", ""));

        listener.onSignChange(edit(block, Side.FRONT, "new", "line two", "", ""));

        assertThat(recorder.records).hasSize(1);
        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.event()).isEqualTo("sign-edit");
        assertThat(record.target()).isEqualTo("OAK_SIGN");
        assertThat(record.source().playerId()).isEqualTo(PLAYER_ID);
        assertThat(record.originalBlock().signFront()).containsExactly("old", "", "", "");
        assertThat(record.newBlock().signFront()).containsExactly("new", "line two", "", "");
        assertThat(record.originalBlock().signBack()).containsExactly("back", "", "", "");
        assertThat(record.newBlock().signBack()).containsExactly("back", "", "", "");
        // Rollback writes the old text back (tile payload, not a simple block).
        RollbackEffect.BlockReplace rollback = (RollbackEffect.BlockReplace) record.rollbackEffect();
        assertThat(rollback.replacement().signFront()).containsExactly("old", "", "", "");
        assertThat(rollback.replacement().simple()).isFalse();
        RollbackEffect.BlockReplace restore = (RollbackEffect.BlockReplace) record.restoreEffect();
        assertThat(restore.replacement().signFront()).containsExactly("new", "line two", "", "");
    }

    @Test
    void editingTheBackKeepsTheFront() {
        Block block = sign(List.of("front", "", "", ""), List.of("", "", "", ""));

        listener.onSignChange(edit(block, Side.BACK, "graffiti", "", "", ""));

        BlockPlaceRecord record = (BlockPlaceRecord) recorder.records.get(0);
        assertThat(record.newBlock().signFront()).containsExactly("front", "", "", "");
        assertThat(record.newBlock().signBack()).containsExactly("graffiti", "", "", "");
    }

    @Test
    void anUnchangedSignRecordsNothing() {
        // Opening the editor on a freshly placed sign and closing it.
        Block block = sign(List.of("", "", "", ""), List.of("", "", "", ""));

        listener.onSignChange(edit(block, Side.FRONT, "", "", "", ""));

        assertThat(recorder.records).isEmpty();
    }

    // ── fixtures ─────────────────────────────────────────────────

    private Block sign(List<String> front, List<String> back) {
        Block block = TestBlocks.block(world, Material.OAK_SIGN, 3, 65, 4);
        BlockData data = TestBlocks.data(Material.OAK_SIGN);
        SignSide frontSide = side(front);
        SignSide backSide = side(back);
        Sign state = mock(Sign.class);
        when(state.getType()).thenReturn(Material.OAK_SIGN);
        when(state.getBlockData()).thenReturn(data);
        when(state.getSide(Side.FRONT)).thenReturn(frontSide);
        when(state.getSide(Side.BACK)).thenReturn(backSide);
        when(block.getState()).thenReturn(state);
        return block;
    }

    private static SignSide side(List<String> lines) {
        SignSide side = mock(SignSide.class);
        List<Component> components = lines.stream().map(line -> (Component) Component.text(line)).toList();
        when(side.lines()).thenReturn(components);
        return side;
    }

    private static SignChangeEvent edit(Block block, Side side, String... lines) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_ID);
        when(player.getName()).thenReturn("Alice");
        List<Component> components = java.util.Arrays.stream(lines)
                .map(line -> (Component) Component.text(line)).toList();
        SignChangeEvent event = mock(SignChangeEvent.class);
        when(event.getBlock()).thenReturn(block);
        when(event.getSide()).thenReturn(side);
        when(event.lines()).thenReturn(components);
        when(event.getPlayer()).thenReturn(player);
        return event;
    }
}
