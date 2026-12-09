package clre20.itemSkin.rule;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;

/**
 * 透過反射讀取 MythicMobs 物品 ID（不需要編譯期相依）：
 * MythicBukkit.inst().getItemManager().getMythicTypeFromItem(ItemStack)。
 * 只在主執行緒使用；找不到 MythicMobs 或 API 變動時回傳 null。
 */
final class MythicHook {

    private boolean resolved;
    private Object itemManager;
    private Method getType;

    boolean available() {
        resolve();
        return getType != null;
    }

    String typeOf(ItemStack item) {
        resolve();
        if (getType == null || item == null || item.isEmpty()) {
            return null;
        }
        try {
            Object r = getType.invoke(itemManager, item);
            return r instanceof String s && !s.isBlank() ? s : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** MythicMobs 啟用或停用時重新查詢。 */
    void reset() {
        resolved = false;
        itemManager = null;
        getType = null;
    }

    private void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;
        if (!Bukkit.getPluginManager().isPluginEnabled("MythicMobs")) {
            return;
        }
        try {
            Class<?> main = Class.forName("io.lumine.mythic.bukkit.MythicBukkit", true,
                    Bukkit.getPluginManager().getPlugin("MythicMobs").getClass().getClassLoader());
            Object inst = main.getMethod("inst").invoke(null);
            Object manager = main.getMethod("getItemManager").invoke(inst);
            Method m = manager.getClass().getMethod("getMythicTypeFromItem", ItemStack.class);
            itemManager = manager;
            getType = m;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            itemManager = null;
            getType = null;
        }
    }
}
