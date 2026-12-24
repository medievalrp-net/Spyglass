package net.medievalrp.spyglass.plugin.worldedit;

import java.util.stream.Stream;
import org.jetbrains.annotations.ApiStatus;

/**
 * Tells whether the edit session being opened belongs to PlotSquared (#375).
 *
 * <p>FAWE runs PlotSquared's clears, swaps and copies as ordinary edit sessions
 * with no actor, so nothing on the session names PlotSquared. WorldEdit posts
 * its event on the thread that is building the session, though, so the code that
 * asked for it is still on the stack.
 */
@ApiStatus.Internal
final class PlotSquaredCaller {

    private PlotSquaredCaller() {
    }

    static boolean opensThisSession() {
        return StackWalker.getInstance().walk(frames ->
                isPlotSquared(frames.map(StackWalker.StackFrame::getClassName)));
    }

    /**
     * @param callers class names, innermost first. Only the first one outside
     *                WorldEdit, the JDK and Spyglass counts: another plugin that
     *                edits from a PlotSquared event is not PlotSquared.
     */
    static boolean isPlotSquared(Stream<String> callers) {
        return callers
                .filter(name -> !name.startsWith("java.")
                        && !name.startsWith("jdk.")
                        && !name.startsWith("com.sk89q.")
                        && !name.startsWith("com.fastasyncworldedit.core.")
                        && !name.startsWith("net.medievalrp.spyglass."))
                .findFirst()
                .filter(name -> name.startsWith("com.plotsquared.")
                        || name.startsWith("com.fastasyncworldedit.bukkit.regions.plotsquared."))
                .isPresent();
    }
}
