package net.medievalrp.spyglass.plugin.worldedit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class PlotSquaredCallerTest {

    private static final String[] SESSION = {
            "net.medievalrp.spyglass.plugin.worldedit.WorldEditSubscriber",
            "java.lang.reflect.Method",
            "com.sk89q.worldedit.util.eventbus.EventBus",
            "com.sk89q.worldedit.EditSessionBuilder"};

    private static boolean check(String... callers) {
        return PlotSquaredCaller.isPlotSquared(Stream.concat(Stream.of(SESSION), Stream.of(callers)));
    }

    @Test
    void recognisesFawesPlotClear() {
        assertThat(check("com.fastasyncworldedit.bukkit.regions.plotsquared.FaweDelegateRegionManager",
                "com.fastasyncworldedit.core.util.TaskManager", "java.lang.Thread")).isTrue();
        assertThat(check("com.plotsquared.bukkit.util.BukkitRegionManager")).isTrue();
    }

    @Test
    void ordinaryAndThirdPartyEditsAreNotPlotSquared() {
        assertThat(check()).isFalse();
        assertThat(check("com.example.arena.ArenaReset")).isFalse();
        // Another plugin editing from inside a PlotSquared event.
        assertThat(check("com.example.arena.PlotListener", "com.plotsquared.core.util.EventDispatcher"))
                .isFalse();
        assertThat(PlotSquaredCaller.opensThisSession()).isFalse();
    }
}
