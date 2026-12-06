package net.medievalrp.spyglass.plugin.storage;

import java.util.Map;
import org.jetbrains.annotations.ApiStatus;

/**
 * Maps the dotted Mongo-style field paths that {@link
 * net.medievalrp.spyglass.api.query.QueryPredicate} uses onto the
 * flat {@link ClickHouseSchema} column names.
 *
 * <p>Only the indexed / filterable scalar paths are mapped here. Deep
 * paths into the nested snapshot blobs ({@code item.name},
 * {@code beforeItem.lore}, {@code originalBlock.containerItems.lore},
 * etc.) cannot be translated — the snapshot fields live as opaque
 * BSON byte strings on the CH side and the server has no way to
 * search inside them. Those queries are rejected at translate time
 * (see {@link PredicateToSql.UnsupportedPredicateException}); the
 * caller can fall back to Mongo or warn the user that the search
 * is unsupported on the ClickHouse backend.
 */
@ApiStatus.Internal
final class ClickHouseFieldMapper {

    private static final Map<String, String> COLUMN = Map.ofEntries(
            Map.entry("id", "id"),
            Map.entry("event", "event"),
            Map.entry("occurred", "occurred"),
            Map.entry("expiresAt", "expires_at"),
            Map.entry("target", "target"),
            Map.entry("message", "message"),
            // CommandRecord's line — a flat column. Without this mapping the
            // message/content params (which OR message + commandLine) couldn't
            // push the commandLine clause down, dropping the whole search to
            // the in-memory post-filter where m:/content: silently missed.
            Map.entry("commandLine", "command_line"),
            Map.entry("origin.kind", "origin_kind"),
            Map.entry("origin.detail", "origin_detail"),
            Map.entry("source.kind", "source_kind"),
            Map.entry("source.playerId", "source_player_id"),
            Map.entry("source.playerName", "source_player_name"),
            Map.entry("source.entityId", "source_entity_id"),
            Map.entry("source.entityType", "source_entity_type"),
            Map.entry("source.pluginName", "source_plugin_name"),
            Map.entry("source.description", "source_description"),
            Map.entry("location.worldId", "location_world_id"),
            Map.entry("location.worldName", "location_world_name"),
            Map.entry("location.x", "location_x"),
            Map.entry("location.y", "location_y"),
            Map.entry("location.z", "location_z"),
            Map.entry("server", "server"),
            // ChatRecord recipients — an Array(UUID) column. PredicateToSql
            // translates membership against it with has()/hasAny() (see its
            // ARRAY_COLUMNS); without this mapping rcp: dropped to the
            // in-memory post-filter and silently matched nothing.
            Map.entry("recipients", "recipients"),
            // JoinRecord IP — a flat column on the events table; previously
            // omitted so ip:1.2.3.4 raised UnsupportedPredicateException
            // with a misleading "BSON blob" message.
            Map.entry("address", "address"),
            // Container transaction's own material (#263): a nullable
            // LowCardinality column, written since the schema's first
            // container support but unreachable by any filter until the
            // container-aware b: predicate. NULL on non-container rows,
            // which the predicate's Exists guards key on.
            Map.entry("containerType", "container_type"),
            // The record's own entity (#388): the writer stores death,
            // lifecycle and naming entityType, hit victimType and mount
            // mountType all in entity_type, so e: maps to it directly.
            Map.entry("entityType", "entity_type"));

    private ClickHouseFieldMapper() {
    }

    static String columnFor(String fieldPath) {
        return COLUMN.get(fieldPath);
    }
}
