package net.medievalrp.spyglass.plugin.storage;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.BlockSnapshot;
import net.medievalrp.spyglass.api.event.ChatRecord;
import net.medievalrp.spyglass.api.event.CommandRecord;
import net.medievalrp.spyglass.api.event.ContainerDepositRecord;
import net.medievalrp.spyglass.api.event.ContainerWithdrawRecord;
import net.medievalrp.spyglass.api.event.CustomRecord;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.EntityLifecycleRecord;
import net.medievalrp.spyglass.api.event.EntityMountRecord;
import net.medievalrp.spyglass.api.event.EntityNameRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.ItemDropRecord;
import net.medievalrp.spyglass.api.event.ItemPickupRecord;
import net.medievalrp.spyglass.api.event.JoinRecord;
import net.medievalrp.spyglass.api.event.StoredItem;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * In-memory evaluation of a predicate tree against a single record —
 * the synthesized rolled-* entries never touch the store's filters, so
 * the caller's original predicates are applied here instead, restoring
 * exact filter parity with persisted receipt rows.
 *
 * <p>An unknown or absent field evaluates to {@code null}, which makes
 * {@code Eq}/{@code In}/{@code Range} fail and {@code Exists(false)}
 * pass — the same outcomes the stores produce for NULL columns, which
 * is what a persisted receipt row would have carried for fields a
 * {@code BlockUseRecord} doesn't have.
 */
@ApiStatus.Internal
final class PredicateEvaluator {

    private PredicateEvaluator() {
    }

    static boolean matchesAll(List<QueryPredicate> predicates, EventRecord record) {
        for (QueryPredicate predicate : predicates) {
            if (!matches(predicate, record)) {
                return false;
            }
        }
        return true;
    }

    static boolean matches(QueryPredicate predicate, EventRecord record) {
        return switch (predicate) {
            case QueryPredicate.Eq eq -> equalsValue(value(record, eq.field()), eq.value());
            case QueryPredicate.In in -> {
                Object actual = value(record, in.field());
                yield in.values().stream().anyMatch(expected -> equalsValue(actual, expected));
            }
            case QueryPredicate.Range range -> {
                Object actual = value(record, range.field());
                if (actual == null) {
                    yield false;
                }
                boolean lowerOk = range.lowerInclusive() == null
                        || compare(actual, range.lowerInclusive()) >= 0;
                boolean upperOk = range.upperInclusive() == null
                        || compare(actual, range.upperInclusive()) <= 0;
                yield lowerOk && upperOk;
            }
            case QueryPredicate.Exists exists ->
                    (value(record, exists.field()) != null) == exists.expected();
            case QueryPredicate.Not not -> !matches(not.predicate(), record);
            case QueryPredicate.And and -> matchesAll(and.predicates(), record);
            case QueryPredicate.Or or ->
                    or.predicates().stream().anyMatch(p -> matches(p, record));
        };
    }

    private static boolean equalsValue(@Nullable Object actual, @Nullable Object expected) {
        if (actual == null || expected == null) {
            return actual == null && expected == null;
        }
        // Multi-valued fields (lore lines, enchant strings, container
        // items) match when ANY element matches — same semantics as the
        // Mongo array-field queries the iname:/ilore:/ench: params were
        // designed against.
        if (actual instanceof List<?> list) {
            return list.stream().anyMatch(element -> equalsValue(element, expected));
        }
        if (expected instanceof Pattern pattern) {
            return pattern.matcher(String.valueOf(actual)).find();
        }
        if (actual instanceof Number a && expected instanceof Number b) {
            return a.doubleValue() == b.doubleValue();
        }
        return Objects.equals(actual, expected);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int compare(Object actual, Object bound) {
        if (actual instanceof Number a && bound instanceof Number b) {
            return Double.compare(a.doubleValue(), b.doubleValue());
        }
        if (actual instanceof Comparable a && actual.getClass() == bound.getClass()) {
            return a.compareTo(bound);
        }
        // Incomparable shapes (e.g. Range over a UUID) — treat as
        // out-of-range rather than guessing.
        return Integer.MIN_VALUE;
    }

    private static @Nullable Object value(EventRecord record, String field) {
        return switch (field) {
            case "id" -> record.id();
            case "event" -> record.event();
            case "occurred" -> record.occurred();
            case "expiresAt" -> record.expiresAt();
            case "target" -> record.target();
            case "server" -> record.server();
            // cause: pushes these down (both are mapped columns); resolve them
            // here too so a cause: combined with a post-filtered sibling match.
            case "source.entityType" -> record.source() == null ? null : record.source().entityType();
            case "source.description" -> record.source() == null ? null : record.source().description();
            case "source.kind" -> record.source() == null ? null : record.source().kind();
            case "source.playerId" -> record.source() == null ? null : record.source().playerId();
            case "source.playerName" -> record.source() == null ? null : record.source().playerName();
            case "origin.kind" -> record.origin() == null ? null : record.origin().kind();
            case "origin.detail" -> record.origin() == null ? null : record.origin().detail();
            case "location.worldId" -> record.location() == null ? null : record.location().worldId();
            case "location.worldName" -> record.location() == null ? null : record.location().worldName();
            case "location.x" -> record.location() == null ? null : record.location().x();
            case "location.y" -> record.location() == null ? null : record.location().y();
            case "location.z" -> record.location() == null ? null : record.location().z();
            // JoinRecord-only field. ClickHouse/Mongo push `Eq("address", ...)`
            // down to a real column / BSON field; SQLite folds it into the blob
            // and resolves it HERE in the residual filter. Without this case
            // `ip:` resolved to nobody on SQLite (the join lookup matched no
            // rows), so ip: search/rollback silently returned address-only /
            // empty. Resolve it from the decoded record so ip: works on every
            // backend.
            case "address" -> record instanceof JoinRecord j ? j.address() : null;
            // Chat / command text + recipient list, same blob-folding story as
            // `address` above. ClickHouse keeps these as real columns and Mongo
            // as BSON fields, so the store pushes the predicate down there; on
            // SQLite they live inside the per-event blob, so `m:` (an Or over
            // `message`/`commandLine`) and `rcp:` (Eq/In over `recipients`) fall
            // back to this residual filter. Without these cases they resolved to
            // null and never matched, so m:/rcp: silently returned empty on
            // SQLite. `m:` covers both chat and command lines, so resolve both.
            case "message" -> messageOf(record);
            case "commandLine" -> record instanceof CommandRecord c ? c.commandLine() : null;
            case "recipients" -> record instanceof ChatRecord c ? c.recipients() : null;
            // The container's own material (#263). ClickHouse pushes this to
            // its container_type column and Mongo to the BSON field; SQLite
            // and MariaDB fold it into the blob, so the container-aware b:
            // predicate lands here as a residual filter. Null on everything
            // that is not a container transaction, which is what the b:
            // predicate's Exists guard keys on.
            // The record's own entity (#388): e: filters on this logical
            // name. ClickHouse maps it to entity_type and Mongo fans it over
            // the per-shape field names; SQLite and MariaDB keep these in the
            // blob, so they resolve it here.
            case "entityType" -> entityTypeOf(record);
            case "containerType" -> switch (record) {
                case ContainerDepositRecord c -> c.containerType();
                case ContainerWithdrawRecord w -> w.containerType();
                default -> null;
            };
            default -> itemPathValue(record, field);
        };
    }

    // ── nested item / snapshot paths (#32) ───────────────────────
    // These live in opaque blobs on ClickHouse; the store's post-filter
    // fallback (and the synthesis parity filter) resolve them here from
    // the decoded records instead.

    /**
     * The entity a record is about, across the record shapes that carry
     * one: death victim, hit / kill victim, mount, named or spawned entity.
     */
    static @Nullable String entityTypeOf(EventRecord record) {
        return switch (record) {
            case EntityDeathRecord d -> d.entityType();
            case EntityHitRecord h -> h.victimType();
            case EntityMountRecord m -> m.mountType();
            case EntityNameRecord n -> n.entityType();
            case EntityLifecycleRecord l -> l.entityType();
            default -> null;
        };
    }

    /** Freeform message text — chat and custom events both carry one. */
    private static @Nullable String messageOf(EventRecord record) {
        return switch (record) {
            case ChatRecord chat -> chat.message();
            case CustomRecord custom -> custom.message();
            default -> null;
        };
    }

    private static @Nullable Object itemPathValue(EventRecord record, String field) {
        int dot = field.indexOf('.');
        if (dot < 0) {
            return null;
        }
        String root = field.substring(0, dot);
        String rest = field.substring(dot + 1);
        return switch (root) {
            case "item" -> storedItemField(itemOf(record), rest);
            case "beforeItem" -> storedItemField(beforeItemOf(record), rest);
            case "afterItem" -> storedItemField(afterItemOf(record), rest);
            case "originalBlock" -> snapshotField(originalBlockOf(record), rest);
            case "newBlock" -> snapshotField(newBlockOf(record), rest);
            // Plugin-supplied extension fields (extensions.channel, etc.).
            case "extensions" -> record.extensions().get(rest);
            default -> null;
        };
    }

    private static @Nullable StoredItem itemOf(EventRecord record) {
        return switch (record) {
            case ItemDropRecord r -> r.item();
            case ItemPickupRecord r -> r.item();
            default -> null;
        };
    }

    private static @Nullable StoredItem beforeItemOf(EventRecord record) {
        return switch (record) {
            case ContainerDepositRecord r -> r.beforeItem();
            case ContainerWithdrawRecord r -> r.beforeItem();
            default -> null;
        };
    }

    private static @Nullable StoredItem afterItemOf(EventRecord record) {
        return switch (record) {
            case ContainerDepositRecord r -> r.afterItem();
            case ContainerWithdrawRecord r -> r.afterItem();
            default -> null;
        };
    }

    private static @Nullable BlockSnapshot originalBlockOf(EventRecord record) {
        return switch (record) {
            case BlockBreakRecord r -> r.originalBlock();
            case BlockPlaceRecord r -> r.originalBlock();
            default -> null;
        };
    }

    private static @Nullable BlockSnapshot newBlockOf(EventRecord record) {
        return switch (record) {
            case BlockBreakRecord r -> r.newBlock();
            case BlockPlaceRecord r -> r.newBlock();
            default -> null;
        };
    }

    private static @Nullable Object storedItemField(@Nullable StoredItem item, String rest) {
        if (item == null) {
            return null;
        }
        return switch (rest) {
            case "name" -> item.name();
            case "material" -> item.material();
            case "data" -> item.data();
            case "slot" -> item.slot();
            case "lore" -> item.lore();
            case "enchants" -> item.enchants();
            case "tags" -> item.tags();
            // hasMetadata() probes array non-emptiness via ".0".
            case "lore.0" -> item.lore().isEmpty() ? null : item.lore().get(0);
            case "enchants.0" -> item.enchants().isEmpty() ? null : item.enchants().get(0);
            default -> null;
        };
    }

    private static @Nullable Object snapshotField(@Nullable BlockSnapshot snapshot, String rest) {
        if (snapshot == null) {
            return null;
        }
        if (!rest.startsWith("containerItems")) {
            return null;
        }
        List<StoredItem> items = snapshot.containerItems();
        if (rest.equals("containerItems")) {
            return items;
        }
        String sub = rest.substring("containerItems.".length());
        return items.stream()
                .map(item -> storedItemField(item, sub))
                .filter(Objects::nonNull)
                .toList();
    }

}
