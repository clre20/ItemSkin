package clre20.itemSkin.config;

import clre20.itemSkin.ItemSkin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * config.yml。啟動與重載時自動補上缺少的設定，原本的值保留。
 * 所有讀取都有預設值與範圍限制，設定檔寫錯也不會出錯。
 * 常用的值在 load() 時讀成欄位，事件中不再查 YAML。
 */
public final class PluginConfig {

    private final ItemSkin plugin;
    private volatile YamlConfiguration yaml = new YamlConfiguration();
    private int lastFilled;

    private volatile Set<Material> blockedMaterials = EnumSet.noneOf(Material.class);

    public PluginConfig(ItemSkin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        YamlFiles.Loaded loaded = YamlFiles.load(plugin, "config.yml", PluginConfig::migrate,
                (file, reason) -> plugin.getLogger().warning("config.yml: " + reason));
        yaml = loaded.yaml();
        lastFilled = loaded.filled();

        Set<Material> blocked = EnumSet.noneOf(Material.class);
        for (String s : yaml.getStringList("apply.blocked-materials")) {
            if (s == null) {
                continue;
            }
            Material m = Material.matchMaterial(s.trim().toUpperCase(Locale.ROOT));
            if (m != null) {
                blocked.add(m);
            }
        }
        blockedMaterials = blocked;
    }

    /**
     * 舊版設定搬移：
     * <ul>
     *   <li>config-version 1 的 pack.required 預設是 false；1.2.0 起預設改為 auto（照 server.properties）。
     *   舊檔維持預設 false 的改成 auto，填 true 的保留。</li>
     * </ul>
     */
    private static void migrate(YamlConfiguration user, YamlConfiguration merged) {
        int version = user.getInt("config-version", 1);
        if (version < 2 && user.isBoolean("pack.required") && !user.getBoolean("pack.required")) {
            merged.set("pack.required", "auto");
        }
    }

    public int lastFilled() {
        return lastFilled;
    }

    public String prefix() {
        return yaml.getString("prefix", "&8[&dItemSkin&8] &r");
    }

    // ───── 外觀 ─────

    public int maxTextureBytes() {
        return clamp(yaml.getInt("skins.max-texture-kb", 1024), 1, 16384) * 1024;
    }

    public int maxTextureSize() {
        return clamp(yaml.getInt("skins.max-texture-size", 1024), 16, 8192);
    }

    public int maxModelBytes() {
        return clamp(yaml.getInt("skins.max-model-kb", 512), 1, 8192) * 1024;
    }

    public int maxTexturesPerModel() {
        return clamp(yaml.getInt("skins.max-textures-per-model", 32), 1, 256);
    }

    public int maxSkins() {
        return clamp(yaml.getInt("skins.max-skins", 500), 1, 10000);
    }

    public boolean handheldForTools() {
        return yaml.getBoolean("skins.handheld-for-tools", true);
    }

    // ───── 材質包 ─────

    public long maxPackBytes() {
        return clamp(yaml.getInt("pack.max-size-mb", 64), 1, 512) * 1024L * 1024L;
    }

    public int minFormat() {
        return clamp(yaml.getInt("pack.min-format", 46), 1, 9999);
    }

    public int maxFormat() {
        return Math.max(minFormat(), clamp(yaml.getInt("pack.max-format", 999), 1, 9999));
    }

    public long joinDelayTicks() {
        return clamp(yaml.getInt("pack.join-delay-ticks", 20), 0, 1200);
    }

    public boolean sendOnJoin() {
        return yaml.getBoolean("pack.send-on-join", true);
    }

    /** 是否強制接受材質包；auto（預設）照 server.properties 的 require-resource-pack。 */
    public boolean packRequired() {
        Object v = yaml.get("pack.required", "auto");
        if (v instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (s.equals("true")) {
            return true;
        }
        if (s.equals("false")) {
            return false;
        }
        return Bukkit.getServer().isResourcePackRequired();
    }

    public boolean resendOnUpdate() {
        return yaml.getBoolean("pack.resend-on-update", true);
    }

    // ───── 基岩版 ─────

    public boolean bedrockEnabled() {
        return yaml.getBoolean("bedrock.enabled", true);
    }

    public boolean bedrockGenerate3d() {
        return yaml.getBoolean("bedrock.generate-3d", true);
    }

    public String bedrockGeyserFolder() {
        String s = yaml.getString("bedrock.geyser-folder", "auto");
        return s == null ? "auto" : s.trim();
    }

    /** 對應檔檔名（只能是 .json，不能含路徑）。 */
    public String bedrockMappingsFileName() {
        String s = yaml.getString("bedrock.mappings-file", "itemskin.json");
        if (s == null || !s.matches("[A-Za-z0-9_.-]{1,64}\\.json") || s.startsWith(".")) {
            return "itemskin.json";
        }
        return s;
    }

    public boolean bedrockGeyserPackWithoutHub() {
        return yaml.getBoolean("bedrock.geyser-pack-without-mcpackhub", true);
    }

    public java.util.List<String> bedrockBaseItems() {
        return yaml.getStringList("bedrock.base-items");
    }

    public boolean bedrockAutoCollect() {
        return yaml.getBoolean("bedrock.auto-collect-items", true);
    }

    public int bedrockMaxItems() {
        return clamp(yaml.getInt("bedrock.max-definitions", 4000), 1, 50000);
    }

    // ───── 黏液科技 ─────

    public boolean slimefunAutoRules() {
        return yaml.getBoolean("slimefun.auto-rules", false);
    }

    /** 自動規則外觀的檔名前綴（小寫）；只能用外觀名稱允許的字元，不合法時視為空字串（停用）。 */
    public String slimefunSkinPrefix() {
        String p = yaml.getString("slimefun.skin-prefix", "sf.");
        p = p == null ? "" : p.trim().toLowerCase(java.util.Locale.ROOT);
        return p.matches("[a-z0-9_.-]{1,16}") ? p : "";
    }

    public boolean useMcPackHub() {
        return yaml.getBoolean("pack.use-mcpackhub", true);
    }

    public boolean useHttpHub() {
        return yaml.getBoolean("pack.use-httphub", true);
    }

    public String selfHost() {
        String s = yaml.getString("pack.self-host.host", "0.0.0.0");
        return s == null || s.isBlank() ? "0.0.0.0" : s.trim();
    }

    public int selfPort() {
        return clamp(yaml.getInt("pack.self-host.port", 52013), 1, 65535);
    }

    /** 自訂的下載網址根目錄（結尾沒有 /）；auto 時回傳 null。 */
    public String selfPublicUrl() {
        String s = yaml.getString("pack.self-host.public-url", "auto");
        if (s == null || s.isBlank() || s.trim().equalsIgnoreCase("auto")) {
            return null;
        }
        s = s.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    // ───── 套用 ─────

    public boolean perSkinPermission() {
        return yaml.getBoolean("apply.per-skin-permission", false);
    }

    public boolean allowOverrideOtherModels() {
        return yaml.getBoolean("apply.allow-override-other-models", false);
    }

    public boolean isBlocked(Material material) {
        return blockedMaterials.contains(material);
    }

    public boolean tagDefault() {
        return yaml.getBoolean("apply.tag-default", true);
    }

    // ───── 規則自動套用 ─────

    public boolean rulesEnabled() {
        return yaml.getBoolean("rules.enabled", true);
    }

    public boolean ruleApplyOnJoin() {
        return yaml.getBoolean("rules.apply-on.join", true);
    }

    public boolean ruleApplyOnOpen() {
        return yaml.getBoolean("rules.apply-on.open-container", true);
    }

    public boolean ruleApplyOnPickup() {
        return yaml.getBoolean("rules.apply-on.pickup", true);
    }

    public boolean ruleApplyOnHeld() {
        return yaml.getBoolean("rules.apply-on.held", true);
    }

    public boolean blockDisplayEnabled() {
        return yaml.getBoolean("block-display.enabled", true);
    }

    public boolean blockDisplayBedrock() {
        return yaml.getBoolean("block-display.bedrock", true);
    }

    /** 只送給這個距離（格）內的玩家。 */
    public double blockDisplayDistance() {
        return Math.max(8, Math.min(256, yaml.getDouble("block-display.view-distance", 48)));
    }

    /** 每位玩家最多顯示幾個（超過時顯示最近的）。 */
    public int blockDisplayMaxPerPlayer() {
        return Math.max(1, Math.min(10000, yaml.getInt("block-display.max-per-player", 500)));
    }

    /** 每位玩家每 tick 最多送出幾個新的顯示（避免一次塞住連線）。 */
    public int blockDisplaySpawnPerTick() {
        return Math.max(1, Math.min(5000, yaml.getInt("block-display.spawn-per-tick", 100)));
    }

    /** 每 tick 檢查變動（機器人移動等）最多花幾毫秒。 */
    public double blockDisplayCheckBudgetMs() {
        return Math.max(0.05, Math.min(5.0, yaml.getDouble("block-display.check-budget-ms", 0.5)));
    }

    /** 玩家看得到的方塊，每個每隔幾秒檢查一次是否變動（機器人移動等）。 */
    public double blockDisplayCheckIntervalSeconds() {
        return Math.max(0.5, Math.min(60, yaml.getDouble("block-display.check-interval-seconds", 3)));
    }

    /** 每隔幾分鐘重新讀一次黏液科技的方塊資料（0 = 不重讀）。 */
    public int blockDisplayRescanMinutes() {
        return Math.max(0, yaml.getInt("block-display.rescan-minutes", 10));
    }

    /** 六面都被不透明方塊包住的不顯示。 */
    public boolean blockDisplayHideEnclosed() {
        return yaml.getBoolean("block-display.hide-enclosed", true);
    }

    /** 基岩版掉落物代理每隔幾 tick 跟著移動一次。 */
    public int bedrock3dFollowTicks() {
        return Math.max(2, Math.min(200, yaml.getInt("bedrock-3d.follow-ticks", 10)));
    }

    public float blockDisplayViewRange() {
        return (float) yaml.getDouble("block-display.view-range", 1.0);
    }

    public double blockDisplayBedrockYawOffset() {
        return yaml.getDouble("block-display.bedrock-yaw-offset", 0.0);
    }

    public boolean bedrock3dDrops() {
        return yaml.getBoolean("bedrock-3d.drops", true);
    }

    public boolean bedrock3dItemFrames() {
        return yaml.getBoolean("bedrock-3d.item-frames", true);
    }

    public double bedrock3dDropScale() {
        return yaml.getDouble("bedrock-3d.drop-scale", 0.28);
    }

    public double bedrock3dFrameScale() {
        return yaml.getDouble("bedrock-3d.frame-scale", 0.5);
    }

    public boolean ruleApplyOnClose() {
        return yaml.getBoolean("rules.apply-on.close", true);
    }

    public boolean ruleApplyOnDrop() {
        return yaml.getBoolean("rules.apply-on.drop", true);
    }

    public boolean ruleClientSide() {
        return yaml.getBoolean("rules.client-side", true);
    }

    public boolean ruleCleanupSlimefun() {
        return yaml.getBoolean("rules.cleanup.slimefun-machines", true);
    }

    public boolean ruleCleanupContainers() {
        return yaml.getBoolean("rules.cleanup.containers", true);
    }

    public boolean ruleApplyOnEntitiesLoad() {
        return yaml.getBoolean("rules.apply-on.chunk-load", true);
    }

    public java.util.List<String> ruleApplyOnPluginMenus() {
        return yaml.getStringList("rules.apply-on.plugin-menus");
    }

    public int ruleMenuRefreshTicks() {
        return Math.max(0, yaml.getInt("rules.apply-on.menu-refresh-ticks", 20));
    }

    public int ruleMaxRules() {
        return clamp(yaml.getInt("rules.max-rules", 1000), 1, 100000);
    }

    public int ruleMaxTemplateBytes() {
        return clamp(yaml.getInt("rules.max-template-kb", 64), 1, 1024) * 1024;
    }

    public int ruleRemovedKeepDays() {
        return clamp(yaml.getInt("rules.removed-keep-days", 90), 1, 3650);
    }

    /** yaml、sqlite 或 mysql（寫錯時用 yaml）。 */
    public String ruleStorageType() {
        String s = yaml.getString("rules.storage.type", "yaml");
        s = s == null ? "yaml" : s.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "sqlite", "mysql" -> s;
            default -> "yaml";
        };
    }

    /** SQLite 檔名（只能是插件資料夾裡的檔名，不能含路徑）。 */
    public String ruleSqliteFile() {
        String s = yaml.getString("rules.storage.sqlite-file", "rules.db");
        if (s == null || !s.matches("[A-Za-z0-9_.-]{1,64}") || s.startsWith(".")) {
            return "rules.db";
        }
        return s;
    }

    public String ruleTablePrefix() {
        String s = yaml.getString("rules.storage.table-prefix", "itemskin_");
        if (s == null || !s.matches("[A-Za-z0-9_]{0,32}")) {
            return "itemskin_";
        }
        return s;
    }

    public String mysqlHost() {
        String s = yaml.getString("rules.storage.mysql.host", "localhost");
        return s == null || !s.matches("[A-Za-z0-9.:\\[\\]_-]{1,255}") ? "localhost" : s;
    }

    public int mysqlPort() {
        return clamp(yaml.getInt("rules.storage.mysql.port", 3306), 1, 65535);
    }

    public String mysqlDatabase() {
        String s = yaml.getString("rules.storage.mysql.database", "minecraft");
        return s == null || !s.matches("[A-Za-z0-9_$-]{1,64}") ? "minecraft" : s;
    }

    public String mysqlUser() {
        String s = yaml.getString("rules.storage.mysql.username", "root");
        return s == null ? "root" : s;
    }

    public String mysqlPassword() {
        String s = yaml.getString("rules.storage.mysql.password", "");
        return s == null ? "" : s;
    }

    public boolean mysqlSsl() {
        return yaml.getBoolean("rules.storage.mysql.use-ssl", false);
    }

    // ───── 更新檢查 ─────

    public boolean updateCheckOnStartup() {
        return yaml.getBoolean("update-checker.check-on-startup", true);
    }

    public boolean updateNotifyOnJoin() {
        return yaml.getBoolean("update-checker.notify-on-join", true);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
