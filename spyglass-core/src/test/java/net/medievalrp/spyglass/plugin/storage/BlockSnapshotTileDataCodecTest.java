package net.medievalrp.spyglass.plugin.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.rollback.RollbackEffect;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.api.util.EventIds;
import org.bson.BsonBinaryReader;
import org.bson.BsonBinaryWriter;
import org.bson.BsonDocument;
import org.bson.ByteBufNIO;
import org.bson.codecs.BsonDocumentCodec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.io.BasicOutputBuffer;
import org.bson.io.ByteBufferBsonInput;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * #383: the generic {@code tileData} block-entity payload on
 * {@link BlockSnapshot} through every codec the backends share, with no
 * database container:
 * <ul>
 *   <li>the record codec ({@link BsonBlobs#encodeBlockSnapshot}, the whole
 *       record blob) - what MongoDB stores per document and what the SQLite
 *       and MariaDB/MySQL backends deflate into their payload column;</li>
 *   <li>the ClickHouse {@code before_extras} / {@code after_extras}
 *       document ({@link BsonBlobs#encodeBlockExtras});</li>
 *   <li>the rollback-effect codec the undo stacks persist.</li>
 * </ul>
 * Each also proves a record written before the field existed (no
 * {@code tileData} key) still decodes, with a null payload.
 */
class BlockSnapshotTileDataCodecTest {

    private static final String TILE = "{\"v\":1,\"profile\":{\"name\":\"Notch\","
            + "\"props\":[{\"name\":\"textures\",\"value\":\"abc\",\"sig\":\"def\"}]}}";

    private static BlockSnapshot head() {
        return new BlockSnapshot(Material.PLAYER_HEAD, "minecraft:player_head[powered=false,rotation=0]",
                List.of(), List.of(), List.of(), List.of(), null, List.of(), TILE);
    }

    private static BlockBreakRecord breakOf(BlockSnapshot before) {
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        return new BlockBreakRecord(EventIds.newId(), "break", now, now.plusSeconds(3600),
                Origin.player(), Source.player(UUID.randomUUID(), "Alice"),
                new BlockLocation(UUID.randomUUID(), "world", 1, 64, 1), "srv", "PLAYER_HEAD",
                before, new BlockSnapshot(Material.AIR, "minecraft:air",
                        List.of(), List.of(), List.of(), List.of(), null));
    }

    @Test
    void tileDataMakesTheSnapshotNonSimple() {
        assertThat(head().simple()).isFalse();
        assertThat(head().tileData()).isEqualTo(TILE);
        BlockSnapshot blank = new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null, List.of(), "  ");
        assertThat(blank.tileData()).as("blank payload normalised to none").isNull();
        assertThat(blank.simple()).isTrue();
    }

    // ---- record codec: Mongo documents, SQLite / MariaDB payload blobs ----

    @Test
    void recordCodecRoundTripsTileData() {
        BlockSnapshot decoded = BsonBlobs.decodeBlockSnapshot(BsonBlobs.encodeBlockSnapshot(head()));
        assertThat(decoded).isEqualTo(head());
        assertThat(decoded.simple()).isFalse();
    }

    @Test
    void recordCodecWritesSimpleFalseForTheMongoLeanStream() {
        // MongoRecordStore.emitEffect routes a side to the primitive (palette)
        // path only when its stored "simple" field is true.
        BsonDocument wrapper = readBson(Base64.getDecoder().decode(BsonBlobs.encodeBlockSnapshot(head())));
        assertThat(wrapper.getDocument("v").getBoolean("simple").getValue()).isFalse();
        assertThat(wrapper.getDocument("v").getString("tileData").getValue()).isEqualTo(TILE);
    }

    @Test
    void legacySnapshotWithoutTileDataKeyStillDecodes() {
        BlockSnapshot plainSign = new BlockSnapshot(Material.OAK_SIGN, "minecraft:oak_sign",
                List.of(), List.of("hello"), List.of(), List.of(), null, List.of());
        BsonDocument wrapper = readBson(Base64.getDecoder().decode(BsonBlobs.encodeBlockSnapshot(plainSign)));
        wrapper.getDocument("v").remove("tileData");
        String legacy = Base64.getEncoder().encodeToString(writeBson(wrapper));

        BlockSnapshot decoded = BsonBlobs.decodeBlockSnapshot(legacy);

        assertThat(decoded.tileData()).isNull();
        assertThat(decoded.signFront()).containsExactly("hello");
        assertThat(decoded).isEqualTo(plainSign);
    }

    @Test
    void wholeRecordBlobRoundTripsTileData() {
        BlockBreakRecord record = breakOf(head());
        EventRecord decoded = BsonBlobs.decodeRecordBytes(BsonBlobs.encodeRecordBytes(record));
        assertThat(decoded).isEqualTo(record);
        assertThat(((BlockBreakRecord) decoded).originalBlock().tileData()).isEqualTo(TILE);
    }

    @Test
    void legacyWholeRecordBlobWithoutTileDataStillDecodes() {
        BlockBreakRecord record = breakOf(new BlockSnapshot(Material.LECTERN,
                "minecraft:lectern[facing=north,has_book=true,powered=false]",
                List.of(), List.of(), List.of(), List.of(), null, List.of()));
        BsonDocument doc = readBson(BsonBlobs.encodeRecordBytes(record));
        doc.getDocument("originalBlock").remove("tileData");
        doc.getDocument("newBlock").remove("tileData");

        EventRecord decoded = BsonBlobs.decodeRecordBytes(writeBson(doc));

        assertThat(decoded).isEqualTo(record);
        assertThat(((BlockBreakRecord) decoded).originalBlock().tileData()).isNull();
        assertThat(((BlockBreakRecord) decoded).originalBlock().simple()).isTrue();
    }

    // ---- ClickHouse extras column ----

    @Test
    void clickHouseExtrasCarryTileDataAlone() {
        String extras = BsonBlobs.encodeBlockExtras(head());
        assertThat(extras).as("a payload-only snapshot still needs an extras blob").isNotNull();

        BlockSnapshot decoded = BsonBlobs.decodeBlockSnapshotFromColumns(
                "PLAYER_HEAD", head().blockData(), extras);

        assertThat(decoded).isEqualTo(head());
        assertThat(decoded.simple()).isFalse();
    }

    @Test
    void clickHouseLegacyExtrasWithoutTileDataStillDecode() {
        BlockSnapshot sign = new BlockSnapshot(Material.OAK_SIGN, "minecraft:oak_sign",
                List.of(), List.of("a", "b"), List.of(), List.of(), null, List.of());
        String legacyExtras = BsonBlobs.encodeBlockExtras(sign); // no tileData key written

        BlockSnapshot decoded = BsonBlobs.decodeBlockSnapshotFromColumns(
                "OAK_SIGN", "minecraft:oak_sign", legacyExtras);

        assertThat(decoded.tileData()).isNull();
        assertThat(decoded.signFront()).containsExactly("a", "b");
    }

    @Test
    void clickHousePlainBlockStillHasNoExtras() {
        assertThat(BsonBlobs.encodeBlockExtras(new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null))).isNull();
    }

    // ---- undo stacks: rollback effects ----

    @Test
    void rollbackEffectCodecRoundTripsTileData() {
        RollbackEffect effect = new RollbackEffect.BlockReplace(
                new BlockLocation(UUID.randomUUID(), "world", 3, 70, 3), null, head());
        List<RollbackEffect> decoded = BsonBlobs.decodeRollbackEffectsBase64(
                BsonBlobs.encodeRollbackEffectsBase64(List.of(effect)));
        assertThat(decoded).containsExactly(effect);
        assertThat(((RollbackEffect.BlockReplace) decoded.get(0)).replacement().tileData()).isEqualTo(TILE);
    }

    static BsonDocument readBson(byte[] bytes) {
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        try (BsonBinaryReader reader = new BsonBinaryReader(
                new ByteBufferBsonInput(new ByteBufNIO(buf)))) {
            return new BsonDocumentCodec().decode(reader, DecoderContext.builder().build());
        }
    }

    static byte[] writeBson(BsonDocument document) {
        BasicOutputBuffer buffer = new BasicOutputBuffer();
        try (BsonBinaryWriter writer = new BsonBinaryWriter(buffer)) {
            new BsonDocumentCodec().encode(writer, document, EncoderContext.builder().build());
        }
        return buffer.toByteArray();
    }
}
