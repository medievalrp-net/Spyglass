package net.medievalrp.spyglass.api.rollback;

import org.jetbrains.annotations.Nullable;

/**
 * A record whose effects a rollback or restore can apply.
 *
 * <p>Either method may return {@code null}: the record declines to
 * produce an effect in that direction and the row is skipped (it stays
 * fully searchable - only the apply is withheld). The first user is
 * {@link net.medievalrp.spyglass.api.event.EntityDeathRecord}, which
 * only resurrects player kills (#284): environment deaths (a zombie
 * burning at dawn, a bat in lava) must not come back on a generic area
 * rollback. A record that declines should say why through
 * {@link #declineReason()}, so the operator sees it in the summary.
 */
public interface Rollbackable {

    @Nullable RollbackEffect rollbackEffect();

    @Nullable RollbackEffect restoreEffect();

    /**
     * Why this record produces no effect, when {@link #rollbackEffect()} and
     * {@link #restoreEffect()} return {@code null}: a short, operator-facing
     * phrase that rollback summaries count and print as a skip reason
     * (for example {@code "death not caused by a player (never resurrected)"}).
     * Records with the same reason are counted together, so keep it free of
     * per-record detail. {@code null} (the default) when the record does not
     * decline, or declines without a reason worth reporting.
     */
    default @Nullable String declineReason() {
        return null;
    }
}
