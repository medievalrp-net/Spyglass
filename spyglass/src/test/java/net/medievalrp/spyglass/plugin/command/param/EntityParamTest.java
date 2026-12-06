package net.medievalrp.spyglass.plugin.command.param;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.param.QueryParamHandler.ParamContext;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import org.junit.jupiter.api.Test;

/**
 * {@link EntityParam} unit tests. EntityType is a stateless enum so no
 * Bukkit boot is required. {@code e:} matches the record's own entity
 * (the logical {@code entityType} field) or the acting entity
 * ({@code source.entityType}), by the lower-case registry key the listeners
 * store plus its namespaced form (#388).
 */
class EntityParamTest {

    private static QueryPredicate.Or or(QueryPredicate predicate) {
        assertThat(predicate).isInstanceOf(QueryPredicate.Or.class);
        return (QueryPredicate.Or) predicate;
    }

    private static List<String> fields(QueryPredicate predicate) {
        return or(predicate).predicates().stream()
                .map(p -> ((QueryPredicate.In) p).field())
                .toList();
    }

    private static List<Object> values(QueryPredicate predicate) {
        return List.copyOf(((QueryPredicate.In) or(predicate).predicates().getFirst()).values());
    }

    @Test
    void singleEntityMatchesTheEntityOrTheActorByStoredKey() throws Exception {
        QueryPredicate predicate = new EntityParam().parse("e", "horse", ctx());

        assertThat(fields(predicate)).containsExactly("entityType", "source.entityType");
        assertThat(values(predicate)).containsExactly("horse", "minecraft:horse");
        // Both branches carry the same value list.
        assertThat(((QueryPredicate.In) or(predicate).predicates().get(1)).values())
                .isEqualTo(values(predicate));
    }

    @Test
    void inputCaseAndNamespaceDoNotMatter() throws Exception {
        assertThat(values(new EntityParam().parse("e", "ZoMbIe", ctx())))
                .containsExactly("zombie", "minecraft:zombie");
        assertThat(values(new EntityParam().parse("e", "minecraft:villager", ctx())))
                .containsExactly("villager", "minecraft:villager");
    }

    @Test
    void multipleEntitiesAreOneList() throws Exception {
        QueryPredicate predicate = new EntityParam().parse("e", "zombie,skeleton,zombie", ctx());

        assertThat(values(predicate)).containsExactly(
                "zombie", "skeleton", "minecraft:zombie", "minecraft:skeleton");
    }

    @Test
    void unknownTypeRejected() {
        assertThatThrownBy(() -> new EntityParam().parse("e", "pizza_monster", ctx()))
                .isInstanceOf(ParamParseException.class)
                .hasMessageContaining("Unknown entity type");
        assertThatThrownBy(() -> new EntityParam().parse("e", "unknown", ctx()))
                .isInstanceOf(ParamParseException.class);
    }

    @Test
    void mixedValidAndInvalidRejectsOnFirstBad() {
        // Fails fast; we don't accumulate partial success and silently drop
        // the bad entry, because that would let typos pass through.
        assertThatThrownBy(() -> new EntityParam().parse("e", "zombie,not_a_thing", ctx()))
                .isInstanceOf(ParamParseException.class)
                .hasMessageContaining("not_a_thing");
    }

    @Test
    void blankValueRejected() {
        EntityParam param = new EntityParam();
        assertThatThrownBy(() -> param.parse("e", "", ctx()))
                .isInstanceOf(ParamParseException.class);
        assertThatThrownBy(() -> param.parse("e", "   ", ctx()))
                .isInstanceOf(ParamParseException.class);
        assertThatThrownBy(() -> param.parse("e", null, ctx()))
                .isInstanceOf(ParamParseException.class);
    }

    @Test
    void aliasesReturnBothShortAndLong() {
        assertThat(new EntityParam().aliases()).containsExactly("e", "entity");
    }

    private static ParamContext ctx() {
        return new ParamContext(null, null, 100);
    }
}
