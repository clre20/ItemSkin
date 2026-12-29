package clre20.itemSkin.pack;

import clre20.itemSkin.ItemSkin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 基岩版要對應的原版物品清單（主執行緒）。
 * <p>
 * Geyser 的對應以原版物品為單位，所以要知道外觀可能套在哪些物品上：config 的 bedrock.base-items、
 * 規則的範本物品，以及實際套用過外觀的物品（存在 bedrock-items.yml，下次重建材質包時加入）。
 * 新加入物品時會在一段時間後自動重建，讓下次重開伺服器時基岩版就看得到。
 */
public final class BedrockItems {

    private static final long REBUILD_DELAY_TICKS = 20L * 60;

    private final ItemSkin plugin;
    private final File file;
    private final Set<String> seen = new TreeSet<>();
    /** 已經看過的材質（封包執行緒快速判斷用）。 */
    private final Set<Material> known = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private boolean rebuildQueued;

    public BedrockItems(ItemSkin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "bedrock-items.yml");
        load();
    }

    private void load() {
        if (!file.isFile()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String s : y.getStringList("items")) {
            String id = normalize(s);
            if (id != null) {
                seen.add(id);
            }
        }
    }

    /** 記下套用過外觀的物品；第一次出現時存檔並排程重建。封包執行緒呼叫時轉到主執行緒。 */
    public void note(Material material) {
        if (!Bukkit.isPrimaryThread()) {
            if (material != null && plugin.isEnabled() && !known.contains(material)) {
                Bukkit.getScheduler().runTask(plugin, () -> note(material));
            }
            return;
        }
        if (material != null) {
            known.add(material);
        }
        if (!plugin.config().bedrockEnabled() || !plugin.config().bedrockAutoCollect() || material == null || !material.isItem()) {
            return;
        }
        String id = material.getKey().getKey();
        if (!seen.add(id)) {
            return;
        }
        save();
        if (!rebuildQueued) {
            rebuildQueued = true;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                rebuildQueued = false;
                if (!plugin.packs().building()) {
                    plugin.packs().rebuild(null);
                }
            }, REBUILD_DELAY_TICKS);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("ItemSkin 自動記錄：套用過外觀的物品，基岩版對應會包含這些物品。可以手動刪除不需要的項目。"));
        y.set("items", new ArrayList<>(seen));
        List<String> copy = new ArrayList<>(seen);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                YamlConfiguration out = new YamlConfiguration();
                out.options().setHeader(y.options().getHeader());
                out.set("items", copy);
                out.save(file);
            } catch (IOException e) {
                plugin.getLogger().warning(plugin.messages().console("bedrock-items-save-failed", "error", String.valueOf(e.getMessage())));
            }
        });
    }

    /** 這次建立材質包要對應的物品（排序、去重、只保留存在的物品）。 */
    public List<String> snapshot() {
        Set<String> all = new TreeSet<>();
        for (String s : plugin.config().bedrockBaseItems()) {
            String id = normalize(s);
            if (id != null) {
                all.add(id);
            }
        }
        all.addAll(seen);
        if (plugin.rules().ready()) {
            for (var r : plugin.rules().allActiveRules()) {
                String id = normalize(r.material());
                if (id != null) {
                    all.add(id);
                    seen.add(id);
                }
            }
        }
        return new ArrayList<>(all);
    }

    /** 物品名稱轉成小寫 id；不是物品時回傳 null。 */
    private static String normalize(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        Material m = Material.matchMaterial(s.trim().toUpperCase(Locale.ROOT));
        if (m == null || m.isLegacy() || !m.isItem() || m.isAir()) {
            return null;
        }
        return m.getKey().getKey();
    }
}
