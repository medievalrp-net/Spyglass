package net.medievalrp.spyglass.plugin.command.render;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.medievalrp.spyglass.api.SpyglassApi;
import net.medievalrp.spyglass.api.event.BlockBreakRecord;
import net.medievalrp.spyglass.api.event.BlockPlaceRecord;
import net.medievalrp.spyglass.api.event.ChatRecord;
import net.medievalrp.spyglass.api.event.CommandRecord;
import net.medievalrp.spyglass.api.event.BlockUseRecord;
import net.medievalrp.spyglass.api.event.ContainerDepositRecord;
import net.medievalrp.spyglass.api.event.ContainerInteractRecord;
import net.medievalrp.spyglass.api.event.ContainerWithdrawRecord;
import net.medievalrp.spyglass.api.event.CustomRecord;
import net.medievalrp.spyglass.api.event.EntityDeathRecord;
import net.medievalrp.spyglass.api.event.EntityHitRecord;
import net.medievalrp.spyglass.api.event.EntityMountRecord;
import net.medievalrp.spyglass.api.event.EntityNameRecord;
import net.medievalrp.spyglass.api.event.EventRecord;
import net.medievalrp.spyglass.api.event.ItemDropRecord;
import net.medievalrp.spyglass.api.event.ItemPickupRecord;
import net.medievalrp.spyglass.api.event.JoinRecord;
import net.medievalrp.spyglass.api.event.Origin;
import net.medievalrp.spyglass.api.event.QuitRecord;
import net.medievalrp.spyglass.api.event.RollbackOpRecord;
import net.medievalrp.spyglass.api.event.Source;
import net.medievalrp.spyglass.api.event.StoredItem;
import net.medievalrp.spyglass.api.event.TeleportRecord;
import net.medievalrp.spyglass.api.extension.DisplayRenderer;
import net.medievalrp.spyglass.api.query.QueryResult;
import net.medievalrp.spyglass.api.util.BlockLocation;
import net.medievalrp.spyglass.plugin.config.SpyglassConfig;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class ResultRenderer {

    private final SpyglassApi api;
    public void setConfig(SpyglassConfig config) { this.config = config; }

    private volatile SpyglassConfig config;

    public ResultRenderer(SpyglassApi api, SpyglassConfig config) {
        this.api = api;
        this.config = config;
    }

    /** Stand-in shown where a join IP would render when the viewer
     *  lacks {@code spyglass.search.ip} (#48). */
    public static final String IP_HIDDEN = "(ip hidden)";

    public Component renderAggregation(QueryResult.RecordAggregation aggregation,
                                       java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> flags,
                                       boolean showIp) {
        return renderAggregation(aggregation, flags, showIp, false);
    }

    public Component renderAggregation(QueryResult.RecordAggregation aggregation,
                                       java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> flags,
                                       boolean showIp, boolean rolledBack) {
        EventRecord sample = aggregation.sample();
        long count = aggregation.count();
        java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> safe = flags == null
                ? java.util.EnumSet.noneOf(net.medievalrp.spyglass.api.query.Flag.class)
                : flags;
        // Aggregations span multiple locations; `-ex` location-append is
        // skipped because any one sample.location() would be misleading.
        // The flags ride through so the drill-down click command can
        // carry the parent search's scope (notably -g) forward.
        return line(sample, count, true, false, safe, showIp, rolledBack, true);
    }

    public Component renderSingle(EventRecord record, java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> flags,
                                  boolean showIp) {
        return renderSingle(record, flags, showIp, false);
    }

    public Component renderSingle(EventRecord record, java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> flags,
                                  boolean showIp, boolean rolledBack) {
        java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> safe = flags == null
                ? java.util.EnumSet.noneOf(net.medievalrp.spyglass.api.query.Flag.class)
                : flags;
        boolean extended = safe.contains(net.medievalrp.spyglass.api.query.Flag.EXTENDED);
        return line(record, 1, false, extended, safe, showIp, rolledBack, true);
    }

    /** A row for the /sg ptool wand (#402): no IP and no raw metadata (item
     *  tags, extensions), whoever is looking. */
    public Component renderForPlayerTool(EventRecord record, boolean rolledBack) {
        return line(record, 1, false, false,
                java.util.EnumSet.of(net.medievalrp.spyglass.api.query.Flag.NO_GROUP),
                false, rolledBack, false);
    }

    private Component line(EventRecord record, long count, boolean grouped, boolean extended,
                           java.util.EnumSet<net.medievalrp.spyglass.api.query.Flag> flags,
                           boolean showIp, boolean rolledBack, boolean showMetadata) {
        // v1 grouped: "= (24/4/26) SOURCE verb [qty ]TARGET xCOUNT TIME"
        // v1 ungrouped: "= SOURCE verb [qty ]TARGET TIME"
        var builder = Component.text()
                .append(Component.text("= ", NamedTextColor.GRAY));
        if (grouped) {
            builder.append(Component.text("(" + shortDate(record.occurred()) + ") ",
                    NamedTextColor.GRAY));
        }
        String tag = originTag(record.origin());
        if (!tag.isEmpty()) {
            builder.append(Component.text(tag + " ", NamedTextColor.AQUA));
        }
        // Extension-supplied leading tags (e.g. WhisperNet's channel) render
        // between the origin tag and the actor name. Components arrive
        // fully formed; we just space them out.
        for (Component leadingTag : leadingTags(record)) {
            builder.append(leadingTag).append(Component.space());
        }
        // A break whose block became something other than air is a change,
        // not a removal: a silverfish infesting stone, a sheep eating grass
        // (#393). Render "SILVERFISH turned STONE into INFESTED_STONE".
        String changedInto = changedInto(record);
        builder.append(Component.text(displaySourceName(record), NamedTextColor.GREEN))
                .append(Component.text(" " + (changedInto == null ? verb(record) : CHANGE_VERB),
                        NamedTextColor.WHITE));
        int qty = quantityOf(record);
        if (qty > 0) {
            builder.append(Component.text(" " + qty, NamedTextColor.GREEN));
        }
        // Target span: skipped entirely when the record has nothing
        // useful to put there (e.g. QuitRecord), otherwise rendered as
        // " TARGET" with a single leading space so the line stays
        // tidy regardless of whether quantity/target are present.
        String targetText = targetOf(record, showIp);
        if (changedInto != null) {
            targetText = targetText + " into " + changedInto;
        }
        if (!targetText.isEmpty()) {
            Component defaultTarget = Component.text(" " + targetText, NamedTextColor.AQUA);
            java.util.Optional<DisplayRenderer> custom = api == null
                    ? java.util.Optional.empty()
                    : api.displayRenderer(record.event());
            Component target = custom
                    .map(renderer -> {
                        try {
                            return renderer.renderTarget(record, defaultTarget, flags);
                        } catch (RuntimeException ex) {
                            return defaultTarget;
                        }
                    })
                    .orElse(defaultTarget);
            builder.append(target);
        }
        if (grouped) {
            builder.append(Component.text(" x" + count, NamedTextColor.GREEN));
        }
        builder.append(Component.text(" " + timeAgo(record.occurred()), NamedTextColor.WHITE))
                .hoverEvent(HoverEvent.showText(hover(record, count, showIp, showMetadata)));
        if (grouped) {
            // Grouped result: click drills down into the per-player,
            // per-event stream. Matches v1's buildDetailCommand shape.
            // Carry -g forward when the parent search was global: the
            // drill-down command has no location predicate, so without
            // -g the re-parse re-applies the default radius around the
            // operator's *current* position and finds nothing — the
            // grouped rows were gathered globally, not near the operator.
            String drill = "/spyglass search "
                    + "a:" + record.event()
                    + " p:" + record.sourceName()
                    + " -ng";
            if (flags.contains(net.medievalrp.spyglass.api.query.Flag.GLOBAL)) {
                drill += " -g";
            }
            builder.clickEvent(ClickEvent.runCommand(drill));
        } else if (record.location() != null) {
            // Single record: click teleports the operator to the scene.
            builder.clickEvent(teleportClick(record.location()));
        }
        if (extended && record.location() != null) {
            // v1's `-ex`: a second inline gray line showing coordinates,
            // also clickable for teleport (redundant with the main line
            // click but consistent with v1's DataHelper.buildLocation).
            builder.append(Component.newline())
                    .append(Component.text(
                                    " - (x: " + record.location().x()
                                            + " y: " + record.location().y()
                                            + " z: " + record.location().z()
                                            + " world: " + record.location().worldName() + ")",
                                    NamedTextColor.GRAY)
                            .clickEvent(teleportClick(record.location()))
                            .hoverEvent(HoverEvent.showText(
                                    Component.text("Click to teleport", NamedTextColor.GRAY))));
        }
        Component rendered = builder.asComponent();
        // A reverted record renders muted so "already rolled back" reads at a
        // glance, CoreProtect-style (#319): default gray + struck through +
        // italic on the content, while the leading "= " marker keeps its
        // normal styling.
        return rolledBack ? mutedRolledBack(rendered) : rendered;
    }

    /**
     * Mute a finished row: leave the leading "= " marker (the first child)
     * alone, and gray + strike-through + italicize everything after it. The
     * click and hover ride in the root/child styles and survive the recolor;
     * the hover tooltip is not a child, so it keeps its own colors.
     */
    private static Component mutedRolledBack(Component row) {
        List<Component> children = row.children();
        if (children.isEmpty()) {
            return row;
        }
        List<Component> muted = new ArrayList<>(children.size());
        muted.add(children.get(0)); // "= " marker stays normal - not struck
        for (int index = 1; index < children.size(); index++) {
            muted.add(muteDeep(children.get(index)));
        }
        return row.children(muted);
    }

    /**
     * Default gray + struck through + italic, applied to every node so it
     * overrides the per-span green/aqua/white. No bold.
     */
    private static Component muteDeep(Component component) {
        Component restyled = component.color(NamedTextColor.GRAY)
                .decorate(TextDecoration.STRIKETHROUGH)
                .decorate(TextDecoration.ITALIC);
        if (component.children().isEmpty()) {
            return restyled;
        }
        List<Component> children = new ArrayList<>(component.children().size());
        for (Component child : component.children()) {
            children.add(muteDeep(child));
        }
        return restyled.children(children);
    }

    /**
     * Leading tags contributed by a registered {@link DisplayRenderer} for
     * this record's event. Mirrors the {@code renderTarget} contract: a
     * {@code null} return or a thrown {@link RuntimeException} yields no tags.
     */
    private List<Component> leadingTags(EventRecord record) {
        if (api == null) {
            return List.of();
        }
        return api.displayRenderer(record.event())
                .map(renderer -> {
                    try {
                        List<Component> tags = renderer.leadingTags(record);
                        return tags == null ? List.<Component>of() : tags;
                    } catch (RuntimeException ex) {
                        return List.<Component>of();
                    }
                })
                .orElse(List.of());
    }

    private static ClickEvent teleportClick(BlockLocation loc) {
        return ClickEvent.runCommand("/spyglass tele "
                + loc.worldId() + " " + loc.x() + " " + loc.y() + " " + loc.z());
    }

    private static String shortDate(Instant occurred) {
        return occurred.atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("d/M/yy"));
    }

    public static Component pageHeader(int page, int totalPages, int totalResults) {
        // Each arrow only renders when there's a page to go to. On page 1
        // the left disappears entirely; on the last page the right does.
        // Single-page results show no arrows at all.
        net.kyori.adventure.text.TextComponent.Builder builder = Component.text()
                .append(Component.text("«", NamedTextColor.GREEN))
                .append(Component.text("Spyglass", NamedTextColor.AQUA))
                .append(Component.text("»", NamedTextColor.GREEN))
                .append(Component.text(" ", NamedTextColor.WHITE))
                .append(Component.text(
                        "(page " + page + "/" + totalPages + " - " + totalResults + " results)",
                        NamedTextColor.GRAY));
        if (page > 1) {
            builder.append(Component.text(" ", NamedTextColor.WHITE))
                    .append(navButton("←", page - 1));
        }
        if (page < totalPages) {
            builder.append(Component.text(" ", NamedTextColor.WHITE))
                    .append(navButton("→", page + 1));
        }
        return builder.asComponent();
    }

    private static Component navButton(String arrow, int targetPage) {
        Component label = Component.text()
                .append(Component.text("[", NamedTextColor.RED))
                .append(Component.text(arrow, NamedTextColor.RED))
                .append(Component.text("]", NamedTextColor.RED))
                .asComponent();
        return label
                .clickEvent(ClickEvent.runCommand("/spyglass page " + targetPage))
                .hoverEvent(HoverEvent.showText(
                        Component.text("Page " + targetPage, NamedTextColor.RED)));
    }

    private Component hover(EventRecord record, long count, boolean showIp, boolean showMetadata) {
        List<Component> lines = new ArrayList<>();
        lines.add(kv("Source", record.sourceName()));
        lines.add(kv("Event", record.event()));
        if (count > 1) {
            lines.add(kv("Count", String.valueOf(count)));
        }
        lines.add(kv("Target", targetOf(record, showIp)));
        String changedInto = changedInto(record);
        if (changedInto != null) {
            lines.add(kv("Became", changedInto));
        }
        lines.add(kv("When", fullTimestamp(record.occurred())));
        lines.add(kv("Origin", originText(record.origin())));
        lines.add(kv("Location", locationText(record.location())));
        if (record.server() != null && !record.server().isBlank()) {
            lines.add(kv("Server", record.server()));
        }
        if (record instanceof ChatRecord chat && !chat.recipients().isEmpty()) {
            lines.add(kv("Recipients", recipientNames(chat.recipients())));
        }
        if (record instanceof CommandRecord command) {
            lines.add(kv("Line", command.commandLine()));
        }
        if (record instanceof JoinRecord join && !join.address().isBlank()) {
            lines.add(kv("IP", showIp ? join.address() : IP_HIDDEN));
        }
        if (record instanceof EntityHitRecord hit) {
            lines.add(kv("Damage", String.format(Locale.ROOT, "%.1f", hit.damage())));
            if (hit.projectile()) {
                lines.add(kv("Weapon", hit.projectileType() == null
                        ? "projectile" : upperOrEmpty(hit.projectileType())));
            }
        }
        if (record instanceof EntityDeathRecord death && death.damageCause() != null
                && !death.damageCause().isBlank()) {
            lines.add(kv("Cause", death.damageCause()));
        }
        if (record instanceof TeleportRecord tp && tp.cause() != null && !tp.cause().isBlank()) {
            lines.add(kv("Via", tp.cause()));
        }
        // Plugin-supplied extension fields (e.g. a chat channel) get their own
        // hover line, so they're visible even with no DisplayRenderer registered.
        if (showMetadata) {
            record.extensions().forEach((key, value) -> lines.add(kv(capitalizeKey(key), value)));
        }
        // Custom item detail (name / lore / enchants) for the item this record
        // is about — lets an operator tell one IRON_HORSE_ARMOR apart from the
        // next. Vanilla items contribute nothing.
        appendItemDetail(lines, record, showMetadata);
        // Append extra hover lines from a registered DisplayRenderer, if any.
        if (api != null) {
            api.displayRenderer(record.event()).ifPresent(renderer -> {
                try {
                    lines.addAll(renderer.hoverLines(record));
                } catch (RuntimeException ignored) {
                }
            });
        }

        Component hover = Component.empty();
        for (int index = 0; index < lines.size(); index++) {
            if (index > 0) {
                hover = hover.append(Component.newline());
            }
            hover = hover.append(lines.get(index));
        }
        return hover;
    }

    private String verb(EventRecord record) {
        return config.pastTense(record.event());
    }

    /** Verb for a {@code break} that left a block behind (#393). */
    static final String CHANGE_VERB = "turned";

    /**
     * The material a {@code break} record's block became, when that is not
     * air and differs from the target: an in-place mob transformation logged
     * as a break (#377). {@code null} for everything else, including other
     * break-shaped events ({@code flow}, {@code decay}, ...), whose
     * after-state is not a transformation, and rows read without snapshots.
     */
    static String changedInto(EventRecord record) {
        if (!(record instanceof BlockBreakRecord breakRec) || !"break".equals(breakRec.event())) {
            return null;
        }
        net.medievalrp.spyglass.api.event.BlockSnapshot after = breakRec.newBlock();
        if (after == null || after.material() == null) {
            return null;
        }
        org.bukkit.Material material = after.material();
        if (material == org.bukkit.Material.AIR || material == org.bukkit.Material.CAVE_AIR
                || material == org.bukkit.Material.VOID_AIR) {
            return null;
        }
        String name = material.name();
        return name.equalsIgnoreCase(breakRec.target()) ? null : name;
    }

    /** Hover lore lines are capped so a heavily-flavored RP item can't
     *  produce a screen-filling tooltip. */
    private static final int MAX_LORE_LINES = 12;

    /** Custom-data ({@code tags}) can run to kilobytes; the hover shows a
     *  preview and trusts {@code itags:} for the full search. */
    private static final int MAX_TAGS_HOVER = 128;

    /**
     * The item a record is "about", for hover detail: the deposited item
     * for a deposit, the withdrawn item for a withdraw, the dropped /
     * picked-up item otherwise. {@code null} for records carrying no item.
     */
    private static StoredItem subjectItem(EventRecord record) {
        return switch (record) {
            case ContainerDepositRecord deposit ->
                    deposit.afterItem() != null ? deposit.afterItem() : deposit.beforeItem();
            case ContainerWithdrawRecord withdraw ->
                    withdraw.beforeItem() != null ? withdraw.beforeItem() : withdraw.afterItem();
            case ItemDropRecord drop -> drop.item();
            case ItemPickupRecord pickup -> pickup.item();
            default -> null;
        };
    }

    /**
     * Append "Item Name" / "Enchants" / "Tags" / "Lore" hover lines for the
     * record's subject item when it carries custom metadata. Plain-text
     * projections only (colors were stripped at record time); a vanilla item
     * with no name, lore, enchants, or custom data adds nothing.
     */
    private static void appendItemDetail(List<Component> lines, EventRecord record, boolean showTags) {
        StoredItem item = subjectItem(record);
        if (item == null) {
            return;
        }
        boolean hasName = item.name() != null && !item.name().isBlank();
        boolean hasLore = !item.lore().isEmpty();
        boolean hasEnchants = !item.enchants().isEmpty();
        boolean hasTags = showTags && item.tags() != null && !item.tags().isBlank();
        if (!hasName && !hasLore && !hasEnchants && !hasTags) {
            return;
        }
        if (hasName) {
            lines.add(kv("Item Name", item.name()));
        }
        if (hasEnchants) {
            lines.add(kv("Enchants", String.join(", ", item.enchants())));
        }
        if (hasTags) {
            // The full custom_data is searchable via itags:; the hover only
            // previews it so a kilobyte NBT blob can't blow up the tooltip.
            String tags = item.tags();
            String preview = tags.length() > MAX_TAGS_HOVER
                    ? tags.substring(0, MAX_TAGS_HOVER) + "…"
                    : tags;
            lines.add(kv("Tags", preview));
        }
        if (hasLore) {
            lines.add(Component.text("Lore:", NamedTextColor.GRAY));
            List<String> lore = item.lore();
            int shown = Math.min(lore.size(), MAX_LORE_LINES);
            for (int index = 0; index < shown; index++) {
                lines.add(Component.text("  " + lore.get(index), NamedTextColor.GRAY));
            }
            if (lore.size() > MAX_LORE_LINES) {
                lines.add(Component.text("  … (+" + (lore.size() - MAX_LORE_LINES) + " more)",
                        NamedTextColor.DARK_GRAY));
            }
        }
    }

    /**
     * Source-name display rule: keep player names verbatim (case
     * matters — "Itdontmatta" is the actual identity), but uppercase
     * everything else (entity types, env descriptions like "fire" /
     * "lava", console, command_block) so they read as identifiers
     * matching the uppercase target style ("FIRE broke SHORT_GRASS"
     * rather than "fire broke SHORT_GRASS").
     */
    private static String displaySourceName(EventRecord record) {
        Source source = record.source();
        String name = record.sourceName();
        if (source == null || name == null) {
            return name;
        }
        if (Source.PLAYER.equals(source.kind())) {
            return name;
        }
        return name.toUpperCase(Locale.ROOT);
    }

    /** Defensive uppercase for entity-type / target tokens that are
     *  conventionally uppercase but might come back lowercase from
     *  legacy data. */
    private static String upperOrEmpty(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }

    /** "ITEM IN CONTAINER" — appends the container type to the
     *  deposit / withdraw target so the line reads like
     *  "itdontmatta deposited ACTIVATOR_RAIL IN HOPPER". Falls
     *  back to just the item if container type is unknown. */
    private static String withContainer(String item, String containerType) {
        if (containerType == null || containerType.isBlank()) {
            return item;
        }
        return item + " IN " + containerType;
    }

    /** Full command line with one leading slash. Player lines already
     *  carry the slash, console lines don't; legacy rows without a
     *  stored line fall back to the command head. */
    private static String commandText(CommandRecord command) {
        String line = command.commandLine();
        if (line == null || line.isBlank()) {
            return "/" + command.target();
        }
        return line.startsWith("/") ? line : "/" + line;
    }

    private static String targetOf(EventRecord record, boolean showIp) {
        return switch (record) {
            case BlockBreakRecord breakRec -> breakRec.target();
            case BlockPlaceRecord placeRec -> placeRec.target();
            case ContainerDepositRecord deposit -> withContainer(deposit.target(), deposit.containerType());
            case ContainerWithdrawRecord withdraw -> withContainer(withdraw.target(), withdraw.containerType());
            case ContainerInteractRecord interact -> interact.target();
            case BlockUseRecord use -> use.target();
            // One row per rollback/restore/undo operation (#22); the
            // mode rides in target. Renders "<operator> ran ROLLBACK".
            case RollbackOpRecord op -> upperOrEmpty(op.mode());
            case ChatRecord chat -> chatText(chat);
            // Generic integrator event: render "target: message" (like chat),
            // so a voice transcript reads "spoke voice to 3 players: <text>".
            case CustomRecord custom -> customText(custom);
            case CommandRecord command -> commandText(command);
            // Join's "target" in the data model is the player's own
            // name, which duplicates the source — show the IP instead
            // so the line reads "<player> joined <ip>". Quit has no
            // companion field so the target span gets suppressed
            // entirely (the line() builder skips empty targets).
            case JoinRecord join -> join.address() == null || join.address().isEmpty()
                    ? ""
                    : (showIp ? join.address() : IP_HIDDEN);
            case QuitRecord quit -> "";
            case ItemDropRecord drop -> drop.target();
            case ItemPickupRecord pickup -> pickup.target();
            case TeleportRecord tp -> tp.target() + " via " + tp.cause();
            // Entity events: bukkit EntityType names are conventionally
            // uppercase (ZOMBIE, SNIFFER, etc.). Display lowercase /
            // mixed-case incoming values uppercased for consistency.
            // Damage / damage-cause / projectile detail moves to the
            // hover so the inline form matches "<src> hit TARGET TIME"
            // — not "<src> hit TARGET for 1.0 TIME".
            case net.medievalrp.spyglass.api.event.EntityLifecycleRecord decoration -> upperOrEmpty(decoration.target());
            case EntityDeathRecord death -> upperOrEmpty(death.target());
            case EntityHitRecord hit -> upperOrEmpty(hit.target());
            case EntityMountRecord mount ->
                    (mount.dismount() ? "dismounted " : "mounted ") + upperOrEmpty(mount.target());
            case EntityNameRecord named -> {
                String arrow = named.oldName() == null
                        ? "→ " + named.newName()
                        : "'" + named.oldName() + "' → '" + named.newName() + "'";
                yield upperOrEmpty(named.target()) + " " + arrow;
            }
        };
    }

    private static int quantityOf(EventRecord record) {
        return switch (record) {
            case ContainerDepositRecord deposit -> deposit.amount();
            case ContainerWithdrawRecord withdraw -> withdraw.amount();
            case ItemDropRecord drop -> drop.amount();
            case ItemPickupRecord pickup -> pickup.amount();
            default -> 0;
        };
    }

    /**
     * Inline text for a chat record: the message is the content, so always
     * show it. When {@code target} is a distinct value (a channel/scope a hook
     * like WhisperNet parked there, not the message), prefix it — "#OOC: hi" —
     * so the log stays readable even with no {@link DisplayRenderer} registered.
     * Vanilla chat stores target == message (its aggregation key), so this just
     * yields the message.
     */
    /**
     * Inline text for a custom integrator event: the freeform message is the
     * content; when {@code target} is a distinct summary it prefixes it
     * ("voice to 3 players: hello there"). Mirrors {@link #chatText}.
     */
    private static String customText(CustomRecord custom) {
        String message = custom.message() == null ? "" : custom.message();
        String target = custom.target();
        if (target != null && !target.isEmpty() && !target.equals(message)) {
            return message.isEmpty() ? target : target + ": " + message;
        }
        return message;
    }

    private static String chatText(ChatRecord chat) {
        String message = chat.message() == null ? "" : chat.message();
        String channel = chat.target();
        if (channel != null && !channel.isEmpty() && !channel.equals(message)) {
            return channel + ": " + message;
        }
        return message;
    }

    /** Title-cases an extension-field key for its hover label ("channel" -> "Channel"). */
    private static String capitalizeKey(String key) {
        if (key == null || key.isEmpty()) {
            return key;
        }
        return Character.toUpperCase(key.charAt(0)) + key.substring(1);
    }

    private static String originTag(Origin origin) {
        if (origin == null || origin.kind() == null) {
            return "";
        }
        return switch (origin.kind().toLowerCase(java.util.Locale.ROOT)) {
            case Origin.WORLDEDIT -> "[WE]";
            case Origin.FAWE -> "[FAWE]";
            case Origin.PLUGIN -> "[" + (origin.detail() == null ? "PL" : origin.detail()) + "]";
            default -> "";
        };
    }

    private static Component kv(String key, String value) {
        return Component.text()
                .append(Component.text(key + ": ", NamedTextColor.GRAY))
                .append(Component.text(value, NamedTextColor.WHITE))
                .asComponent();
    }

    private static String locationText(BlockLocation location) {
        if (location == null) {
            return "(unknown)";
        }
        return location.worldName() + " " + location.x() + "," + location.y() + "," + location.z();
    }

    private static String originText(Origin origin) {
        if (origin == null || origin.kind() == null) {
            return "unknown";
        }
        String detail = origin.detail();
        return detail == null || detail.isEmpty() ? origin.kind() : origin.kind() + ":" + detail;
    }

    /**
     * Resolve recipient UUIDs to names via Bukkit's offline-player cache. If a
     * name isn't known (player never joined on this server) we fall back to a
     * short UUID so the hover never says blank.
     */
    private static String recipientNames(java.util.List<java.util.UUID> recipients) {
        if (recipients.size() > 8) {
            return recipients.size() + " players";
        }
        StringBuilder out = new StringBuilder();
        for (java.util.UUID id : recipients) {
            if (out.length() > 0) {
                out.append(", ");
            }
            String name = org.bukkit.Bukkit.getOfflinePlayer(id).getName();
            out.append(name != null ? name : id.toString().substring(0, 8));
        }
        return out.toString();
    }

    private static String timeAgo(Instant occurred) {
        long seconds = Math.max(0L, Instant.now().getEpochSecond() - occurred.getEpochSecond());
        if (seconds < 5) return "just now";
        if (seconds < 60) return seconds + "s ago";
        long minutes = seconds / 60;
        if (minutes < 60) return minutes + "m ago";
        long hours = minutes / 60;
        if (hours < 24) return hours + "h ago";
        long days = hours / 24;
        if (days < 7) return days + "d ago";
        long weeks = days / 7;
        return weeks + "w ago";
    }

    private static String fullTimestamp(Instant instant) {
        return instant.atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
