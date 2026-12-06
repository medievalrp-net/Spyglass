package net.medievalrp.spyglass.api.event;

import java.util.List;
import org.bukkit.Material;

/**
 * Tile-entity-aware snapshot of one block. Beyond material + blockdata,
 * captures the per-block-type extras Spyglass needs to round-trip on
 * rollback: container contents, sign text, banner patterns, jukebox
 * record, decorated-pot sherds. Block types without extras leave their
 * field empty.
 *
 * <p>{@code potSherds}, when present, is a 4-element list ordered
 * {@code [back, left, right, front]} matching
 * {@link org.bukkit.block.DecoratedPot.Side} declaration order. Each
 * entry is the {@link Material#name()} of the sherd on that side
 * (or {@code "BRICK"} for a blank face). Empty list = the block
 * isn't a decorated pot.
 *
 * <p>{@code tileData}, when non-null, is the generic block-entity
 * payload for everything the typed fields above don't carry: player-head
 * profiles, spawner settings, lectern books, sign colour / glow / wax,
 * campfire items, beacon effects, command-block commands, custom names,
 * pending loot tables and more. It is a small versioned JSON object built
 * from Bukkit API values (never raw NBT), produced by
 * {@link net.medievalrp.spyglass.api.capture.TileData#capture} and
 * documented there. Storage treats it as an opaque string, so new
 * block-entity types extend the JSON without another schema change.
 * {@code null} = nothing beyond the typed fields (and every record written
 * before the field existed).
 *
 * <p>The {@link #simple} component is a derived cache: it's
 * {@code true} iff every tile-entity-payload list is empty AND
 * {@code jukeboxRecord} and {@code tileData} are null. The compact constructor recomputes
 * it from the other components on every construction so it's always
 * authoritative regardless of what callers pass. The point of caching
 * it is so the hot rollback loop ({@code FaweRollback.isSimple} on
 * worker, dispatch decisions on main) can short-circuit on a single
 * field load instead of chaining six list-empty / null-check method
 * calls. At 10M-block rollback scale that chain showed up on the
 * spark profile (signFront / containerItems / bannerPatterns
 * accessors as hot non-inlined frames) — the engineer's flag.
 */
public record BlockSnapshot(
        Material material,
        String blockData,
        List<StoredItem> containerItems,
        List<String> signFront,
        List<String> signBack,
        List<String> bannerPatterns,
        String jukeboxRecord,
        List<String> potSherds,
        String tileData,
        boolean simple) {

    public BlockSnapshot {
        containerItems = List.copyOf(containerItems);
        signFront = List.copyOf(signFront);
        signBack = List.copyOf(signBack);
        bannerPatterns = List.copyOf(bannerPatterns);
        potSherds = List.copyOf(potSherds);
        // Blank payload means none; normalise so simple stays honest.
        if (tileData != null && tileData.isBlank()) {
            tileData = null;
        }
        // Always recompute. Callers passing a value (or BSON decoders
        // defaulting to false on missing field) are ignored — this
        // field is a derived view of the others.
        simple = containerItems.isEmpty()
                && signFront.isEmpty()
                && signBack.isEmpty()
                && bannerPatterns.isEmpty()
                && jukeboxRecord == null
                && potSherds.isEmpty()
                && tileData == null;
    }

    /**
     * Compatibility constructor for the 9-arg shape (post-{@code simple},
     * pre-{@code tileData}). No generic block-entity payload.
     */
    public BlockSnapshot(Material material, String blockData,
                         List<StoredItem> containerItems,
                         List<String> signFront, List<String> signBack,
                         List<String> bannerPatterns,
                         String jukeboxRecord,
                         List<String> potSherds,
                         boolean simple) {
        this(material, blockData, containerItems, signFront, signBack,
                bannerPatterns, jukeboxRecord, potSherds, null, simple);
    }

    /**
     * Full constructor without the derived {@code simple} flag: every
     * payload field including the generic {@code tileData}.
     */
    public BlockSnapshot(Material material, String blockData,
                         List<StoredItem> containerItems,
                         List<String> signFront, List<String> signBack,
                         List<String> bannerPatterns,
                         String jukeboxRecord,
                         List<String> potSherds,
                         String tileData) {
        this(material, blockData, containerItems, signFront, signBack,
                bannerPatterns, jukeboxRecord, potSherds, tileData, false);
    }

    /**
     * Compatibility constructor for the 8-arg shape (post-{@code
     * potSherds}, pre-{@code simple}). The canonical constructor
     * recomputes {@code simple}, so the placeholder {@code false}
     * passed here is never observed.
     */
    public BlockSnapshot(Material material, String blockData,
                         List<StoredItem> containerItems,
                         List<String> signFront, List<String> signBack,
                         List<String> bannerPatterns,
                         String jukeboxRecord,
                         List<String> potSherds) {
        this(material, blockData, containerItems, signFront, signBack,
                bannerPatterns, jukeboxRecord, potSherds, null, false);
    }

    /**
     * Compatibility constructor for callers that pre-date the
     * {@code potSherds} field (BSON decoders for old records, fixture
     * test data, plugin integrations). Defaults sherds to an empty
     * list — non-pot blocks don't care, and pot blocks recorded
     * before this field existed render with default brick sides.
     */
    public BlockSnapshot(Material material, String blockData,
                         List<StoredItem> containerItems,
                         List<String> signFront, List<String> signBack,
                         List<String> bannerPatterns,
                         String jukeboxRecord) {
        this(material, blockData, containerItems, signFront, signBack,
                bannerPatterns, jukeboxRecord, List.of(), null, false);
    }

    public boolean isAir() {
        return material == Material.AIR;
    }
}
