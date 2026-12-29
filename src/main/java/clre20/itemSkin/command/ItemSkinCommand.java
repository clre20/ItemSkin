package clre20.itemSkin.command;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.pack.PackBuilder;
import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /itemskin（別名 /items）。 */
public final class ItemSkinCommand implements TabExecutor {

    private enum Sub {
        HELP("help", "itemskin.help"),
        OPEN("open", "itemskin.use"),
        CHECK("check", "itemskin.check"),
        PACK("pack", "itemskin.pack"),
        RULE("rule", "itemskin.rule"),
        RELOAD("reload", "itemskin.reload"),
        VERSION("version", "itemskin.version"),
        DISPLAY("display", "itemskin.display");

        final String name;
        final String permission;

        Sub(String name, String permission) {
            this.name = name;
            this.permission = permission;
        }

        static Sub of(String s) {
            String lower = s.toLowerCase(Locale.ROOT);
            for (Sub sub : values()) {
                if (sub.name.equals(lower)) {
                    return sub;
                }
            }
            return null;
        }
    }

    private final ItemSkin plugin;
    private final RuleCommand rule;

    public ItemSkinCommand(ItemSkin plugin) {
        this.plugin = plugin;
        this.rule = new RuleCommand(plugin);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
                             @NotNull String[] args) {
        // 沒有參數：玩家開介面，主控台顯示說明
        Sub sub;
        if (args.length == 0) {
            sub = sender instanceof Player && sender.hasPermission(Sub.OPEN.permission) ? Sub.OPEN : Sub.HELP;
        } else {
            sub = Sub.of(args[0]);
        }
        if (sub == null) {
            plugin.messages().send(sender, "command.unknown", "label", label);
            return true;
        }
        if (!sender.hasPermission(sub.permission)) {
            plugin.messages().send(sender, "command.no-permission");
            return true;
        }
        switch (sub) {
            case HELP -> help(sender, label);
            case OPEN -> {
                if (sender instanceof Player p) {
                    plugin.gui().openEditor(p);
                } else {
                    plugin.messages().send(sender, "command.player-only");
                }
            }
            case CHECK -> {
                if (sender instanceof Player p) {
                    check(p, label);
                } else {
                    plugin.messages().send(sender, "command.player-only");
                }
            }
            case PACK -> {
                if (sender instanceof Player p) {
                    plugin.gui().sendPack(p);
                } else {
                    plugin.messages().send(sender, "command.player-only");
                }
            }
            case RULE -> rule.run(sender, label, args);
            case RELOAD -> reload(sender);
            case VERSION -> plugin.updateNotifier().showTo(sender);
            case DISPLAY -> display(sender, args);
        }
        return true;
    }

    private void help(CommandSender sender, String label) {
        plugin.messages().raw(sender, "help.header", "version", plugin.getPluginMeta().getVersion());
        for (Sub sub : Sub.values()) {
            if (sender.hasPermission(sub.permission)) {
                plugin.messages().raw(sender, "help.line", "label", label, "sub", sub.name,
                        "desc", plugin.messages().get("help." + sub.name));
            }
        }
    }

    private void check(Player player, String label) {
        ItemStack item = player.getInventory().getItemInMainHand();
        if (item.isEmpty()) {
            plugin.messages().send(player, "check.empty-hand");
            return;
        }
        ItemMeta meta = item.getItemMeta();
        plugin.messages().raw(player, "check.header");
        String id = plugin.items().skinId(meta);
        if (id != null) {
            Skin skin = plugin.packs().library().get(id);
            String type = id.startsWith("3d/") ? "gui.type-3d" : "gui.type-2d";
            plugin.messages().raw(player, "check.skin", "skin", id, "type", plugin.messages().get(type));
            if (skin == null) {
                plugin.messages().raw(player, "check.skin-missing");
            }
        } else if (plugin.items().hasForeignModel(meta)) {
            plugin.messages().raw(player, "check.skin-other", "model", meta.getItemModel().toString());
        } else {
            plugin.messages().raw(player, "check.skin-none");
        }
        plugin.messages().raw(player, plugin.items().hasTag(meta) ? "check.tag-yes" : "check.tag-no");
        String ruleName = plugin.rules().managingRule(item);
        if (ruleName != null) {
            plugin.messages().raw(player, "check.rule", "rule", ruleName);
        } else {
            plugin.messages().raw(player, "check.rule-none");
        }
        plugin.messages().raw(player, "check.pack-line",
                "status", plugin.messages().get(plugin.packs().statusKey(player)));
        if (!"pack.status-loaded".equals(plugin.packs().statusKey(player)) && player.hasPermission(Sub.PACK.permission)) {
            plugin.messages().raw(player, "check.pack-hint", "label", label);
        }
    }

    /** /itemskin display [reset]：方塊外觀顯示的數量與每 tick 花費。 */
    private void display(CommandSender sender, String[] args) {
        var b = plugin.blockDisplays();
        if (args.length >= 2 && "reset".equalsIgnoreCase(args[1])) {
            b.resetMaxView();
            plugin.messages().send(sender, "display.reset");
            return;
        }
        var s = b.stats();
        plugin.messages().raw(sender, "display.header", "state",
                plugin.messages().get(s.running() ? "display.state-on" : "display.state-off"));
        plugin.messages().raw(sender, "display.blocks", "known", s.known(), "active", s.active(), "hidden", s.hidden());
        plugin.messages().raw(sender, "display.viewers", "viewers", s.viewers(), "links", s.links(),
                "entrylinks", s.entryLinks(), "pending", s.pending());
        plugin.messages().raw(sender, "display.cost", "avg", String.format(Locale.ROOT, "%.3f", s.avgTickMs()),
                "max", String.format(Locale.ROOT, "%.3f", s.maxTickMs()));
        plugin.messages().raw(sender, "display.view", "last", String.format(Locale.ROOT, "%.3f", s.lastViewMs()),
                "maxview", String.format(Locale.ROOT, "%.3f", s.maxViewMs()));
        plugin.messages().raw(sender, "display.packets", "spawns", s.spawns(), "destroys", s.destroys());
        plugin.messages().raw(sender, "display.entities", "proxies", plugin.entityDisplays().count(),
                "elinks", plugin.entityDisplays().links());
        var cs = plugin.clientSkins();
        plugin.messages().raw(sender, "display.client", "state",
                plugin.messages().get(cs != null ? "display.state-on" : "display.state-off"),
                "count", cs == null ? 0 : cs.convertedCount(), "hits", cs == null ? 0 : cs.cacheHits(),
                "avg", String.format(Locale.ROOT, "%.1f", cs == null ? 0.0 : cs.averageMicros()));
        plugin.messages().raw(sender, "display.cleanup", "slots", plugin.cleanup().cleanedSlots(),
                "queued", plugin.cleanup().queued());
    }

    private void reload(CommandSender sender) {
        if (plugin.packs().building()) {
            plugin.messages().send(sender, "command.reload-busy");
            return;
        }
        plugin.loadFiles();
        plugin.packs().connectHost();
        plugin.messages().send(sender, "command.reloading");
        plugin.rules().reload(count -> {
            plugin.blockDisplays().start();
            plugin.entityDisplays().start();
            if (count >= 0 && (!(sender instanceof Player p) || p.isOnline())) {
                plugin.messages().send(sender, "command.rules-reloaded", "count", count,
                        "storage", plugin.rules().storageName());
            }
        });
        plugin.packs().rebuild(r -> {
            plugin.gui().refreshOpen();
            // 外觀可能新增或刪除：讓線上玩家身上的規則物品跟著更新
            if (plugin.rules().ready()) {
                plugin.rules().scanOnline();
            }
            if (sender instanceof Player p && !p.isOnline()) {
                return;
            }
            plugin.messages().send(sender, "command.reloaded",
                    "skins", r.library().size(),
                    "count2d", r.library().count(SkinType.TWO_D),
                    "count3d", r.library().count(SkinType.THREE_D),
                    "armor", r.library().armorCount(),
                    "skipped", r.skipped().size(),
                    "size", r.zip() == null ? "-" : PackBuilder.size(r.zip().length));
            PackBuilder.BedrockResult b = r.bedrock();
            if (b != null) {
                plugin.messages().send(sender, "command.bedrock-reloaded", "definitions", b.definitions(),
                        "size", b.mcpack() == null ? "-" : PackBuilder.size(b.mcpack().length));
                if (!b.notes().isEmpty()) {
                    plugin.messages().send(sender, "command.bedrock-warnings", "count", b.notes().size());
                }
                if (b.mappingsChanged() || b.packChanged()) {
                    plugin.messages().send(sender, "command.bedrock-restart");
                }
            }
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias,
                                      @NotNull String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (Sub sub : Sub.values()) {
                if (sender.hasPermission(sub.permission) && sub.name.startsWith(prefix)) {
                    out.add(sub.name);
                }
            }
        } else if (args.length == 2 && Sub.of(args[0]) == Sub.DISPLAY && sender.hasPermission(Sub.DISPLAY.permission)) {
            if ("reset".startsWith(args[1].toLowerCase(Locale.ROOT))) {
                out.add("reset");
            }
        } else if (args.length >= 2 && Sub.of(args[0]) == Sub.RULE && sender.hasPermission(Sub.RULE.permission)) {
            return rule.complete(args);
        }
        return out;
    }
}
