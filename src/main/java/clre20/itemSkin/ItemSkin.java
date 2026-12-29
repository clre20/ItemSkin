package clre20.itemSkin;

import clre20.itemSkin.command.ItemSkinCommand;
import clre20.itemSkin.config.Messages;
import clre20.itemSkin.config.PluginConfig;
import clre20.itemSkin.gui.GuiManager;
import clre20.itemSkin.pack.PackService;
import clre20.itemSkin.rule.RuleService;
import clre20.itemSkin.skin.SkinItems;
import clre20.itemSkin.update.UpdateChecker;
import clre20.itemSkin.update.UpdateNotifier;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class ItemSkin extends JavaPlugin {

    private PluginConfig config;
    private Messages messages;
    private SkinItems items;
    private PackService packs;
    private clre20.itemSkin.pack.BedrockItems bedrockItems;
    private GuiManager gui;
    private RuleService rules;
    private UpdateChecker updates;
    private UpdateNotifier updateNotifier;
    private clre20.itemSkin.display.BlockDisplayService blockDisplays;
    private clre20.itemSkin.display.EntityDisplayService entityDisplays;
    private clre20.itemSkin.rule.ClientSkins clientSkins;
    private clre20.itemSkin.rule.LegacyCleanup cleanup;

    @Override
    public void onEnable() {
        config = new PluginConfig(this);
        messages = new Messages(this);
        loadFiles();

        items = new SkinItems(this);
        packs = new PackService(this);
        bedrockItems = new clre20.itemSkin.pack.BedrockItems(this);
        gui = new GuiManager(this);
        rules = new RuleService(this);
        updates = new UpdateChecker(getPluginMeta().getVersion());
        updateNotifier = new UpdateNotifier(this);
        blockDisplays = new clre20.itemSkin.display.BlockDisplayService(this);
        entityDisplays = new clre20.itemSkin.display.EntityDisplayService(this);

        getServer().getPluginManager().registerEvents(packs, this);
        getServer().getPluginManager().registerEvents(gui, this);
        getServer().getPluginManager().registerEvents(rules, this);
        getServer().getPluginManager().registerEvents(updateNotifier, this);
        getServer().getPluginManager().registerEvents(blockDisplays, this);
        getServer().getPluginManager().registerEvents(new clre20.itemSkin.display.HornCooldownSync(this), this);
        getServer().getPluginManager().registerEvents(entityDisplays, this);
        cleanup = new clre20.itemSkin.rule.LegacyCleanup(this);
        getServer().getPluginManager().registerEvents(cleanup, this);
        enableClientSkins();
        if (getServer().getCurrentTick() > 0) {
            // 伺服器已經在運作（例如 PlugManX 熱載入）：不會再收到 ServerLoadEvent
            getServer().getScheduler().runTask(this, cleanup::start);
        }

        PluginCommand command = getCommand("itemskin");
        if (command != null) {
            ItemSkinCommand executor = new ItemSkinCommand(this);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }

        // 排程在伺服器啟動完成後才執行：黏液科技的方塊資料與附加插件的物品那時都已載入
        getServer().getScheduler().runTaskLater(this, () -> {
            blockDisplays.start();
            entityDisplays.start();
        }, 100L);
        packs.connectHost();
        packs.rebuild(null);
        rules.reload(count -> {
            // 規則的範本物品加入基岩版對應（新物品會排程重建）
            for (var r : rules.allActiveRules()) {
                org.bukkit.Material m = org.bukkit.Material.matchMaterial(r.material());
                bedrockItems.note(m);
            }
        });
        if (getServer().getPluginManager().isPluginEnabled("HttpHub") && clre20.httpHub.api.HttpHubAPI.isAvailable()) {
            if (config().updateCheckOnStartup()) clre20.httpHub.api.HttpHubAPI.registerUpdateCheck(this, clre20.itemSkin.update.UpdateChecker.REPO, getPluginMeta().getVersion(), "itemskin.version", null);
        } else {
            updateNotifier.checkOnStartup();
        }
    }

    /** 規則外觀改在封包裡套（rules.client-side，需要 PacketEvents）；沒有 PacketEvents 時照舊寫進物品。 */
    public void enableClientSkins() {
        boolean want = config.ruleClientSide() && getServer().getPluginManager().isPluginEnabled("packetevents");
        if (want && clientSkins == null) {
            clientSkins = new clre20.itemSkin.rule.ClientSkins(this);
            clientSkins.register();
        } else if (!want && clientSkins != null) {
            clientSkins.unregister();
            clientSkins = null;
        }
        if (config.ruleClientSide() && clientSkins == null) {
            getLogger().warning(messages.console("client-side-no-packetevents"));
        }
    }

    public clre20.itemSkin.rule.ClientSkins clientSkins() {
        return clientSkins;
    }

    public clre20.itemSkin.rule.LegacyCleanup cleanup() {
        return cleanup;
    }

    @Override
    public void onDisable() {
        if (cleanup != null) {
            cleanup.stop();
        }
        if (clientSkins != null) {
            clientSkins.unregister();
            clientSkins = null;
        }
        if (blockDisplays != null) {
            blockDisplays.stop();
        }
        if (entityDisplays != null) {
            entityDisplays.stop();
        }
        if (gui != null) {
            gui.shutdown();
        }
        if (rules != null) {
            rules.shutdown();
        }
        if (packs != null) {
            packs.shutdown();
        }
        if (updates != null) {
            updates.shutdown();
        }
        Bukkit.getScheduler().cancelTasks(this);
    }

    /** 讀取（並自動補齊）config.yml 與 messages.yml。 */
    public void loadFiles() {
        config.load();
        messages.load();
        if (config.lastFilled() > 0) {
            getLogger().info(messages.console("config-filled", "count", config.lastFilled()));
        }
        if (messages.lastFilled() > 0) {
            getLogger().info(messages.console("messages-filled", "count", messages.lastFilled()));
        }
    }

    public PluginConfig config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }

    public SkinItems items() {
        return items;
    }

    public PackService packs() {
        return packs;
    }

    public clre20.itemSkin.pack.BedrockItems bedrockItems() {
        return bedrockItems;
    }

    public GuiManager gui() {
        return gui;
    }

    public RuleService rules() {
        return rules;
    }

    public clre20.itemSkin.display.BlockDisplayService blockDisplays() {
        return blockDisplays;
    }

    public clre20.itemSkin.display.EntityDisplayService entityDisplays() {
        return entityDisplays;
    }

    public UpdateChecker updates() {
        return updates;
    }

    public UpdateNotifier updateNotifier() {
        return updateNotifier;
    }
}
