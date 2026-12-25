package clre20.itemSkin.rule;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.config.PluginConfig;
import clre20.itemSkin.skin.Skin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 規則自動套用：符合規則的物品一律換成規則的外觀（規則優先，會覆蓋手動套的外觀）。
 * <ul>
 *   <li>觸發：玩家登入（背包、終界箱）、打開容器（容器與自己的背包）、撿起物品（下一 tick 檢查背包）、切換手持格。</li>
 *   <li>物品上寫入規則標記 itemskin:rule = 名稱:版本；已是最新的物品只比對標記，不重新比對範本。</li>
 *   <li>規則被刪除或範本改變後，原本由規則套上的外觀在物品被碰到時移除。手動套的外觀沒有標記，不受影響。</li>
 *   <li>先用「這種材質有沒有規則」快速過濾，沒有規則的物品不讀取 ItemMeta。</li>
 *   <li>讀寫存放位置只在一條背景執行緒；規則在記憶體中，事件中不讀寫磁碟或資料庫。</li>
 * </ul>
 * 只在主執行緒呼叫（背景執行緒只做存放位置的讀寫）。
 */
public final class RuleService implements Listener {

    public enum AddResult { CREATED, UPDATED, BAD_NAME, BAD_FOLDER, NAME_IN_OTHER_FOLDER, NO_SKIN, EMPTY_HAND,
        BLOCKED_MATERIAL, TEMPLATE_TOO_LARGE, NO_MYTHIC, NOT_MYTHIC_ITEM, LIMIT, NOT_READY }

    /** 一條已編譯的有效規則。 */
    private record Active(Rule rule, Material material, ItemStack template, String marker) {
    }

    /** 規則的不可變快照（只在主執行緒替換與讀取）。 */
    private record Snapshot(Map<String, Rule> all, Map<Material, List<Active>> byMaterial,
                            Map<String, Active> byMarker, Set<Material> watched) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), Map.of(), Set.of());
    }

    private final ItemSkin plugin;
    private final MythicHook mythic = new MythicHook();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ItemSkin-Rules");
        t.setDaemon(true);
        return t;
    });
    /** 這個 tick 已排程檢查背包的玩家（撿起物品時合併成一次），下一 tick 清空。 */
    private final Set<UUID> pendingScan = new HashSet<>();
    /** 開箱觸發的冷卻（UUID → 下次可處理的時間），避免狂開關箱子讓伺服器重複比對；離線時移除。 */
    private final Map<UUID, Long> openCooldown = new HashMap<>();
    private static final long OPEN_COOLDOWN_MS = 500L;

    private RuleStorage storage;
    /** 實際使用的存放方式（驅動不存在而改用 yaml 時與設定不同）。 */
    private String storageName = "yaml";
    private Snapshot snap = Snapshot.EMPTY;
    private boolean loaded;
    private boolean loading;
    private int generation;

    public RuleService(ItemSkin plugin) {
        this.plugin = plugin;
    }

    // ───────── 載入 ─────────

    /** 依目前設定開啟存放位置並讀取規則（背景），完成後在主執行緒套用。done 可為 null。 */
    public void reload(Consumer<Integer> done) {
        PluginConfig c = plugin.config();
        RuleStorage next;
        try {
            next = createStorage(c);
            storageName = c.ruleStorageType();
        } catch (ClassNotFoundException e) {
            plugin.getLogger().severe(plugin.messages().console("rules-driver-missing", "type", c.ruleStorageType()));
            next = new YamlRuleStorage(plugin.getDataFolder().toPath().resolve("rules"));
            storageName = "yaml";
        }
        RuleStorage old = storage;
        RuleStorage target = next;
        storage = next;
        loading = true;
        int gen = ++generation;
        long keepMs = TimeUnit.DAYS.toMillis(c.ruleRemovedKeepDays());
        io.execute(() -> {
            if (old != null) {
                old.close();
            }
            List<String> warnings = new ArrayList<>();
            List<Rule> rules;
            String error = null;
            try {
                rules = target.loadAll(warnings::add);
                long now = System.currentTimeMillis();
                List<Rule> kept = new ArrayList<>(rules.size());
                for (Rule r : rules) {
                    if (r.removed() && now - r.removedAt() > keepMs) {
                        target.purge(r.name());
                    } else {
                        kept.add(r);
                    }
                }
                rules = kept;
            } catch (Exception e) {
                rules = null;
                error = String.valueOf(e.getMessage());
            }
            List<Rule> result = rules;
            String err = error;
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (gen != generation) {
                    return;
                }
                loading = false;
                for (String w : warnings) {
                    plugin.getLogger().warning(plugin.messages().console("rules-skip", "reason", w));
                }
                if (result == null) {
                    // 讀不到時保留目前的規則，避免把已套用的外觀全部拿掉
                    plugin.getLogger().severe(plugin.messages().console("rules-load-failed", "error", err));
                    if (done != null) {
                        done.accept(-1);
                    }
                    return;
                }
                Map<String, Rule> map = new HashMap<>();
                for (Rule r : result) {
                    map.put(r.name(), r);
                }
                rebuildSnapshot(map);
                loaded = true;
                int active = activeCount();
                plugin.getLogger().info(plugin.messages().console("rules-loaded", "count", active,
                        "storage", storageName));
                if (done != null) {
                    done.accept(active);
                }
            });
        });
    }

    private RuleStorage createStorage(PluginConfig c) throws ClassNotFoundException {
        String prefix = c.ruleTablePrefix();
        return switch (c.ruleStorageType()) {
            case "sqlite" -> SqlRuleStorage.sqlite(plugin.getDataFolder().toPath().resolve(c.ruleSqliteFile()), prefix);
            case "mysql" -> SqlRuleStorage.mysql(c.mysqlHost(), c.mysqlPort(), c.mysqlDatabase(), c.mysqlUser(),
                    c.mysqlPassword(), c.mysqlSsl(), prefix);
            default -> new YamlRuleStorage(plugin.getDataFolder().toPath().resolve("rules"));
        };
    }

    private void rebuildSnapshot(Map<String, Rule> all) {
        Map<Material, List<Active>> byMaterial = new EnumMap<>(Material.class);
        Map<String, Active> byMarker = new HashMap<>();
        Set<Material> watched = EnumSet.noneOf(Material.class);
        List<String> names = new ArrayList<>(all.keySet());
        Collections.sort(names);
        for (String name : names) {
            Rule r = all.get(name);
            Material m = Material.matchMaterial(r.material());
            if (m == null) {
                continue;
            }
            // 已刪除的規則仍然監看它的材質，讓帶有舊標記的物品被移除外觀
            watched.add(m);
            if (r.removed()) {
                continue;
            }
            ItemStack template = null;
            if (r.mode() == RuleMode.TEMPLATE) {
                try {
                    template = ItemStack.deserializeBytes(r.template());
                } catch (RuntimeException e) {
                    plugin.getLogger().warning(plugin.messages().console("rules-skip",
                            "reason", name + "：" + e.getMessage()));
                    continue;
                }
            }
            Active a = new Active(r, m, template, r.name() + ":" + revision(r));
            byMaterial.computeIfAbsent(m, k -> new ArrayList<>()).add(a);
            byMarker.put(a.marker(), a);
        }
        snap = new Snapshot(Collections.unmodifiableMap(all), byMaterial, byMarker, watched);
    }

    /** 規則版本：範本或 MythicMobs ID 改變時改變（外觀改變不影響，外觀不同會直接重新套用）。 */
    private static String revision(Rule r) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(r.mode().id().getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(r.material().getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            if (r.template() != null) {
                md.update(r.template());
            }
            if (r.mythicType() != null) {
                md.update(r.mythicType().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest(), 0, 4);
        } catch (NoSuchAlgorithmException e) {
            return "0";
        }
    }

    public void shutdown() {
        io.shutdown();
        try {
            // 等待尚未寫完的規則（最多 5 秒）
            io.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        RuleStorage s = storage;
        storage = null;
        if (s != null) {
            s.close();
        }
        pendingScan.clear();
        openCooldown.clear();
        snap = Snapshot.EMPTY;
    }

    // ───────── 管理 ─────────

    public String storageName() {
        return storageName;
    }

    public boolean ready() {
        return loaded && !loading;
    }

    public int activeCount() {
        int n = 0;
        for (Rule r : snap.all().values()) {
            if (!r.removed()) {
                n++;
            }
        }
        return n;
    }

    /** 有效規則（依名稱排序）。 */
    public List<Rule> activeRules() {
        List<Rule> out = new ArrayList<>();
        for (Rule r : snap.all().values()) {
            if (!r.removed()) {
                out.add(r);
            }
        }
        out.sort((a, b) -> a.name().compareTo(b.name()));
        return out;
    }

    public Rule get(String name) {
        Rule r = name == null ? null : snap.all().get(name.toLowerCase(Locale.ROOT));
        return r == null || r.removed() ? null : r;
    }

    /**
     * 新增或覆寫規則（以手上的物品為範本）。
     *
     * @param path 「名稱」或「分類/.../名稱」
     */
    public AddResult add(String path, String skinId, RuleMode mode, ItemStack held, Consumer<Boolean> saved) {
        if (!ready()) {
            return AddResult.NOT_READY;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String name = slash < 0 ? lower : lower.substring(slash + 1);
        String folder = slash < 0 ? "" : lower.substring(0, slash);
        if (!Rule.validName(name)) {
            return AddResult.BAD_NAME;
        }
        if (!Rule.validFolder(folder)) {
            return AddResult.BAD_FOLDER;
        }
        Rule existing = snap.all().get(name);
        if (existing != null && !existing.removed() && slash >= 0 && !existing.folder().equals(folder)) {
            return AddResult.NAME_IN_OTHER_FOLDER;
        }
        if (existing != null && !existing.removed() && slash < 0) {
            folder = existing.folder();
        }
        if (plugin.packs().library().get(skinId) == null) {
            return AddResult.NO_SKIN;
        }
        if (held == null || held.isEmpty()) {
            return AddResult.EMPTY_HAND;
        }
        if (plugin.config().isBlocked(held.getType())) {
            return AddResult.BLOCKED_MATERIAL;
        }
        if ((existing == null || existing.removed()) && activeCount() >= plugin.config().ruleMaxRules()) {
            return AddResult.LIMIT;
        }
        byte[] template = null;
        String mythicType = null;
        if (mode == RuleMode.MYTHIC) {
            if (!mythic.available()) {
                return AddResult.NO_MYTHIC;
            }
            mythicType = mythic.typeOf(held);
            if (mythicType == null) {
                return AddResult.NOT_MYTHIC_ITEM;
            }
        } else {
            template = plugin.items().normalize(held).serializeAsBytes();
            if (template.length > plugin.config().ruleMaxTemplateBytes()) {
                return AddResult.TEMPLATE_TOO_LARGE;
            }
        }
        Rule rule = new Rule(name, folder, mode, skinId, held.getType().name(), template, mythicType, 0L);
        put(rule, saved);
        plugin.bedrockItems().note(held.getType());
        return existing == null || existing.removed() ? AddResult.CREATED : AddResult.UPDATED;
    }

    /** 只改規則的外觀；規則不存在時回傳 false。 */
    public boolean setSkin(String name, String skinId, Consumer<Boolean> saved) {
        Rule r = get(name);
        if (r == null) {
            return false;
        }
        put(r.withSkin(skinId), saved);
        return true;
    }

    /** 刪除規則（保留紀錄一段時間，讓已套用的物品被碰到時移除外觀）。 */
    public boolean remove(String name, Consumer<Boolean> saved) {
        Rule r = get(name);
        if (r == null) {
            return false;
        }
        put(r.asRemoved(System.currentTimeMillis()), saved);
        return true;
    }

    private void put(Rule rule, Consumer<Boolean> saved) {
        Map<String, Rule> map = new HashMap<>(snap.all());
        map.put(rule.name(), rule);
        rebuildSnapshot(map);
        RuleStorage target = storage;
        io.execute(() -> {
            boolean ok;
            String err = null;
            try {
                target.save(rule);
                ok = true;
            } catch (Exception e) {
                ok = false;
                err = String.valueOf(e.getMessage());
            }
            boolean result = ok;
            String error = err;
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!result) {
                    plugin.getLogger().severe(plugin.messages().console("rules-save-failed",
                            "rule", rule.name(), "error", error));
                }
                if (saved != null) {
                    saved.accept(result);
                }
            });
        });
    }

    // ───────── 比對與套用 ─────────

    /** 管理這個物品的規則名稱（GUI 與 check 指令用）；沒有時回傳 null。 */
    public String managingRule(ItemStack item) {
        if (item == null || item.isEmpty() || !ready()) {
            return null;
        }
        Snapshot s = snap;
        if (!s.watched().contains(item.getType())) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        String marker = plugin.items().ruleMarker(meta);
        if (marker != null) {
            Active a = s.byMarker().get(marker);
            if (a != null && a.material() == item.getType()) {
                return a.rule().name();
            }
        }
        Active a = find(item, s.byMaterial().get(item.getType()));
        return a == null ? null : a.rule().name();
    }

    private Active find(ItemStack item, List<Active> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        ItemStack normalized = null;
        String mythicType = null;
        boolean mythicChecked = false;
        for (Active a : candidates) {
            if (a.rule().mode() == RuleMode.TEMPLATE) {
                if (normalized == null) {
                    normalized = plugin.items().normalize(item);
                }
                if (a.template() != null && a.template().isSimilar(normalized)) {
                    return a;
                }
            } else {
                if (!mythicChecked) {
                    mythicType = mythic.typeOf(item);
                    mythicChecked = true;
                }
                if (mythicType != null && mythicType.equalsIgnoreCase(a.rule().mythicType())) {
                    return a;
                }
            }
        }
        return null;
    }

    /**
     * 依規則更新一個物品（直接改動傳入的物品）。
     *
     * @return 物品有改變
     */
    public boolean process(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        Snapshot s = snap;
        Material type = item.getType();
        if (!s.watched().contains(type)) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        String marker = plugin.items().ruleMarker(meta);
        Active match = null;
        if (marker != null) {
            Active a = s.byMarker().get(marker);
            if (a != null && a.material() == type) {
                match = a;
            }
        }
        if (match == null) {
            match = find(item, s.byMaterial().get(type));
        }
        if (match == null) {
            if (marker == null) {
                return false;
            }
            // 規則已刪除或物品不再符合：移除規則套上的外觀
            plugin.items().stripRule(meta);
            item.setItemMeta(meta);
            return true;
        }
        Skin skin = plugin.packs().library().get(match.rule().skinId());
        if (skin == null) {
            // 外觀檔案不見時不動物品，等外觀補回來
            return false;
        }
        NamespacedKey model = plugin.items().modelKey(skin, type, plugin.config().handheldForTools());
        if (match.marker().equals(marker) && model.equals(meta.getItemModel())) {
            return false;
        }
        if (!plugin.config().allowOverrideOtherModels() && plugin.items().hasForeignModel(meta)) {
            return false;
        }
        plugin.items().applyRule(meta, model, skin.id(), match.marker(), plugin.config().tagDefault());
        item.setItemMeta(meta);
        return true;
    }

    /** 更新整個容器，回傳改變的格數。 */
    public int processInventory(Inventory inv) {
        if (snap.watched().isEmpty() || !ready()) {
            return 0;
        }
        int changed = 0;
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && process(item)) {
                inv.setItem(i, item);
                changed++;
            }
        }
        return changed;
    }

    /** 背包與終界箱。 */
    public int processPlayer(Player player) {
        return processInventory(player.getInventory()) + processInventory(player.getEnderChest());
    }

    /** 立即更新所有線上玩家，回傳改變的格數。 */
    public int scanOnline() {
        int total = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            total += processPlayer(p);
        }
        return total;
    }

    // ───────── 事件 ─────────

    private boolean active() {
        return plugin.config().rulesEnabled() && ready() && !snap.watched().isEmpty();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (active() && plugin.config().ruleApplyOnJoin()) {
            processPlayer(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!active() || !plugin.config().ruleApplyOnOpen()) {
            return;
        }
        HumanEntity viewer = event.getPlayer();
        long now = System.currentTimeMillis();
        Long until = openCooldown.get(viewer.getUniqueId());
        if (until != null && now < until) {
            return;
        }
        openCooldown.put(viewer.getUniqueId(), now + OPEN_COOLDOWN_MS);
        Inventory top = event.getInventory();
        InventoryHolder holder = top.getHolder(false);
        // 只處理原版容器，不碰其他插件的介面
        boolean container = holder instanceof Container || holder instanceof DoubleChest
                || holder instanceof StorageMinecart || holder instanceof HopperMinecart
                || holder instanceof org.bukkit.entity.ChestBoat
                || (top.getType() == InventoryType.ENDER_CHEST && holder == viewer);
        if (container) {
            processInventory(top);
        }
        if (viewer instanceof Player p) {
            processInventory(p.getInventory());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || !active() || !plugin.config().ruleApplyOnPickup()) {
            return;
        }
        if (!snap.watched().contains(event.getItem().getItemStack().getType())) {
            return;
        }
        UUID id = player.getUniqueId();
        if (!pendingScan.add(id)) {
            return;
        }
        // 物品下一 tick 才會進背包；同一 tick 撿多個物品只檢查一次
        Bukkit.getScheduler().runTask(plugin, () -> {
            pendingScan.remove(id);
            Player p = Bukkit.getPlayer(id);
            if (p != null && active()) {
                processInventory(p.getInventory());
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        if (!active() || !plugin.config().ruleApplyOnHeld()) {
            return;
        }
        Inventory inv = event.getPlayer().getInventory();
        int slot = event.getNewSlot();
        ItemStack item = inv.getItem(slot);
        if (item != null && process(item)) {
            inv.setItem(slot, item);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        pendingScan.remove(event.getPlayer().getUniqueId());
        openCooldown.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals("MythicMobs")) {
            mythic.reset();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin().getName().equals("MythicMobs")) {
            mythic.reset();
        }
    }
}
