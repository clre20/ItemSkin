package clre20.itemSkin.command;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.rule.Rule;
import clre20.itemSkin.rule.RuleMode;
import clre20.itemSkin.rule.RuleService;
import clre20.itemSkin.skin.Skin;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * /itemskin rule ...（權限 itemskin.rule）
 * <ul>
 *   <li>add &lt;[分類/]名稱&gt; &lt;外觀&gt; [template|mythic|slimefun|slimefun:&lt;ID&gt;]：以手上的物品（或指定的黏液科技 ID）建立或覆寫規則</li>
 *   <li>skin &lt;名稱&gt; &lt;外觀&gt;：只改規則的外觀</li>
 *   <li>remove &lt;名稱&gt;：刪除規則</li>
 *   <li>list [頁]：列出規則</li>
 *   <li>scan：立即更新所有線上玩家</li>
 * </ul>
 */
final class RuleCommand {

    private static final String[] ACTIONS = {"add", "skin", "remove", "list", "scan", "sfexport"};
    private static final int PAGE_SIZE = 10;
    private static final int MAX_ARG = 600;
    /** 黏液科技物品 ID：英文、數字、底線、減號。 */
    private static final java.util.regex.Pattern SLIMEFUN_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private final ItemSkin plugin;

    RuleCommand(ItemSkin plugin) {
        this.plugin = plugin;
    }

    void run(CommandSender sender, String label, String[] args) {
        if (args.length < 2) {
            usage(sender, label);
            return;
        }
        for (String a : args) {
            if (a.length() > MAX_ARG) {
                plugin.messages().send(sender, "rule.arg-too-long");
                return;
            }
        }
        RuleService rules = plugin.rules();
        if (!rules.ready()) {
            plugin.messages().send(sender, "rule.not-ready");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "add" -> add(sender, label, args);
            case "skin" -> skin(sender, label, args);
            case "remove" -> remove(sender, label, args);
            case "list" -> list(sender, label, args);
            case "scan" -> {
                int changed = rules.scanOnline();
                plugin.messages().send(sender, "rule.scanned", "count", changed);
            }
            case "sfexport" -> {
                try {
                    int[] r = rules.exportSlimefun();
                    if (r == null) {
                        plugin.messages().send(sender, "rule.no-slimefun");
                    } else {
                        plugin.messages().send(sender, "rule.sf-exported", "count", r[0], "missing", r[1]);
                    }
                } catch (java.io.IOException e) {
                    plugin.messages().send(sender, "rule.sf-export-failed", "error", e.getMessage());
                }
            }
            default -> usage(sender, label);
        }
    }

    private void usage(CommandSender sender, String label) {
        plugin.messages().raw(sender, "rule.usage-header");
        for (String a : ACTIONS) {
            plugin.messages().raw(sender, "rule.usage-" + a, "label", label);
        }
    }

    private void add(CommandSender sender, String label, String[] args) {
        if (args.length < 4) {
            plugin.messages().raw(sender, "rule.usage-add", "label", label);
            return;
        }
        RuleMode mode = RuleMode.TEMPLATE;
        String explicitId = null;
        if (args.length >= 5) {
            String m = args[4];
            int colon = m.indexOf(':');
            if (colon > 0 && m.substring(0, colon).equalsIgnoreCase(RuleMode.SLIMEFUN.id())) {
                // slimefun:<ID>：直接指定黏液科技 ID，不用拿物品（後台也能用）
                explicitId = m.substring(colon + 1).trim();
                if (!SLIMEFUN_ID.matcher(explicitId).matches()) {
                    plugin.messages().send(sender, "rule.bad-slimefun-id", "id", explicitId);
                    return;
                }
                mode = RuleMode.SLIMEFUN;
            } else {
                mode = RuleMode.of(m);
                if (mode == null) {
                    plugin.messages().send(sender, "rule.bad-mode", "mode", m);
                    return;
                }
            }
        }
        ItemStack held = null;
        if (explicitId == null) {
            if (!(sender instanceof Player player)) {
                plugin.messages().send(sender, "command.player-only");
                return;
            }
            held = player.getInventory().getItemInMainHand();
        }
        String skinId = args[3].toLowerCase(Locale.ROOT);
        RuleService.AddResult r = plugin.rules().add(args[2], skinId, mode, held, explicitId, savedCallback(sender));
        String name = args[2].toLowerCase(Locale.ROOT);
        int slash = name.lastIndexOf('/');
        String shortName = slash < 0 ? name : name.substring(slash + 1);
        switch (r) {
            case CREATED, UPDATED -> {
                plugin.messages().send(sender, r == RuleService.AddResult.CREATED ? "rule.created" : "rule.updated",
                        "rule", shortName, "skin", skinId, "mode", plugin.messages().get("rule.mode-" + mode.id()));
                afterChange(sender);
            }
            case BAD_NAME -> plugin.messages().send(sender, "rule.bad-name");
            case BAD_FOLDER -> plugin.messages().send(sender, "rule.bad-folder");
            case NAME_IN_OTHER_FOLDER -> plugin.messages().send(sender, "rule.name-in-other-folder",
                    "rule", shortName, "folder", folderOf(plugin.rules().get(shortName)));
            case NO_SKIN -> plugin.messages().send(sender, "rule.no-skin", "skin", skinId);
            case EMPTY_HAND -> plugin.messages().send(sender, "rule.empty-hand");
            case BLOCKED_MATERIAL -> plugin.messages().send(sender, "editor.blocked-material");
            case TEMPLATE_TOO_LARGE -> plugin.messages().send(sender, "rule.template-too-large",
                    "max", plugin.config().ruleMaxTemplateBytes() / 1024);
            case NO_MYTHIC -> plugin.messages().send(sender, "rule.no-mythic");
            case NOT_MYTHIC_ITEM -> plugin.messages().send(sender, "rule.not-mythic-item");
            case NO_SLIMEFUN -> plugin.messages().send(sender, "rule.no-slimefun");
            case NOT_SLIMEFUN_ITEM -> plugin.messages().send(sender, "rule.not-slimefun-item");
            case UNKNOWN_SLIMEFUN_ID -> plugin.messages().send(sender, "rule.unknown-slimefun-id", "id", explicitId);
            case LIMIT -> plugin.messages().send(sender, "rule.limit", "max", plugin.config().ruleMaxRules());
            case NOT_READY -> plugin.messages().send(sender, "rule.not-ready");
        }
    }

    private void skin(CommandSender sender, String label, String[] args) {
        if (args.length < 4) {
            plugin.messages().raw(sender, "rule.usage-skin", "label", label);
            return;
        }
        String skinId = args[3].toLowerCase(Locale.ROOT);
        if (plugin.packs().library().get(skinId) == null) {
            plugin.messages().send(sender, "rule.no-skin", "skin", skinId);
            return;
        }
        if (!plugin.rules().setSkin(args[2], skinId, savedCallback(sender))) {
            plugin.messages().send(sender, "rule.not-found", "rule", args[2]);
            return;
        }
        plugin.messages().send(sender, "rule.skin-changed", "rule", args[2].toLowerCase(Locale.ROOT), "skin", skinId);
        afterChange(sender);
    }

    private void remove(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            plugin.messages().raw(sender, "rule.usage-remove", "label", label);
            return;
        }
        if (!plugin.rules().remove(args[2], savedCallback(sender))) {
            plugin.messages().send(sender, "rule.not-found", "rule", args[2]);
            return;
        }
        plugin.messages().send(sender, "rule.removed", "rule", args[2].toLowerCase(Locale.ROOT),
                "days", plugin.config().ruleRemovedKeepDays());
        afterChange(sender);
    }

    private void list(CommandSender sender, String label, String[] args) {
        List<Rule> all = plugin.rules().activeRules();
        int autos = plugin.rules().autoRules().size();
        if (all.isEmpty()) {
            plugin.messages().send(sender, "rule.list-empty", "label", label);
            if (autos > 0) {
                plugin.messages().raw(sender, "rule.list-auto", "count", autos, "prefix", plugin.config().slimefunSkinPrefix());
            }
            return;
        }
        int pages = (all.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        int page = 1;
        if (args.length >= 3) {
            try {
                page = Integer.parseInt(args[2]);
            } catch (NumberFormatException ignored) {
                page = 1;
            }
        }
        page = Math.max(1, Math.min(pages, page));
        plugin.messages().raw(sender, "rule.list-header", "count", all.size(), "page", page, "pages", pages);
        int from = (page - 1) * PAGE_SIZE;
        for (Rule r : all.subList(from, Math.min(all.size(), from + PAGE_SIZE))) {
            String target = r.mode() == RuleMode.TEMPLATE ? r.material() : r.externalId();
            Skin skin = plugin.packs().library().get(r.skinId());
            plugin.messages().raw(sender, skin == null ? "rule.list-line-missing" : "rule.list-line",
                    "rule", r.name(), "folder", folderOf(r), "skin", r.skinId(),
                    "mode", plugin.messages().get("rule.mode-" + r.mode().id()), "target", target);
        }
        if (page < pages) {
            plugin.messages().raw(sender, "rule.list-next", "label", label, "next", page + 1);
        }
        if (autos > 0) {
            plugin.messages().raw(sender, "rule.list-auto", "count", autos, "prefix", plugin.config().slimefunSkinPrefix());
        }
    }

    private String folderOf(Rule r) {
        return r == null || r.folder().isEmpty() ? plugin.messages().get("rule.folder-root") : r.folder();
    }

    /** 規則改變後立即更新線上玩家。 */
    private void afterChange(CommandSender sender) {
        int changed = plugin.rules().scanOnline();
        if (changed > 0) {
            plugin.messages().send(sender, "rule.applied-online", "count", changed);
        }
    }

    private Consumer<Boolean> savedCallback(CommandSender sender) {
        return ok -> {
            if (!ok && (!(sender instanceof Player p) || p.isOnline())) {
                plugin.messages().send(sender, "rule.save-failed");
            }
        };
    }

    List<String> complete(String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 2) {
            prefixed(out, List.of(ACTIONS), args[1]);
            return out;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 3) {
            if (action.equals("skin") || action.equals("remove") || action.equals("add")) {
                List<String> names = new ArrayList<>();
                for (Rule r : plugin.rules().activeRules()) {
                    names.add(r.name());
                    if (action.equals("add") && !r.folder().isEmpty()) {
                        names.add(r.folder() + "/" + r.name());
                    }
                }
                prefixed(out, names, args[2]);
            } else if (action.equals("list")) {
                int pages = Math.max(1, (plugin.rules().activeCount() + PAGE_SIZE - 1) / PAGE_SIZE);
                List<String> nums = new ArrayList<>();
                for (int i = 1; i <= Math.min(pages, 50); i++) {
                    nums.add(String.valueOf(i));
                }
                prefixed(out, nums, args[2]);
            }
            return out;
        }
        if (args.length == 4 && (action.equals("add") || action.equals("skin"))) {
            List<String> ids = new ArrayList<>();
            for (Skin s : plugin.packs().library().all()) {
                ids.add(s.id());
            }
            prefixed(out, ids, args[3]);
            return out;
        }
        if (args.length == 5 && action.equals("add")) {
            prefixed(out, List.of(RuleMode.TEMPLATE.id(), RuleMode.MYTHIC.id(), RuleMode.SLIMEFUN.id(),
                    RuleMode.SLIMEFUN.id() + ":"), args[4]);
        }
        return out;
    }

    private static void prefixed(List<String> out, List<String> options, String typed) {
        String p = typed.toLowerCase(Locale.ROOT);
        for (String o : options) {
            if (o.startsWith(p)) {
                out.add(o);
                if (out.size() >= 100) {
                    return;
                }
            }
        }
    }
}
