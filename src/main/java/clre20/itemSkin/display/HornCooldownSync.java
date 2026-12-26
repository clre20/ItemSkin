package clre20.itemSkin.display;

import clre20.itemSkin.ItemSkin;
import io.papermc.paper.event.player.PlayerItemGroupCooldownEvent;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * 基岩版玩家的山羊角冷卻：Geyser 把冷卻送成基岩版的 goat_horn 類別，換了外觀的山羊角（Geyser 自訂物品）
 * 用的是對應檔裡的 itemskin:goat_horn 類別，所以山羊角開始冷卻時同步設定這個類別，自訂外觀的號角也會顯示冷卻。
 */
public final class HornCooldownSync implements Listener {

    static final Key GOAT_HORN = Key.key("minecraft", "goat_horn");
    static final Key SKIN_GROUP = Key.key("itemskin", "goat_horn");

    private final ItemSkin plugin;

    public HornCooldownSync(ItemSkin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCooldown(PlayerItemGroupCooldownEvent event) {
        Player player = event.getPlayer();
        if (!GOAT_HORN.equals(event.getCooldownGroup()) || player.getUniqueId().getMostSignificantBits() != 0L) {
            return;
        }
        int ticks = event.getCooldown();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.setCooldown(SKIN_GROUP, ticks);
            }
        });
    }
}
