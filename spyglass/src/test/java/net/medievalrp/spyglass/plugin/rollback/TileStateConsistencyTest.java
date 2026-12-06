package net.medievalrp.spyglass.plugin.rollback;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * #387: a restored block's content flags must claim only content the
 * rollback restores.
 */
class TileStateConsistencyTest {

    private static final String LECTERN_WITH_BOOK =
            "minecraft:lectern[facing=north,has_book=true,powered=false]";

    private static BlockSnapshot snapshot(Material material, String data, String record, String tileData) {
        return new BlockSnapshot(material, data, List.of(), List.of(), List.of(), List.of(),
                record, List.of(), tileData);
    }

    @Test
    void lecternWithoutAnyPayloadComesBackWithoutBook() {
        // A record written before #383: has_book=true but no book captured.
        BlockSnapshot old = snapshot(Material.LECTERN, LECTERN_WITH_BOOK, null, null);
        assertThat(TileStateConsistency.reconcile(LECTERN_WITH_BOOK, old))
                .isEqualTo("minecraft:lectern[facing=north,has_book=false,powered=false]");
        // The lean (columnar) path has no snapshot at all.
        assertThat(TileStateConsistency.reconcile(LECTERN_WITH_BOOK))
                .isEqualTo("minecraft:lectern[facing=north,has_book=false,powered=false]");
    }

    @Test
    void lecternWhoseBookIsRestoredKeepsHasBook() {
        BlockSnapshot withBook = snapshot(Material.LECTERN, LECTERN_WITH_BOOK, null,
                "{\"v\":1,\"items\":[{\"slot\":0,\"item\":\"AQ==\"}]}");
        assertThat(TileStateConsistency.reconcile(LECTERN_WITH_BOOK, withBook))
                .isSameAs(LECTERN_WITH_BOOK);
    }

    @Test
    void lecternWithMalformedPayloadDropsTheFlag() {
        BlockSnapshot broken = snapshot(Material.LECTERN, LECTERN_WITH_BOOK, null, "{oops");
        assertThat(TileStateConsistency.reconcile(LECTERN_WITH_BOOK, broken)).contains("has_book=false");
    }

    @Test
    void chiseledBookshelfKeepsOnlySlotsWithRestoredBooks() {
        String spec = "minecraft:chiseled_bookshelf[facing=north,last_interacted_slot=0,"
                + "slot_0_occupied=true,slot_1_occupied=false,slot_2_occupied=true,"
                + "slot_3_occupied=false,slot_4_occupied=false,slot_5_occupied=true]";
        BlockSnapshot snap = snapshot(Material.CHISELED_BOOKSHELF, spec, null,
                "{\"v\":1,\"items\":[{\"slot\":2,\"item\":\"AQ==\"}]}");

        String out = TileStateConsistency.reconcile(spec, snap);

        assertThat(out).contains("slot_0_occupied=false", "slot_2_occupied=true", "slot_5_occupied=false");
        assertThat(TileStateConsistency.reconcile(spec)).doesNotContain("occupied=true");
    }

    @Test
    void jukeboxHasRecordFollowsTheDisc() {
        String spec = "minecraft:jukebox[has_record=true]";
        assertThat(TileStateConsistency.reconcile(spec,
                snapshot(Material.JUKEBOX, spec, "ZGlzYw==", null))).isSameAs(spec);
        assertThat(TileStateConsistency.reconcile(spec,
                snapshot(Material.JUKEBOX, spec, null, null))).isEqualTo("minecraft:jukebox[has_record=false]");
        assertThat(TileStateConsistency.reconcile(spec)).isEqualTo("minecraft:jukebox[has_record=false]");
    }

    @Test
    void otherBlocksPassThroughUntouched() {
        for (String spec : List.of("minecraft:stone", "minecraft:chest[facing=north,type=single,waterlogged=false]",
                "minecraft:lectern[facing=north,has_book=false,powered=false]",
                "minecraft:lever[face=wall,facing=north,powered=true]", "minecraft:a", "")) {
            assertThat(TileStateConsistency.reconcile(spec)).isSameAs(spec);
        }
        assertThat(TileStateConsistency.reconcile(null)).isNull();
    }
}
