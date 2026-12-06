package net.medievalrp.spyglass.plugin.command.param;

import java.util.ArrayList;
import java.util.List;
import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.param.QueryParamHandler;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;

/**
 * {@code e:<type>} - records that involve an entity of that type (#388):
 * the entity the record is about (death victim, kill / hit / shot victim,
 * mount, named or spawned entity: the logical {@code entityType} field) or
 * the entity that acted (mob killer, exploding creeper or TNT:
 * {@code source.entityType}).
 *
 * <p>Live listeners store the bare lower-case registry key ({@code horse});
 * imported histories may carry the namespaced form ({@code minecraft:horse}),
 * so both are matched. The handler used to compare the upper-case enum name
 * against {@code target}, which never holds it, so {@code e:} matched nothing.
 */
public final class EntityParam implements QueryParamHandler {

    /**
     * Logical field for the record's own entity. Record shapes name it
     * differently ({@code entityType}, {@code victimType}, {@code mountType});
     * every backend maps this one name onto all of them.
     */
    public static final String ENTITY_TYPE_FIELD = "entityType";

    @Override
    public List<String> aliases() {
        return List.of("e", "entity");
    }

    @Override
    public QueryPredicate parse(String alias, String value, ParamContext context) throws ParamParseException {
        if (value == null || value.isBlank()) {
            throw new ParamParseException("Entity parameter requires a type.");
        }
        List<String> keys = new ArrayList<>();
        for (String raw : value.split(",")) {
            String key = keyOf(raw);
            if (!keys.contains(key)) {
                keys.add(key);
            }
        }
        List<String> values = new ArrayList<>(keys.size() * 2);
        values.addAll(keys);
        for (String key : keys) {
            values.add("minecraft:" + key);
        }
        List<String> copy = List.copyOf(values);
        return new QueryPredicate.Or(List.of(
                new QueryPredicate.In(ENTITY_TYPE_FIELD, copy),
                new QueryPredicate.In("source.entityType", copy)));
    }

    private static String keyOf(String raw) throws ParamParseException {
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon >= 0 && trimmed.substring(0, colon).equalsIgnoreCase("minecraft")) {
            trimmed = trimmed.substring(colon + 1);
        }
        EntityType type;
        try {
            type = EntityType.valueOf(trimmed.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ParamParseException("Unknown entity type: " + raw, ex);
        }
        if (type == EntityType.UNKNOWN) {
            throw new ParamParseException("Unknown entity type: " + raw);
        }
        return type.getKey().getKey();
    }

    @Override
    public List<String> suggestions(CommandSender sender, String input) {
        String lower = input.toLowerCase(java.util.Locale.ROOT);
        return java.util.Arrays.stream(EntityType.values())
                .map(e -> e.name().toLowerCase(java.util.Locale.ROOT))
                .filter(name -> name.startsWith(lower))
                .limit(25)
                .toList();
    }
}
