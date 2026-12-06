package net.medievalrp.spyglass.plugin.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.MongoClientSettings;
import java.nio.file.Path;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.EntityMountRecord;
import net.medievalrp.spyglass.api.event.EntityNameRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.query.Flag;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import net.medievalrp.spyglass.api.query.QueryRequest;
import net.medievalrp.spyglass.api.query.Sort;
import net.medievalrp.spyglass.api.util.BlockLocation;
import org.bson.BsonDocument;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The logical {@code entityType} field behind {@code e:} (#388) resolves on
 * every record shape that carries an entity, on every backend's translation
 * path: in memory (SQLite / MariaDB residual), ClickHouse column mapping and
 * Mongo per-shape field fan-out.
 */
class EntityTypeFilterTest {

    static final UUID WORLD = UUID.randomUUID();
    static final Instant WHEN = Instant.parse("2026-12-01T12:00:00Z");

    static BlockLocation at(int x) {
        return new BlockLocation(WORLD, "world", x, 64, 0);
    }

    static EntityDeathRecord horseDied(int x) {
        return new EntityDeathRecord(UUID.randomUUID(), "death", WHEN, WHEN.plusSeconds(86400),
                Origin.environment("death:ENTITY_ATTACK"), Source.entity(UUID.randomUUID(), "horse"),
                at(x), "test", "zombie", "horse", UUID.randomUUID(), "zombie", "ENTITY_ATTACK", null);
    }

    static EntityHitRecord zombieKilledVillager(int x) {
        return new EntityHitRecord(UUID.randomUUID(), "mob-kill", WHEN, WHEN.plusSeconds(86400),
                Origin.environment("kill:zombie"), Source.entity(UUID.randomUUID(), "zombie"),
                at(x), "test", "villager", "villager", UUID.randomUUID(), 3.0, false, null);
    }

    static EntityMountRecord mountedHorse(int x) {
        return new EntityMountRecord(UUID.randomUUID(), "mount", WHEN, WHEN.plusSeconds(86400),
                Origin.player(), Source.player(UUID.randomUUID(), "Alex"),
                at(x), "test", "horse", "horse", UUID.randomUUID(), false);
    }

    static EntityNameRecord namedWolf(int x) {
        return new EntityNameRecord(UUID.randomUUID(), "named", WHEN, WHEN.plusSeconds(86400),
                Origin.player(), Source.player(UUID.randomUUID(), "Alex"),
                at(x), "test", "wolf", "wolf", UUID.randomUUID(), null, "Rex");
    }

    static BlockBreakRecord creeperBlast(int x) {
        BlockSnapshot stone = new BlockSnapshot(Material.STONE, "minecraft:stone",
                List.of(), List.of(), List.of(), List.of(), null);
        BlockSnapshot air = new BlockSnapshot(Material.AIR, "minecraft:air",
                List.of(), List.of(), List.of(), List.of(), null);
        return new BlockBreakRecord(UUID.randomUUID(), "break", WHEN, WHEN.plusSeconds(86400),
                Origin.environment("entity-explode:creeper"), Source.entity(UUID.randomUUID(), "creeper"),
                at(x), "test", "STONE", stone, air);
    }

    /** What EntityParam builds for e:<key>. */
    static QueryPredicate entity(String key) {
        List<String> values = List.of(key, "minecraft:" + key);
        return new QueryPredicate.Or(List.of(
                new QueryPredicate.In("entityType", values),
                new QueryPredicate.In("source.entityType", values)));
    }

    @Test
    void evaluatorResolvesEveryEntityRecordShape() {
        assertThat(PredicateEvaluator.entityTypeOf(horseDied(1))).isEqualTo("horse");
        assertThat(PredicateEvaluator.entityTypeOf(zombieKilledVillager(1))).isEqualTo("villager");
        assertThat(PredicateEvaluator.entityTypeOf(mountedHorse(1))).isEqualTo("horse");
        assertThat(PredicateEvaluator.entityTypeOf(namedWolf(1))).isEqualTo("wolf");
        assertThat(PredicateEvaluator.entityTypeOf(creeperBlast(1))).isNull();
    }

    @Test
    void evaluatorMatchesTheEntityOrTheActingEntity() {
        assertThat(PredicateEvaluator.matches(entity("horse"), horseDied(1))).isTrue();
        assertThat(PredicateEvaluator.matches(entity("horse"), mountedHorse(1))).isTrue();
        assertThat(PredicateEvaluator.matches(entity("villager"), zombieKilledVillager(1))).isTrue();
        // The zombie acted (source), so e:zombie finds its kill too.
        assertThat(PredicateEvaluator.matches(entity("zombie"), zombieKilledVillager(1))).isTrue();
        assertThat(PredicateEvaluator.matches(entity("creeper"), creeperBlast(1))).isTrue();
        assertThat(PredicateEvaluator.matches(entity("horse"), namedWolf(1))).isFalse();
    }

    @Test
    void clickHouseMapsEntityTypeToItsColumn() {
        assertThat(ClickHouseFieldMapper.columnFor("entityType")).isEqualTo("entity_type");
        String sql = new PredicateToSql().translate(List.of(entity("horse")));
        assertThat(sql).contains("entity_type").contains("source_entity_type").contains("'horse'");
    }

    @Test
    void mongoFansEntityTypeOverEveryShapesFieldName() {
        BsonDocument doc = new PredicateToBson().translate(entity("horse"))
                .toBsonDocument(BsonDocument.class, MongoClientSettings.getDefaultCodecRegistry());
        String json = doc.toJson();
        assertThat(json).contains("\"entityType\"").contains("\"victimType\"")
                .contains("\"mountType\"").contains("\"source.entityType\"");
    }

    @Test
    void sqliteStoreFindsEntityRecordsThroughTheResidualFilter(@TempDir Path dir) {
        SqliteRecordStore store = new SqliteRecordStore(dir.resolve("spyglass.db"));
        try {
            store.save(List.of(horseDied(1), zombieKilledVillager(2), mountedHorse(3),
                    namedWolf(4), creeperBlast(5)));

            assertThat(xs(store, entity("horse"))).containsExactly(1, 3);
            assertThat(xs(store, entity("villager"))).containsExactly(2);
            assertThat(xs(store, entity("creeper"))).containsExactly(5);
            assertThat(xs(store, new QueryPredicate.And(List.of(
                    new QueryPredicate.Eq("event", "death"), entity("horse"))))).containsExactly(1);
        } finally {
            store.close();
        }
    }

    private static List<Integer> xs(SqliteRecordStore store, QueryPredicate predicate) {
        QueryRequest request = new QueryRequest(List.of(predicate), Sort.NEWEST_FIRST, 100,
                EnumSet.of(Flag.NO_GROUP), false);
        return store.query(request).records().stream()
                .map(EventRecord::location).map(BlockLocation::x).sorted().toList();
    }
}
