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
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 規則自動套用：符合規則的物品一律換成規則的外觀（規則優先，會覆蓋手動套的外觀）。
 * <ul>
 *   <li>觸發：玩家登入（背包、終界箱）、打開容器（容器與自己的背包）、撿起物品（下一 tick 檢查背包）、切換手持格、
 *   關閉介面（自己的背包）、物品掉到地上、區塊載入（地上的物品與物品展示框）、打開指定插件的介面（例如黏液科技的機器，
 *   開著時定時更新）。</li>
 *   <li>物品上寫入規則標記 itemskin:rule = 名稱:版本；已是最新的物品只比對標記，不重新比對範本。</li>
 *   <li>規則被刪除或範本改變後，原本由規則套上的外觀在物品被碰到時移除。手動套的外觀沒有標記，不受影響。</li>
 *   <li>先用「這種材質有沒有規則」快速過濾，沒有規則的物品不讀取 ItemMeta。</li>
 *   <li>讀寫存放位置只在一條背景執行緒；規則在記憶體中，事件中不讀寫磁碟或資料庫。</li>
 * </ul>
 * 只在主執行緒呼叫（背景執行緒只做存放位置的讀寫）。
 */
public final class RuleService implements Listener {

    public enum AddResult { CREATED, UPDATED, BAD_NAME, BAD_FOLDER, NAME_IN_OTHER_FOLDER, NO_SKIN, EMPTY_HAND,
        BLOCKED_MATERIAL, TEMPLATE_TOO_LARGE, NO_MYTHIC, NOT_MYTHIC_ITEM, NO_SLIMEFUN, NOT_SLIMEFUN_ITEM,
        UNKNOWN_SLIMEFUN_ID, LIMIT, NOT_READY }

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
    private final SlimefunHook slimefun = new SlimefunHook();
    /** 由外觀檔名產生的黏液科技自動規則（不存檔；載入、伺服器啟動完成時重新計算）。 */
    private List<Rule> autoRules = List.of();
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
    /** 開著指定插件介面的玩家（定時更新介面內容）。 */
    private final Set<UUID> menuViewers = new HashSet<>();
    private BukkitTask menuTask;

    private RuleStorage storage;
    /** 實際使用的存放方式（驅動不存在而改用 yaml 時與設定不同）。 */
    private String storageName = "yaml";
    private volatile Snapshot snap = Snapshot.EMPTY;
    private boolean loaded;
    private boolean loading;
    private int generation;

    public RuleService(ItemSkin plugin) {
        this.plugin = plugin;
        this.guiKey = new NamespacedKey(plugin, "gui");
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
                autoRules = computeAutoRules(map, true);
                rebuildSnapshot(map);
                loaded = true;
                // 規則用到的物品有變時，等這次的材質包建完再為基岩版重建一次
                Bukkit.getScheduler().runTaskLater(plugin, () -> plugin.packs().rebuildIfBedrockPinnedChanged(), 60L);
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
        List<Rule> ordered = new ArrayList<>(names.size() + autoRules.size());
        for (String name : names) {
            ordered.add(all.get(name));
        }
        // 自動規則排在後面：同一個黏液科技 ID 有手動規則時以手動規則為準
        ordered.addAll(autoRules);
        for (Rule r : ordered) {
            String name = r.name();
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
        // CustomDisc 的唱片與號角：外觀由 CustomDisc 的設定決定（物品上的 customdisc:skin）
        if (CustomDiscSkins.available()) {
            watched.addAll(CustomDiscSkins.MATERIALS);
        }
        snap = new Snapshot(Collections.unmodifiableMap(all), byMaterial, byMarker, watched);
        if (clientSide()) {
            refreshViews();
        }
    }

    private boolean refreshQueued;

    /** 規則或外觀變了：下一 tick 重送線上玩家的背包與開著的介面，封包裡的外觀跟著換。 */
    public void refreshViews() {
        if (plugin.clientSkins() != null) {
            plugin.clientSkins().invalidate();
        }
        if (refreshQueued || !plugin.isEnabled()) {
            return;
        }
        refreshQueued = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            refreshQueued = false;
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.updateInventory();
            }
        });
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
            if (r.externalId() != null) {
                md.update(r.externalId().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest(), 0, 4);
        } catch (NoSuchAlgorithmException e) {
            return "0";
        }
    }

    public void shutdown() {
        stopTasks();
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
        autoRules = List.of();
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

    /** 由外觀檔名產生的黏液科技自動規則。 */
    public List<Rule> autoRules() {
        return autoRules;
    }

    /** 手動規則＋自動規則（基岩版對應用）。 */
    public List<Rule> allActiveRules() {
        List<Rule> out = activeRules();
        out.addAll(autoRules);
        return out;
    }

    public SlimefunHook slimefun() {
        return slimefun;
    }

    /**
     * 只對應到規則物品的外觀（檔名以 slimefun.skin-prefix 開頭）：外觀 id → 原版物品 id（小寫）。
     * 這些外觀在基岩版只對應規則用到的物品，不和其他物品交叉組合，避免幾百個外觀 × 幾十種物品的對應爆量。
     */
    public Map<String, Set<String>> pinnedBedrockItems() {
        String prefix = plugin.config().slimefunSkinPrefix();
        Map<String, Set<String>> out = new TreeMap<>();
        if (prefix.isEmpty()) {
            return out;
        }
        for (Rule r : allActiveRules()) {
            String skinName = r.skinId().length() > 3 ? r.skinId().substring(3) : "";
            if (!skinName.startsWith(prefix)) {
                continue;
            }
            Material m = Material.matchMaterial(r.material());
            if (m != null && m.isItem()) {
                out.computeIfAbsent(r.skinId(), k -> new TreeSet<>()).add(m.getKey().getKey());
            }
        }
        return out;
    }

    // ───────── 黏液科技自動規則 ─────────

    /**
     * 掃描 skins/2d/前綴*.png 與 skins/3d/前綴* 資料夾產生自動規則（檔名去掉前綴後轉大寫＝黏液科技 ID）。
     * 同一個 ID 已有手動規則時略過；材質用黏液科技查，查不到（ID 不存在或黏液科技還沒載入）的略過。
     */
    private List<Rule> computeAutoRules(Map<String, Rule> stored, boolean log) {
        PluginConfig c = plugin.config();
        String prefix = c.slimefunSkinPrefix();
        if (!c.slimefunAutoRules() || prefix.isEmpty()) {
            return List.of();
        }
        Set<String> manual = new HashSet<>();
        for (Rule r : stored.values()) {
            if (!r.removed() && r.mode() == RuleMode.SLIMEFUN && r.externalId() != null) {
                manual.add(r.externalId().toUpperCase(Locale.ROOT));
            }
        }
        Map<String, String> skins = new TreeMap<>();
        Path base = plugin.getDataFolder().toPath().resolve("skins");
        for (String name : listNames(base.resolve("2d"), prefix, true)) {
            skins.put(name, "2d/" + name);
        }
        // 同一個 ID 同時有 2D 與 3D 外觀時用 3D（例如方塊類物品另外做了立體模型）
        for (String name : listNames(base.resolve("3d"), prefix, false)) {
            skins.put(name, "3d/" + name);
        }
        if (skins.isEmpty()) {
            return List.of();
        }
        boolean sfReady = slimefun.available();
        List<Rule> out = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (Map.Entry<String, String> e : skins.entrySet()) {
            String name = e.getKey();
            String id = name.substring(prefix.length()).toUpperCase(Locale.ROOT);
            if (id.isEmpty() || manual.contains(id) || stored.containsKey(name)) {
                continue;
            }
            Material m = sfReady ? slimefun.materialOf(id) : null;
            if (m == null) {
                unresolved.add(id);
                continue;
            }
            out.add(new Rule(name, "", RuleMode.SLIMEFUN, e.getValue(), m.name(), null, id, 0L));
        }
        if (log) {
            if (!sfReady) {
                plugin.getLogger().info(plugin.messages().console("slimefun-auto-waiting", "count", skins.size()));
            } else {
                plugin.getLogger().info(plugin.messages().console("slimefun-auto-loaded", "count", out.size()));
                if (!unresolved.isEmpty()) {
                    plugin.getLogger().warning(plugin.messages().console("slimefun-auto-unresolved",
                            "count", unresolved.size(),
                            "ids", String.join(", ", unresolved.subList(0, Math.min(10, unresolved.size())))));
                }
            }
        }
        return List.copyOf(out);
    }

    /** 資料夾裡以前綴開頭的外觀名稱（2D 是 .png 檔，3D 是資料夾），不跟隨捷徑、只收合法名稱。 */
    private static List<String> listNames(Path dir, String prefix, boolean png) {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path p : stream) {
                String file = p.getFileName().toString().toLowerCase(Locale.ROOT);
                String name;
                if (png) {
                    if (!file.endsWith(".png") || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    name = file.substring(0, file.length() - 4);
                } else {
                    if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    name = file;
                }
                if (name.startsWith(prefix) && Rule.validName(name)) {
                    out.add(name);
                }
                if (out.size() >= 10000) {
                    break;
                }
            }
        } catch (IOException ignored) {
            // 讀不到資料夾時當作沒有
        }
        return out;
    }

    /** 重新計算自動規則；有變動時重建快照並回傳 true。 */
    public boolean refreshAutoRules(boolean log) {
        if (!ready()) {
            return false;
        }
        List<Rule> next = computeAutoRules(snap.all(), false);
        if (sameRules(next, autoRules)) {
            return false;
        }
        if (log) {
            // 有變動才在後台顯示結果
            next = computeAutoRules(snap.all(), true);
        }
        autoRules = next;
        rebuildSnapshot(new HashMap<>(snap.all()));
        return true;
    }

    /** Rule 有 byte[] 欄位，record 的 equals 不能直接比；自動規則沒有範本，比其他欄位即可。 */
    private static boolean sameRules(List<Rule> a, List<Rule> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            Rule x = a.get(i);
            Rule y = b.get(i);
            if (!x.name().equals(y.name()) || !x.skinId().equals(y.skinId()) || !x.material().equals(y.material())
                    || !java.util.Objects.equals(x.externalId(), y.externalId())) {
                return false;
            }
        }
        return true;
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
        return add(path, skinId, mode, held, null, saved);
    }

    /**
     * 新增或覆寫規則。
     *
     * @param explicitId SLIMEFUN 模式直接指定黏液科技 ID（不需要手持物品）；其他情況為 null
     */
    public AddResult add(String path, String skinId, RuleMode mode, ItemStack held, String explicitId,
                         Consumer<Boolean> saved) {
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
        Material material;
        String externalId = null;
        if (mode == RuleMode.SLIMEFUN && explicitId != null) {
            if (!slimefun.available()) {
                return AddResult.NO_SLIMEFUN;
            }
            externalId = explicitId.toUpperCase(Locale.ROOT);
            material = slimefun.materialOf(externalId);
            if (material == null) {
                return AddResult.UNKNOWN_SLIMEFUN_ID;
            }
        } else {
            if (held == null || held.isEmpty()) {
                return AddResult.EMPTY_HAND;
            }
            material = held.getType();
        }
        if (plugin.config().isBlocked(material)) {
            return AddResult.BLOCKED_MATERIAL;
        }
        if ((existing == null || existing.removed()) && activeCount() >= plugin.config().ruleMaxRules()) {
            return AddResult.LIMIT;
        }
        byte[] template = null;
        if (mode == RuleMode.SLIMEFUN) {
            if (externalId == null) {
                externalId = slimefun.idOf(held);
                if (externalId == null) {
                    return AddResult.NOT_SLIMEFUN_ITEM;
                }
            }
        } else if (mode == RuleMode.MYTHIC) {
            if (!mythic.available()) {
                return AddResult.NO_MYTHIC;
            }
            externalId = mythic.typeOf(held);
            if (externalId == null) {
                return AddResult.NOT_MYTHIC_ITEM;
            }
        } else {
            template = plugin.items().normalize(held).serializeAsBytes();
            if (template.length > plugin.config().ruleMaxTemplateBytes()) {
                return AddResult.TEMPLATE_TOO_LARGE;
            }
        }
        Rule rule = new Rule(name, folder, mode, skinId, material.name(), template, externalId, 0L);
        put(rule, saved);
        plugin.bedrockItems().note(material);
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
        String slimefunId = null;
        boolean slimefunChecked = false;
        for (Active a : candidates) {
            if (a.rule().mode() == RuleMode.TEMPLATE) {
                if (normalized == null) {
                    normalized = plugin.items().normalize(item);
                }
                if (a.template() != null && a.template().isSimilar(normalized)) {
                    return a;
                }
            } else if (a.rule().mode() == RuleMode.SLIMEFUN) {
                if (!slimefunChecked) {
                    slimefunId = slimefun.idOf(item);
                    slimefunChecked = true;
                }
                if (slimefunId != null && slimefunId.equalsIgnoreCase(a.rule().externalId())) {
                    return a;
                }
            } else {
                if (!mythicChecked) {
                    mythicType = mythic.typeOf(item);
                    mythicChecked = true;
                }
                if (mythicType != null && mythicType.equalsIgnoreCase(a.rule().externalId())) {
                    return a;
                }
            }
        }
        return null;
    }

    /**
     * 伺服器上的物品：只在封包套外觀時（{@link #clientSide()}）清掉舊版寫進物品的規則外觀，讓它和新做出來的物品相同、能疊在一起；
     * 沒有 PacketEvents 時照舊把外觀寫進物品。直接改動傳入的物品。
     *
     * @return 物品有改變
     */
    public boolean process(ItemStack item) {
        if (!clientSide()) {
            return applyLook(item);
        }
        return clean(item);
    }

    /** 清掉物品上規則套上的外觀（含 CustomDisc 的）；手動套的外觀沒有規則標記，不受影響。 */
    public boolean clean(ItemStack item) {
        if (!plugin.items().hasRuleMarker(item)) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        plugin.items().stripRule(meta);
        item.setItemMeta(meta);
        plugin.items().syncArmor(item);
        return true;
    }

    /** 規則外觀只套在送給玩家的封包上（需要 PacketEvents，config rules.client-side）。 */
    public boolean clientSide() {
        return clientView;
    }

    private volatile boolean clientView;
    private final NamespacedKey guiKey;

    /** 封包層啟用或停用時由 ClientSkins 設定。 */
    public void setClientSide(boolean on) {
        clientView = on;
        if (on) {
            menuViewers.clear();
        }
    }

    /** 這種材質有規則要看（封包執行緒的快速過濾）。 */
    public boolean watches(Material type) {
        return type != null && snap.watched().contains(type);
    }

    /**
     * 給用戶端看的複本：符合規則時回傳套好外觀、加上複本標記的新物品；不用改時回傳 null。不改動傳入的物品，可在封包執行緒呼叫。
     */
    public ItemStack render(ItemStack item) {
        if (item == null || item.isEmpty() || !plugin.config().rulesEnabled() || !ready()
                || !snap.watched().contains(item.getType())) {
            return null;
        }
        // ItemSkin 介面的按鈕與外觀預覽不換
        if (item.getPersistentDataContainer().has(guiKey)) {
            return null;
        }
        ItemStack copy = item.clone();
        if (!applyLook(copy)) {
            return null;
        }
        plugin.items().markView(copy);
        return copy;
    }

    /**
     * 依規則把外觀寫進物品（直接改動傳入的物品）。
     *
     * @return 物品有改變
     */
    public boolean applyLook(ItemStack item) {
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
        // CustomDisc 指定的外觀優先；拿掉指定後移除 CustomDisc 套上的外觀
        String cdSkin = CustomDiscSkins.MATERIALS.contains(type) ? CustomDiscSkins.skinOf(meta) : null;
        if (cdSkin != null) {
            Skin skin = plugin.packs().library().get(cdSkin);
            if (skin == null) {
                return false;
            }
            String cdMarker = CustomDiscSkins.MARKER_PREFIX + skin.id();
            NamespacedKey model = plugin.items().modelKey(skin, type, false);
            if (cdMarker.equals(marker) && model.equals(meta.getItemModel())) {
                return plugin.items().syncArmor(item);
            }
            plugin.items().applyRule(meta, model, skin.id(), cdMarker, plugin.config().tagDefault());
            item.setItemMeta(meta);
            plugin.items().syncArmor(item);
            plugin.bedrockItems().note(type);
            return true;
        }
        if (marker != null && marker.startsWith(CustomDiscSkins.MARKER_PREFIX)) {
            plugin.items().stripRule(meta);
            item.setItemMeta(meta);
            plugin.items().syncArmor(item);
            return true;
        }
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
            plugin.items().syncArmor(item);
            return true;
        }
        Skin skin = plugin.packs().library().get(match.rule().skinId());
        if (skin == null) {
            // 外觀檔案不見時不動物品，等外觀補回來
            return false;
        }
        NamespacedKey model = plugin.items().modelKey(skin, type, plugin.config().handheldForTools());
        if (match.marker().equals(marker) && model.equals(meta.getItemModel())) {
            // 外觀已套好；穿戴外觀可能是後來才加上的（skins/armor 新增檔案）
            return plugin.items().syncArmor(item);
        }
        if (!plugin.config().allowOverrideOtherModels() && plugin.items().hasForeignModel(meta)) {
            return false;
        }
        plugin.items().applyRule(meta, model, skin.id(), match.marker(), plugin.config().tagDefault());
        item.setItemMeta(meta);
        plugin.items().syncArmor(item);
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
        } else if (pluginMenu(holder)) {
            processInventory(top);
            if (!clientSide()) {
                menuViewers.add(viewer.getUniqueId());
                startMenuTask();
            }
        } else if (holder == null && slimefunMenus()) {
            // 黏液科技的介面打開後才記錄，下一 tick 再判斷
            UUID id = viewer.getUniqueId();
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayer(id);
                if (p != null && active() && p.getOpenInventory().getTopInventory() == top && slimefun.isMenu(id, top)) {
                    if (processInventory(top) > 0) {
                        slimefun.markDirty(id);
                    }
                    if (!clientSide()) {
                        menuViewers.add(id);
                        startMenuTask();
                    }
                }
            });
        }
        if (viewer instanceof Player p) {
            processInventory(p.getInventory());
        }
    }

    /**
     * 直接放進背包的物品（/sf give、/cd give、商店、禮包、任務獎勵、CustomDisc 編輯後自動更新等）沒有其他事件，
     * 背包格子一變就檢查那一格，不用等玩家打開背包或切換手上的格子才換上外觀。
     * 只處理規則有涵蓋的物品類型與唱片／號角；已經套好的物品 process 不會改動，不會一直觸發。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onSlotChange(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent event) {
        ItemStack now = event.getNewItemStack();
        if (!active() || now.isEmpty()) {
            return;
        }
        Material type = now.getType();
        if (!snap.watched().contains(type) && !CustomDiscSkins.MATERIALS.contains(type)) {
            return;
        }
        if (clientSide() && !plugin.items().hasRuleMarker(now)) {
            return;
        }
        Player player = event.getPlayer();
        int slot = event.getSlot();
        Bukkit.getScheduler().runTask(plugin, () -> {
            ItemStack cur = player.getInventory().getItem(slot);
            if (cur != null && process(cur)) {
                player.getInventory().setItem(slot, cur);
            }
        });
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
        menuViewers.remove(event.getPlayer().getUniqueId());
    }

    /** 關閉任何介面：更新自己的背包（例如從黏液科技指南或其他插件介面拿到的物品）。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        menuViewers.remove(id);
        if (!active() || !plugin.config().ruleApplyOnClose()) {
            return;
        }
        // 下一 tick 才處理：關閉時被放回背包的游標物品那時才在背包裡
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null && active()) {
                processInventory(p.getInventory());
            }
        });
    }

    /** 物品掉到地上（丟出、方塊或生物掉落、機器吐出）：掉落物直接換外觀，撿起來時能和背包裡的同種物品疊在一起。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        if (!active() || !plugin.config().ruleApplyOnDrop()) {
            return;
        }
        processEntity(event.getEntity());
    }

    /** 區塊載入：地上的物品與物品展示框。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (!active() || !plugin.config().ruleApplyOnEntitiesLoad()) {
            return;
        }
        for (Entity e : event.getEntities()) {
            processEntity(e);
        }
    }

    private void processEntity(Entity e) {
        if (e instanceof Item drop) {
            ItemStack item = drop.getItemStack();
            if (process(item)) {
                drop.setItemStack(item);
            }
        } else if (e instanceof ItemFrame frame) {
            ItemStack item = frame.getItem();
            if (process(item)) {
                frame.setItem(item, false);
            }
        }
    }

    /** 設定的 plugin-menus 有沒有黏液科技（它的介面沒有 InventoryHolder，要另外判斷）。 */
    private boolean slimefunMenus() {
        for (String n : plugin.config().ruleApplyOnPluginMenus()) {
            if (n.equalsIgnoreCase("Slimefun")) {
                return true;
            }
        }
        return false;
    }

    /** 介面是不是設定裡指定的插件建立的（例如黏液科技的機器、指南）。 */
    private boolean pluginMenu(InventoryHolder holder) {
        List<String> names = plugin.config().ruleApplyOnPluginMenus();
        if (holder == null || names.isEmpty()) {
            return false;
        }
        String owner;
        try {
            owner = JavaPlugin.getProvidingPlugin(holder.getClass()).getName();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return false;
        }
        for (String n : names) {
            if (n.equalsIgnoreCase(owner)) {
                return true;
            }
        }
        return false;
    }

    /** 開著指定插件介面時定時更新介面內容（機器做出的成品、其他人放進去的物品）。沒人開著時停止。 */
    private void startMenuTask() {
        int ticks = plugin.config().ruleMenuRefreshTicks();
        if (menuTask != null || ticks <= 0) {
            return;
        }
        menuTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (menuViewers.isEmpty() || !active()) {
                menuViewers.clear();
                menuTask.cancel();
                menuTask = null;
                return;
            }
            Set<Inventory> done = new HashSet<>();
            menuViewers.removeIf(id -> {
                Player p = Bukkit.getPlayer(id);
                if (p == null) {
                    return true;
                }
                Inventory top = p.getOpenInventory().getTopInventory();
                if (!pluginMenu(top.getHolder(false)) && !(slimefunMenus() && slimefun.isMenu(id, top))) {
                    return true;
                }
                if (done.add(top)) {
                    processInventory(top);
                }
                return false;
            });
        }, ticks, ticks);
    }

    /**
     * 匯出所有黏液科技物品與目前套用的外觀到 plugins/ItemSkin/slimefun-items.csv。
     *
     * @return {物品數, 沒有外觀的數量}；黏液科技沒在執行時回傳 null
     */
    public int[] exportSlimefun() throws IOException {
        List<SlimefunHook.Entry> all = slimefun.all();
        if (all == null) {
            return null;
        }
        Map<String, String> skinById = new HashMap<>();
        // 手動規則優先，與實際套用的順序相同
        for (Rule r : autoRules) {
            if (r.externalId() != null) {
                skinById.put(r.externalId().toUpperCase(Locale.ROOT), r.skinId());
            }
        }
        for (Rule r : snap.all().values()) {
            if (!r.removed() && r.mode() == RuleMode.SLIMEFUN && r.externalId() != null) {
                skinById.put(r.externalId().toUpperCase(Locale.ROOT), r.skinId());
            }
        }
        StringBuilder sb = new StringBuilder("id,addon,material,placeable,disabled,skin\n");
        int missing = 0;
        for (SlimefunHook.Entry e : all) {
            String skin = skinById.getOrDefault(e.id().toUpperCase(Locale.ROOT), "");
            if (skin.isEmpty() && !e.id().startsWith("_UI_")) {
                missing++;
            }
            sb.append(e.id()).append(',').append(e.addon()).append(',').append(e.material().name().toLowerCase(Locale.ROOT))
                    .append(',').append(e.placeable()).append(',').append(e.disabled()).append(',').append(skin).append('\n');
        }
        Files.writeString(plugin.getDataFolder().toPath().resolve("slimefun-items.csv"), sb.toString(), StandardCharsets.UTF_8);
        return new int[]{all.size(), missing};
    }

    /** 黏液科技 ID 目前對應的外觀 id（手動規則優先，再來是自動規則）；沒有時回傳 null。 */
    public String skinForSlimefun(String id) {
        if (id == null) {
            return null;
        }
        String up = id.toUpperCase(Locale.ROOT);
        for (Rule r : snap.all().values()) {
            if (!r.removed() && r.mode() == RuleMode.SLIMEFUN && up.equalsIgnoreCase(r.externalId())) {
                return r.skinId();
            }
        }
        for (Rule r : autoRules) {
            if (up.equalsIgnoreCase(r.externalId())) {
                return r.skinId();
            }
        }
        return null;
    }

    /** 停用插件時呼叫。 */
    public void stopTasks() {
        if (menuTask != null) {
            menuTask.cancel();
            menuTask = null;
        }
        menuViewers.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals("MythicMobs")) {
            mythic.reset();
        } else if (event.getPlugin().getName().equals("Slimefun")) {
            slimefun.reset();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin().getName().equals("MythicMobs")) {
            mythic.reset();
        } else if (event.getPlugin().getName().equals("Slimefun")) {
            slimefun.reset();
        }
    }

    /** 伺服器啟動完成：黏液科技與附加插件的物品都註冊好了，重新計算自動規則並更新基岩版對應。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerLoad(ServerLoadEvent event) {
        if (event.getType() != ServerLoadEvent.LoadType.STARTUP) {
            return;
        }
        // 再等 2 秒，讓啟動完成後才註冊物品的附加插件也註冊完
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (refreshAutoRules(true)) {
                scanOnline();
            }
            plugin.packs().rebuildIfBedrockPinnedChanged();
        }, 40L);
    }
}
