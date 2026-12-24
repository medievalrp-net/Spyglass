package net.medievalrp.spyglass.plugin.command.service;

import java.util.List;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.medievalrp.spyglass.plugin.command.render.Feedback;
import net.medievalrp.spyglass.plugin.command.service.ToolService.WandHandout;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.ApiStatus;

/**
 * {@code /sg ptool}: an inspection wand safe to give to regular players
 * (#402). It answers "who changed this block or took from this chest" and
 * nothing else. Unlike the staff wand there is no stored on/off state:
 * holding the tagged item is what turns it on.
 */
@ApiStatus.Internal
public final class PlayerToolService {

    public static final String PERMISSION = "spyglass.ptool";

    /**
     * The only events the player wand shows. An allowlist, so a new or
     * plugin-registered event stays hidden until someone decides it is safe.
     * Left out on purpose: join / quit (IPs), say / command (private messages,
     * mistyped logins), teleport, deaths and hits, item drops and pickups, and
     * shulker / bundle events, which log what a player carries and where.
     */
    public static final List<String> VISIBLE_EVENTS = List.of(
            "break", "place", "decay", "form", "grow", "ignite", "flow", "piston",
            "bucket-empty", "bucket-fill", "sign-edit", "brush",
            "deposit", "withdraw", "entity-deposit", "entity-withdraw",
            "bookshelf-insert", "bookshelf-remove", "pot-insert", "pot-remove",
            "hanging-place", "hanging-break", "cushion-place", "cushion-break",
            "armor-stand-break", "vehicle-break",
            "rolled-place", "rolled-break");

    private final Supplier<Material> material;

    public PlayerToolService(Supplier<Material> material) {
        this.material = material;
    }

    public void toggle(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Feedback.error("This command cannot be run by non-players"));
            return;
        }
        if (take(player)) {
            player.sendMessage(Feedback.toolOk("Put away the Spyglass player tool."));
            return;
        }
        PlayerInventory inventory = player.getInventory();
        if (inventory.firstEmpty() < 0) {
            player.sendMessage(Feedback.error("Make room in your inventory for the Spyglass player tool."));
            return;
        }
        inventory.addItem(wand());
        player.sendMessage(Feedback.toolOk("Added the Spyglass player tool to your inventory."));
    }

    private ItemStack wand() {
        ItemStack stack = new ItemStack(material.get(), 1);
        ItemMeta meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(
                ToolService.WAND_KEY, PersistentDataType.BYTE, ToolService.PLAYER_WAND);
        meta.displayName(Component.text("Spyglass Player Tool", NamedTextColor.AQUA)
                .decorate(TextDecoration.BOLD));
        stack.setItemMeta(meta);
        return stack;
    }

    /** Remove every player wand the player holds; false when there was none. */
    private static boolean take(Player player) {
        boolean found = false;
        PlayerInventory inventory = player.getInventory();
        ItemStack[] contents = inventory.getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (WandHandout.isPlayerWand(contents[slot])) {
                inventory.setItem(slot, null);
                found = true;
            }
        }
        if (WandHandout.isPlayerWand(player.getItemOnCursor())) {
            player.setItemOnCursor(null);
            found = true;
        }
        return found;
    }
}
