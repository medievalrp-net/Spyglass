package net.medievalrp.spyglass.plugin.command.param;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.medievalrp.spyglass.api.param.ParamParseException;
import net.medievalrp.spyglass.api.param.QueryParamHandler;
import net.medievalrp.spyglass.api.query.QueryPredicate;
import org.bukkit.command.CommandSender;

/**
 * {@code box:<x1>,<y1>,<z1>,<x2>,<y2>,<z2>} - every block between two corners,
 * inclusive, in any order (#386). Needs no sender position, so it bounds a
 * search or rollback from the console and RCON. Like {@code r:N@x,y,z} it
 * carries no world: {@link QueryStringParser} takes it from {@code w:} or a
 * located sender's world. Each side may span at most twice
 * {@code limits.max-radius}, the same cap as a WorldEdit selection
 * ({@code -we}); a larger box is refused rather than clamped, since a
 * silently shrunk box would roll back a different area than the one typed.
 */
public final class BoxParam implements QueryParamHandler {

    private static final String NUMBER = "\\s*(-?\\d{1,8})\\s*";
    private static final Pattern CORNERS = Pattern.compile(
            "^" + NUMBER + "," + NUMBER + "," + NUMBER + "," + NUMBER + "," + NUMBER + "," + NUMBER + "$");

    @Override
    public List<String> aliases() {
        return List.of("box");
    }

    @Override
    public QueryPredicate parse(String alias, String value, ParamContext context) throws ParamParseException {
        Matcher m = value == null ? null : CORNERS.matcher(value);
        if (m == null || !m.matches()) {
            throw new ParamParseException(
                    "box needs two corners: box:x1,y1,z1,x2,y2,z2, for example box:0,60,0,40,90,40.");
        }
        int[] c = new int[6];
        for (int i = 0; i < 6; i++) {
            c[i] = Integer.parseInt(m.group(i + 1));
        }
        int minX = Math.min(c[0], c[3]);
        int maxX = Math.max(c[0], c[3]);
        int minY = Math.min(c[1], c[4]);
        int maxY = Math.max(c[1], c[4]);
        int minZ = Math.min(c[2], c[5]);
        int maxZ = Math.max(c[2], c[5]);
        long maxSpan = 2L * context.maxRadius();
        long spanX = (long) maxX - minX;
        long spanY = (long) maxY - minY;
        long spanZ = (long) maxZ - minZ;
        if (spanX > maxSpan || spanY > maxSpan || spanZ > maxSpan) {
            throw new ParamParseException("box too large (max " + maxSpan
                    + " blocks per side; got " + spanX + "x" + spanY + "x" + spanZ + ").");
        }
        return new QueryPredicate.And(List.of(
                new QueryPredicate.Range("location.x", minX, maxX),
                new QueryPredicate.Range("location.y", minY, maxY),
                new QueryPredicate.Range("location.z", minZ, maxZ)));
    }

    @Override
    public boolean suppressesDefaultRadius(String alias) {
        return true;
    }

    @Override
    public List<String> suggestions(CommandSender sender, String input) {
        return List.of();
    }
}
