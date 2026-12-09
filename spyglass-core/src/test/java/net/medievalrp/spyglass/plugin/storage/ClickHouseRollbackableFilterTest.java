package net.medievalrp.spyglass.plugin.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import net.medievalrp.spyglass.api.event.EventCatalog;
import org.junit.jupiter.api.Test;

/**
 * The ClickHouse rollback stream filters events in SQL, so an event missing
 * from {@code ROLLBACKABLE_EVENT_FILTER} is silently never rolled back on
 * ClickHouse while SQLite/MariaDB replay it (#395). No Docker needed.
 */
class ClickHouseRollbackableFilterTest {

    private static Set<String> filterNames() {
        String sql = ClickHouseRecordStore.ROLLBACKABLE_EVENT_FILTER;
        assertThat(sql).startsWith("event IN (").endsWith(")");
        String body = sql.substring("event IN (".length(), sql.length() - 1);
        return Arrays.stream(body.split(","))
                .map(String::trim)
                .peek(literal -> assertThat(literal).startsWith("'").endsWith("'"))
                .map(literal -> literal.substring(1, literal.length() - 1))
                .collect(Collectors.toSet());
    }

    @Test
    void filterMatchesEveryRollbackableCatalogEventExactly() {
        Set<String> expected = EventCatalog.recordTypes().keySet().stream()
                .filter(EventCatalog::isRollbackable)
                .collect(Collectors.toSet());

        Set<String> actual = filterNames();

        assertThat(actual)
                .as("events EventCatalog says roll back but the ClickHouse filter drops")
                .containsAll(expected);
        assertThat(actual)
                .as("events in the ClickHouse filter that EventCatalog does not roll back")
                .allMatch(EventCatalog::isRollbackable);
        assertThat(actual).hasSameSizeAs(expected);
    }

    @Test
    void bucketEventsAreIncluded() {
        assertThat(filterNames()).contains("bucket-empty", "bucket-fill");
    }

    @Test
    void transfersAndSalvageAuditAreExcluded() {
        // Hopper flow is never replayed (#226); a salvage withdraw is an
        // audit of an item taken from a salvage snapshot, not from the world
        // container at its location (#395).
        assertThat(filterNames()).doesNotContain(
                "transfer-withdraw", "transfer-deposit", "salvage-withdraw");
    }
}
