package net.medievalrp.spyglass.plugin.rollback;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps a restored block's state flags consistent with the block-entity
 * content the rollback can actually put back (#387).
 *
 * <p>A few block states mirror block-entity content, and vanilla only
 * re-syncs them when a player interacts: a lectern's {@code has_book}, a
 * chiseled bookshelf's {@code slot_N_occupied} and a jukebox's
 * {@code has_record}. A record carries the flag in its block-data string, but
 * the content only if it was captured (records written before #383 have no
 * lectern book or bookshelf items at all). Writing the flag without the
 * content leaves e.g. a lectern that claims a book it doesn't hold. This
 * rewrites the block-data string before it is parsed so every flag claims
 * only content the snapshot restores. Blocks without such flags pass through
 * untouched, and the check is a couple of char compares for them.
 *
 * <p>Other content flags were checked and need nothing here: brewing-stand
 * {@code has_bottle_N} and furnace {@code lit} are re-synced by their block
 * entity's tick, and decorated pots, shelves and campfires carry no
 * content-mirroring flag.
 */
@ApiStatus.Internal
public final class TileStateConsistency {

    private static final String PREFIX = "minecraft:";
    private static final String LECTERN = "minecraft:lectern[";
    private static final String BOOKSHELF = "minecraft:chiseled_bookshelf[";
    private static final String JUKEBOX = "minecraft:jukebox[";

    private TileStateConsistency() {
    }

    /** {@link #reconcile(String, BlockSnapshot)} for a row with no payload at all. */
    public static String reconcile(String spec) {
        return reconcile(spec, null);
    }

    /**
     * The block-data string to write for {@code spec} given the payload in
     * {@code snapshot} ({@code null} = a lean row with no payload). Returns
     * {@code spec} itself when nothing needs changing.
     */
    public static String reconcile(String spec, @Nullable BlockSnapshot snapshot) {
        if (spec == null || spec.length() <= PREFIX.length() || !spec.startsWith(PREFIX)) {
            return spec;
        }
        char first = spec.charAt(PREFIX.length());
        if (first != 'l' && first != 'c' && first != 'j') {
            return spec;
        }
        if (spec.startsWith(LECTERN)) {
            if (spec.contains("has_book=true") && !hasItemInSlot(snapshot, 0)) {
                return spec.replace("has_book=true", "has_book=false");
            }
            return spec;
        }
        if (spec.startsWith(BOOKSHELF)) {
            String out = spec;
            for (int slot = 0; slot < 6; slot++) {
                String flag = "slot_" + slot + "_occupied=true";
                if (out.contains(flag) && !hasItemInSlot(snapshot, slot)) {
                    out = out.replace(flag, "slot_" + slot + "_occupied=false");
                }
            }
            return out;
        }
        if (spec.startsWith(JUKEBOX)) {
            if (spec.contains("has_record=true")
                    && (snapshot == null || snapshot.jukeboxRecord() == null)) {
                return spec.replace("has_record=true", "has_record=false");
            }
            return spec;
        }
        return spec;
    }

    // Whether the generic payload restores an item into inventory slot n.
    private static boolean hasItemInSlot(@Nullable BlockSnapshot snapshot, int slot) {
        if (snapshot == null) {
            return false;
        }
        JsonObject json = TileDataApplier.parse(snapshot.tileData());
        JsonArray items = json == null ? null : TileDataApplier.array(json, "items");
        if (items == null) {
            return false;
        }
        for (JsonElement element : items) {
            if (element.isJsonObject()) {
                JsonObject entry = element.getAsJsonObject();
                JsonElement index = entry.get("slot");
                if (index != null && index.isJsonPrimitive() && index.getAsInt() == slot
                        && TileDataApplier.string(entry, "item") != null) {
                    return true;
                }
            }
        }
        return false;
    }
}
