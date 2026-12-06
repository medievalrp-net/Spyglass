package net.medievalrp.spyglass.plugin.command.param;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.param.QueryParamHandler.ParamContext;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import org.junit.jupiter.api.Test;

/** {@code box:} - a coordinate cuboid usable without a sender position (#386). */
class BoxParamTest {

    private static ParamContext ctx(int maxRadius) {
        return new ParamContext(null, null, maxRadius);
    }

    private static void assertRange(QueryPredicate p, String field, int lower, int upper) {
        QueryPredicate.Range range = (QueryPredicate.Range) p;
        assertThat(range.field()).isEqualTo(field);
        assertThat(range.lowerInclusive()).isEqualTo(lower);
        assertThat(range.upperInclusive()).isEqualTo(upper);
    }

    @Test
    void cornersInAnyOrderBecomeInclusiveRanges() throws Exception {
        QueryPredicate.And and = (QueryPredicate.And) new BoxParam()
                .parse("box", "40, 90, -10, 0,60,-50", ctx(500));

        assertThat(and.predicates()).hasSize(3);
        assertRange(and.predicates().get(0), "location.x", 0, 40);
        assertRange(and.predicates().get(1), "location.y", 60, 90);
        assertRange(and.predicates().get(2), "location.z", -50, -10);
    }

    @Test
    void sidesAreCappedAtTwiceMaxRadius() throws Exception {
        assertThat(new BoxParam().parse("box", "0,0,0,100,100,100", ctx(50))).isNotNull();
        assertThatThrownBy(() -> new BoxParam().parse("box", "0,0,0,101,10,10", ctx(50)))
                .isInstanceOf(ParamParseException.class)
                .hasMessageContaining("max 100 blocks per side");
    }

    @Test
    void malformedRejected() {
        BoxParam param = new BoxParam();
        assertThatThrownBy(() -> param.parse("box", "1,2,3", ctx(500)))
                .isInstanceOf(ParamParseException.class).hasMessageContaining("two corners");
        assertThatThrownBy(() -> param.parse("box", "a,b,c,d,e,f", ctx(500)))
                .isInstanceOf(ParamParseException.class);
        assertThatThrownBy(() -> param.parse("box", null, ctx(500)))
                .isInstanceOf(ParamParseException.class);
    }

    @Test
    void suppressesTheDefaultRadius() {
        assertThat(new BoxParam().suppressesDefaultRadius("box")).isTrue();
        assertThat(new BoxParam().aliases()).containsExactly("box");
    }
}
