package clre20.itemSkin.pack;

import clre20.itemSkin.config.PluginConfig;

import clre20.itemSkin.ItemSkin;
import clre20.itemSkin.skin.SkinLibrary;
import clre20.itemSkin.util.Text;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 材質包：背景建立、交給 HttpHub、發送給玩家、追蹤每位玩家的載入狀態。
 * <p>
 * 執行緒：建立材質包只用一條背景執行緒（同時只會有一個建立工作）；其餘都在主執行緒。
 * 玩家狀態以 UUID 為鍵，離線時移除。
 */
public final class PackService implements Listener {

    /** 固定的材質包 UUID：重新發送時用戶端會取代舊版，不影響其他插件的材質包。 */
    public static final UUID PACK_ID = UUID.nameUUIDFromBytes("ItemSkin:resource-pack".getBytes(StandardCharsets.UTF_8));

    public enum Status { NONE, PENDING, ACCEPTED, DOWNLOADED, LOADED, DECLINED, FAILED, DISCARDED }

    /** 一位玩家的材質包狀態；hash 是最後一次發送的版本。 */
    private static final class PlayerPack {
        Status status = Status.NONE;
        String hash;
    }

    private final ItemSkin plugin;
    private final ExecutorService builder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ItemSkin-PackBuilder");
        t.setDaemon(true);
        return t;
    });
    private final Map<UUID, PlayerPack> players = new HashMap<>();

    private volatile SkinLibrary library = SkinLibrary.EMPTY;
    private volatile String hash;
    private byte[] zip;
    /** 基岩版材質包（交給 MCPackHub）；沒有時為 null。 */
    private byte[] bedrockZip;
    private PackBuilder.BedrockResult lastBedrock;
    private PackHost host;
    /** 有裝 MCPackHub 時交給它合併發送；否則為 null。 */
    private PackHubLink packHub;
    private boolean building;
    private boolean hostWarned;

    public PackService(ItemSkin plugin) {
        this.plugin = plugin;
    }

    public SkinLibrary library() {
        return library;
    }

    /** 目前材質包的 SHA-1；還沒建立或建立失敗時為 null。 */
    public String hash() {
        return hash;
    }

    public boolean building() {
        return building;
    }

    // ───────── 建立 ─────────

    /**
     * 在背景重新讀取外觀並建立材質包，完成後回到主執行緒套用。
     *
     * @return false 代表已經有建立工作在進行
     */
    public boolean rebuild(Consumer<PackBuilder.Result> done) {
        if (building) {
            return false;
        }
        building = true;
        PackBuilder.Settings settings = new PackBuilder.Settings(
                plugin.getDataFolder().toPath().resolve("skins"),
                plugin.config().maxTextureBytes(),
                plugin.config().maxTextureSize(),
                plugin.config().maxModelBytes(),
                plugin.config().maxTexturesPerModel(),
                plugin.config().maxSkins(),
                plugin.config().maxPackBytes(),
                plugin.config().minFormat(),
                plugin.config().maxFormat(),
                Text.plain(plugin.messages().get("pack.description")),
                bedrockSettings());
        builder.execute(() -> {
            PackBuilder.Result result;
            try {
                result = PackBuilder.build(settings);
            } catch (Throwable t) {
                result = new PackBuilder.Result(SkinLibrary.EMPTY, null, null, java.util.List.of(),
                        "pack-build-failed", new Object[]{"error", String.valueOf(t.getMessage())});
            }
            PackBuilder.Result r = result;
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                building = false;
                apply(r);
                if (done != null) {
                    done.accept(r);
                }
            });
        });
        return true;
    }

    /** 上次建立材質包時「只對應規則物品」的外觀清單（判斷要不要為基岩版重建）。 */
    private java.util.Map<String, java.util.Set<String>> lastPinned = java.util.Map.of();
    /** 有一次建立因為規則還沒讀完而沒寫 Geyser 檔案，規則讀完後要補建。 */
    private boolean pendingPinnedCheck;

    /** 規則用到的物品變了（例如黏液科技自動規則在啟動完成後才查到物品）時重建，讓基岩版對應跟上。 */
    public void rebuildIfBedrockPinnedChanged() {
        rebuildIfBedrockPinnedChanged(10);
    }

    private void rebuildIfBedrockPinnedChanged(int retries) {
        if (!plugin.config().bedrockEnabled() || !plugin.isEnabled()) {
            return;
        }
        if (building() || !plugin.rules().ready()) {
            // 材質包還在建或規則還在讀：稍後再檢查
            if (retries > 0) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> rebuildIfBedrockPinnedChanged(retries - 1), 40L);
            }
            return;
        }
        if (pendingPinnedCheck || !plugin.rules().pinnedBedrockItems().equals(lastPinned)) {
            pendingPinnedCheck = false;
            rebuild(null);
        }
    }

    /** 最後一次建立的基岩版結果；沒有開啟基岩版時為 null。 */
    public PackBuilder.BedrockResult lastBedrock() {
        return lastBedrock;
    }

    /** 在主執行緒算好基岩版設定：物品清單、Geyser 資料夾與要寫的檔案。 */
    private PackBuilder.Bedrock bedrockSettings() {
        PluginConfig c = plugin.config();
        if (!c.bedrockEnabled()) {
            return PackBuilder.Bedrock.DISABLED;
        }
        java.util.List<String> items = new java.util.ArrayList<>(plugin.bedrockItems().snapshot());
        // 有 CustomDisc 時，唱片與號角一定要對應（cd. 外觀只對應這些物品）
        if (clre20.itemSkin.rule.CustomDiscSkins.available()) {
            for (org.bukkit.Material m : clre20.itemSkin.rule.CustomDiscSkins.MATERIALS) {
                String id = m.getKey().getKey();
                if (!items.contains(id)) {
                    items.add(id);
                }
            }
            java.util.Collections.sort(items);
        }
        java.util.Set<String> tools = new java.util.HashSet<>();
        for (String id : items) {
            org.bukkit.Material m = org.bukkit.Material.matchMaterial(id);
            if (m != null && plugin.items().isTool(m)) {
                tools.add(id);
            }
        }
        java.nio.file.Path geyser = geyserFolder();
        java.nio.file.Path mappings = null;
        java.nio.file.Path pack = null;
        if (geyser != null) {
            mappings = geyser.resolve("custom_mappings").resolve(c.bedrockMappingsFileName());
            boolean hub = c.useMcPackHub() && Bukkit.getPluginManager().isPluginEnabled("MCPackHub");
            if (!hub && c.bedrockGeyserPackWithoutHub()) {
                pack = geyser.resolve("packs").resolve("itemskin.mcpack");
            }
            warnCustomContent(geyser);
        } else {
            plugin.getLogger().warning(plugin.messages().console("bedrock-geyser-missing"));
        }
        // 規則還沒讀完（啟動時或重新載入中）：這次不寫 Geyser 的檔案，避免寫出少了規則物品的對應；
        // Geyser 啟動時會讀到上一次完整的對應檔，規則讀完後會再檢查一次（rebuildIfBedrockPinnedChanged）
        boolean rulesReady = plugin.rules().ready();
        java.util.Map<String, java.util.Set<String>> pinned = rulesReady ? plugin.rules().pinnedBedrockItems() : lastPinned;
        if (rulesReady) {
            lastPinned = pinned;
        } else {
            mappings = null;
            pack = null;
            pendingPinnedCheck = true;
        }
        return new PackBuilder.Bedrock(true, c.bedrockGenerate3d(), items, java.util.Set.copyOf(tools),
                c.handheldForTools(), c.bedrockMaxItems(), mappings, pack, c.slimefunSkinPrefix(), pinned);
    }

    /** Geyser 的資料夾：config 有指定就用指定的（必須在 plugins 底下），否則找 Geyser-Spigot／Geyser-Paper。 */
    private java.nio.file.Path geyserFolder() {
        java.nio.file.Path pluginsDir = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        String configured = plugin.config().bedrockGeyserFolder();
        if (!configured.isEmpty() && !configured.equalsIgnoreCase("auto")) {
            java.nio.file.Path p = pluginsDir.resolve(configured).normalize();
            if (!p.startsWith(pluginsDir) || p.equals(pluginsDir)) {
                plugin.getLogger().warning(plugin.messages().console("bedrock-folder-invalid", "path", configured));
                return null;
            }
            return p;
        }
        for (String name : new String[]{"Geyser-Spigot", "Geyser-Paper", "Geyser-Bukkit"}) {
            org.bukkit.plugin.Plugin g = Bukkit.getPluginManager().getPlugin(name);
            if (g != null) {
                return g.getDataFolder().toPath().toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private boolean customContentWarned;

    /** Geyser 的 enable-custom-content 關閉時，自訂物品不會生效。 */
    private void warnCustomContent(java.nio.file.Path geyser) {
        if (customContentWarned) {
            return;
        }
        java.nio.file.Path cfg = geyser.resolve("config.yml");
        try {
            if (java.nio.file.Files.isRegularFile(cfg) && java.nio.file.Files.size(cfg) < 1024 * 1024) {
                String text = java.nio.file.Files.readString(cfg);
                if (java.util.regex.Pattern.compile("(?m)^\\s*enable-custom-content:\\s*false").matcher(text).find()) {
                    plugin.getLogger().warning(plugin.messages().console("bedrock-custom-content-off"));
                    customContentWarned = true;
                }
            }
        } catch (java.io.IOException | RuntimeException ignored) {
            // 讀不到就不提醒
        }
    }

    private void logBedrock(PackBuilder.BedrockResult b) {
        if (b == null) {
            return;
        }
        for (BedrockPack.Note n : b.notes()) {
            plugin.getLogger().warning(plugin.messages().console("bedrock-note", "skin", n.skin(),
                    "reason", plugin.messages().console(n.key(), n.vars())));
        }
        if (b.writeError() != null) {
            plugin.getLogger().warning(plugin.messages().console("bedrock-write-failed", "error", b.writeError()));
        }
        if (b.truncated()) {
            plugin.getLogger().warning(plugin.messages().console("bedrock-too-many", "max", plugin.config().bedrockMaxItems()));
        }
        plugin.getLogger().info(plugin.messages().console("bedrock-built", "items", b.items(), "definitions", b.definitions(),
                "size", b.mcpack() == null ? "-" : PackBuilder.size(b.mcpack().length)));
        if (b.mappingsChanged() || b.packChanged()) {
            plugin.getLogger().warning(plugin.messages().console("bedrock-restart"));
        }
    }

    private void apply(PackBuilder.Result r) {
        for (PackBuilder.Skip skip : r.skipped()) {
            String reason = plugin.messages().console(skip.reasonKey(), skip.vars());
            plugin.getLogger().warning(plugin.messages().console("skip", "skin", skip.skin(), "reason", reason));
        }
        library = r.library();
        if (plugin.rules() != null && plugin.rules().clientSide()) {
            // 外觀清單換了：封包裡的外觀跟著換
            plugin.rules().refreshViews();
        }
        String oldHash = hash;
        if (r.zip() == null) {
            plugin.getLogger().warning(plugin.messages().console(r.errorKey(), r.errorVars()));
            // 保留上一份可用的材質包，不讓玩家突然看不到外觀
            return;
        }
        zip = r.zip();
        hash = r.sha1();
        lastBedrock = r.bedrock();
        bedrockZip = r.bedrock() == null ? null : r.bedrock().mcpack();
        plugin.getLogger().info(plugin.messages().console("loaded",
                "skins", library.size(),
                "count2d", library.count(clre20.itemSkin.skin.SkinType.TWO_D),
                "count3d", library.count(clre20.itemSkin.skin.SkinType.THREE_D),
                "armor", library.armorCount(),
                "skipped", r.skipped().size(),
                "size", PackBuilder.size(zip.length),
                "hash", hash));
        logBedrock(r.bedrock());
        publish();
        if (packHub == null && oldHash != null && !oldHash.equals(hash) && plugin.config().resendOnUpdate()) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                PlayerPack state = players.get(p.getUniqueId());
                if (state != null && state.status != Status.NONE && state.status != Status.DECLINED) {
                    plugin.messages().send(p, "pack.updated-notify");
                    send(p);
                }
            }
        }
    }

    // ───────── 發送方式 ─────────

    /**
     * 選擇發送方式（啟動、重載、MCPackHub 或 HttpHub 啟用／停用時）：
     * MCPackHub（合併發送）→ HttpHub → 內建 HTTP 伺服器。
     */
    public void connectHost() {
        if (plugin.config().useMcPackHub() && Bukkit.getPluginManager().isPluginEnabled("MCPackHub")) {
            PackHubLink link = packHub;
            if (link == null) {
                try {
                    link = PackHubBridge.create(plugin);
                } catch (LinkageError e) {
                    link = null;
                }
            }
            if (link != null) {
                if (packHub == null) {
                    plugin.getLogger().info(plugin.messages().console("mcpackhub-used"));
                }
                packHub = link;
                closeHost();
                if (zip != null) {
                    link.submit(zip, bedrockZip);
                } else {
                    link.expect();
                }
                return;
            }
        }
        leavePackHub();
        closeHost();
        if (plugin.config().useHttpHub() && Bukkit.getPluginManager().isPluginEnabled("HttpHub")) {
            try {
                host = HttpHubHost.create(plugin);
            } catch (LinkageError e) {
                host = null;
            }
        }
        if (host == null) {
            String bind = plugin.config().selfHost();
            int port = plugin.config().selfPort();
            try {
                host = new SelfHost(bind, port, plugin.config().selfPublicUrl());
                String url = plugin.config().selfPublicUrl();
                plugin.getLogger().info(plugin.messages().console("self-host-started", "host", bind, "port", port,
                        "url", url != null ? url : plugin.messages().console("url-auto")));
            } catch (java.io.IOException | RuntimeException e) {
                plugin.getLogger().severe(plugin.messages().console("self-host-failed", "port", port,
                        "reason", String.valueOf(e.getMessage())));
            }
        }
        if (host == null) {
            if (!hostWarned) {
                plugin.getLogger().warning(plugin.messages().console("httphub-missing"));
                hostWarned = true;
            }
            return;
        }
        hostWarned = false;
        publish();
    }

    private void publish() {
        if (zip == null) {
            return;
        }
        PackHubLink link = packHub;
        if (link != null) {
            link.submit(zip, bedrockZip);
            return;
        }
        if (host == null) {
            return;
        }
        host.publish(zip);
        if (host instanceof HttpHubHost) {
            plugin.getLogger().info(plugin.messages().console("httphub-published"));
        }
        if (!host.running()) {
            plugin.getLogger().warning(plugin.messages().console("httphub-not-running"));
        }
    }

    private void closeHost() {
        PackHost h = host;
        host = null;
        if (h != null) {
            try {
                h.close();
            } catch (LinkageError | RuntimeException ignored) {
                // HttpHub 已先停用
            }
        }
    }

    /** 不再交給 MCPackHub：撤回提交。 */
    private void leavePackHub() {
        PackHubLink link = packHub;
        packHub = null;
        if (link != null) {
            try {
                link.withdraw();
            } catch (LinkageError | RuntimeException ignored) {
                // MCPackHub 已先停用
            }
        }
    }

    /** 玩家端目前使用的材質包 ID（交給 MCPackHub 時是合併包的 ID）。 */
    private UUID activePackId() {
        PackHubLink link = packHub;
        if (link != null) {
            try {
                return link.packId();
            } catch (LinkageError | RuntimeException e) {
                return PACK_ID;
            }
        }
        return PACK_ID;
    }

    public void shutdown() {
        builder.shutdownNow();
        packHub = null;
        closeHost();
        players.clear();
        zip = null;
    }

    // ───────── 發送 ─────────

    public enum SendResult { SENT, NOT_READY, NO_HOST, NO_URL }

    public SendResult send(Player player) {
        String h = hash;
        if (zip == null || h == null) {
            return SendResult.NOT_READY;
        }
        PackHubLink link = packHub;
        if (link != null) {
            link.resend(player);
            PlayerPack state = players.computeIfAbsent(player.getUniqueId(), k -> new PlayerPack());
            state.status = Status.PENDING;
            state.hash = h;
            return SendResult.SENT;
        }
        if (host == null) {
            return SendResult.NO_HOST;
        }
        String url = host.url(player);
        if (url == null) {
            return SendResult.NO_URL;
        }
        URI uri;
        try {
            // 網址加上雜湊：內容變動時網址也跟著變，用戶端不會用到快取的舊檔
            uri = URI.create(url + "?v=" + h);
        } catch (IllegalArgumentException e) {
            return SendResult.NO_URL;
        }
        ResourcePackRequest request = ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(PACK_ID, uri, h))
                .required(plugin.config().packRequired())
                .prompt(plugin.messages().component("pack.prompt"))
                .replace(false)
                .build();
        player.sendResourcePacks(request);
        PlayerPack state = players.computeIfAbsent(player.getUniqueId(), k -> new PlayerPack());
        state.status = Status.PENDING;
        state.hash = h;
        return SendResult.SENT;
    }

    /** 玩家目前的材質包狀態，對應 messages.yml 的 pack.status-* 鍵。 */
    public String statusKey(Player player) {
        if (zip == null || (host == null && packHub == null)) {
            return "pack.status-unavailable";
        }
        PlayerPack state = players.get(player.getUniqueId());
        if (state == null) {
            return "pack.status-none";
        }
        return switch (state.status) {
            case NONE -> "pack.status-none";
            case PENDING -> "pack.status-pending";
            case ACCEPTED -> "pack.status-accepted";
            case DOWNLOADED -> "pack.status-downloaded";
            case LOADED -> loadedKey(state);
            case DECLINED -> "pack.status-declined";
            case FAILED -> "pack.status-failed";
            case DISCARDED -> "pack.status-discarded";
        };
    }

    private String loadedKey(PlayerPack state) {
        PackHubLink link = packHub;
        if (link != null) {
            // 合併包要等 MCPackHub 合併後才會包含最新的外觀
            return link.upToDate() ? "pack.status-loaded" : "pack.status-outdated";
        }
        return hash != null && hash.equals(state.hash) ? "pack.status-loaded" : "pack.status-outdated";
    }

    // ───────── 事件 ─────────

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (packHub != null || !plugin.config().sendOnJoin()) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        Runnable task = () -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                send(p);
            }
        };
        long delay = plugin.config().joinDelayTicks();
        if (delay <= 0) {
            task.run();
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, task, delay);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        players.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStatus(PlayerResourcePackStatusEvent event) {
        if (!activePackId().equals(event.getID())) {
            return;
        }
        PlayerPack state = players.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new PlayerPack());
        state.status = switch (event.getStatus()) {
            case ACCEPTED -> Status.ACCEPTED;
            case DOWNLOADED -> Status.DOWNLOADED;
            case SUCCESSFULLY_LOADED -> Status.LOADED;
            case DECLINED -> Status.DECLINED;
            case DISCARDED -> Status.DISCARDED;
            default -> Status.FAILED;
        };
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        String name = event.getPlugin().getName();
        if (name.equals("HttpHub") || name.equals("MCPackHub")) {
            Bukkit.getScheduler().runTask(plugin, this::connectHost);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        String name = event.getPlugin().getName();
        if (name.equals("MCPackHub") && packHub != null) {
            packHub = null;
            plugin.getLogger().info(plugin.messages().console("mcpackhub-lost"));
            Bukkit.getScheduler().runTask(plugin, this::connectHost);
        } else if (name.equals("HttpHub") && host instanceof HttpHubHost) {
            host = null; // HttpHub 停用時會自動移除路徑
            Bukkit.getScheduler().runTask(plugin, this::connectHost);
        }
    }
}
