package net.medievalrp.spyglass.plugin.command.param;

import java.util.List;
import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.param.QueryParamHandler;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import net.medievalrp.spyglass.api.util.BlockLocation;
import org.bukkit.command.CommandSender;

/**
 * {@code r:<blocks>} - a cube of that half-width around the sender, or
 * {@code r:<blocks>@<x>,<y>,<z>} around an explicit centre (#386), which
 * also works from the console, RCON and command blocks. The explicit form
 * carries no world of its own: {@link QueryStringParser} takes it from
 * {@code w:}, falls back to a located sender's world, and refuses an
 * unlocated sender without {@code w:}. Both forms reject a radius above
 * {@code limits.max-radius}, as {@link BoxParam} rejects an oversized box:
 * a silent clamp made a rollback look like a partial restore (#391).
 */
public final class RadiusParam implements QueryParamHandler {

    private static final java.util.regex.Pattern CENTRE = java.util.regex.Pattern.compile(
            "^\\s*(-?\\d{1,8})\\s*,\\s*(-?\\d{1,8})\\s*,\\s*(-?\\d{1,8})\\s*$");

    @Override
    public List<String> aliases() {
        return List.of("r", "radius");
    }

    @Override
    public QueryPredicate parse(String alias, String value, ParamContext context) throws ParamParseException {
        if (value == null || value.isBlank()) {
            throw new ParamParseException("Radius must be a number.");
        }
        int at = value.indexOf('@');
        String radiusText = at >= 0 ? value.substring(0, at) : value;
        int radius;
        try {
            radius = Integer.parseInt(radiusText.trim());
        } catch (NumberFormatException ex) {
            throw new ParamParseException("Radius must be a number.", ex);
        }
        if (radius <= 0) {
            throw new ParamParseException("Radius must be positive.");
        }
        if (radius > context.maxRadius()) {
            throw new ParamParseException("Radius " + radius + " is above the maximum of "
                    + context.maxRadius() + " (limits.max-radius).");
        }
        if (at >= 0) {
            java.util.regex.Matcher centre = CENTRE.matcher(value.substring(at + 1));
            if (!centre.matches()) {
                throw new ParamParseException(
                        "Radius centre must be x,y,z, for example r:20@100,64,-200.");
            }
            return cubeAround(Integer.parseInt(centre.group(1)), Integer.parseInt(centre.group(2)),
                    Integer.parseInt(centre.group(3)), radius);
        }
        BlockLocation origin = context.senderLocation();
        if (origin == null) {
            throw new ParamParseException("Radius requires a located sender. From the console,"
                    + " give a centre and a world: r:" + radius + "@<x>,<y>,<z> w:<world>.");
        }
        return groupAround(origin, radius);
    }

    /** True for the {@code r:N@x,y,z} form, whose world the parser supplies. */
    public static boolean hasExplicitCentre(String value) {
        return value != null && value.indexOf('@') >= 0;
    }

    /** World-less cube around a coordinate; the caller adds the world. */
    public static QueryPredicate cubeAround(int x, int y, int z, int radius) {
        return new QueryPredicate.And(List.of(
                new QueryPredicate.Range("location.x", x - radius, x + radius),
                new QueryPredicate.Range("location.y", y - radius, y + radius),
                new QueryPredicate.Range("location.z", z - radius, z + radius)));
    }

    public static QueryPredicate groupAround(BlockLocation origin, int radius) {
        if (radius == 0) {
            return new QueryPredicate.And(List.of(
                    new QueryPredicate.Eq("location.worldId", origin.worldId()),
                    new QueryPredicate.Eq("location.x", origin.x()),
                    new QueryPredicate.Eq("location.y", origin.y()),
                    new QueryPredicate.Eq("location.z", origin.z())));
        }
        return new QueryPredicate.And(List.of(
                new QueryPredicate.Eq("location.worldId", origin.worldId()),
                new QueryPredicate.Range("location.x", origin.x() - radius, origin.x() + radius),
                new QueryPredicate.Range("location.y", origin.y() - radius, origin.y() + radius),
                new QueryPredicate.Range("location.z", origin.z() - radius, origin.z() + radius)));
    }

    @Override
    public boolean suppressesDefaultRadius(String alias) {
        return true;
    }

    @Override
    public List<String> suggestions(CommandSender sender, String input) {
        if (input.isEmpty()) {
            return List.of("5", "10", "25", "50");
        }
        return List.of();
    }
}
