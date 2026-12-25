package clre20.itemSkin.rule;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * 黏液科技（Slimefun）物品辨識。不依賴 Slimefun 的編譯期 API：
 * <ul>
 *   <li>物品 ID 直接讀 PDC 的 slimefun:slimefun_item（黏液科技自己判斷物品也是看這個）</li>
 *   <li>ID 對應的原版材質用反射呼叫 SlimefunItem.getById(id).getItem()，只在建立規則時使用</li>
 * </ul>
 * 只在主執行緒使用。
 */
public final class SlimefunHook {

    private static final NamespacedKey ID_KEY = new NamespacedKey("slimefun", "slimefun_item");
    private static final String ITEM_CLASS = "io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem";

    private Method getById;
    private Method getItem;
    private boolean resolved;

    /** 黏液科技有沒有在執行。 */
    public boolean available() {
        return Bukkit.getPluginManager().isPluginEnabled("Slimefun");
    }

    /** 物品的黏液科技 ID；不是黏液科技物品時回傳 null。 */
    public String idOf(ItemStack item) {
        if (item == null || item.isEmpty() || !item.hasItemMeta()) {
            return null;
        }
        return idOf(item.getItemMeta());
    }

    public String idOf(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        String id = meta.getPersistentDataContainer().get(ID_KEY, PersistentDataType.STRING);
        return id == null || id.isBlank() ? null : id;
    }

    /** ID 對應的原版材質；黏液科技沒在執行、ID 不存在或 API 不相容時回傳 null。 */
    public Material materialOf(String id) {
        if (id == null || !available() || !resolve()) {
            return null;
        }
        try {
            Object sf = getById.invoke(null, id.toUpperCase(Locale.ROOT));
            if (sf == null) {
                return null;
            }
            Object stack = getItem.invoke(sf);
            return stack instanceof ItemStack is && !is.isEmpty() ? is.getType() : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private boolean resolve() {
        if (resolved) {
            return getById != null;
        }
        resolved = true;
        try {
            Plugin sf = Bukkit.getPluginManager().getPlugin("Slimefun");
            if (sf == null) {
                return false;
            }
            Class<?> c = Class.forName(ITEM_CLASS, true, sf.getClass().getClassLoader());
            getById = c.getMethod("getById", String.class);
            getItem = c.getMethod("getItem");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getById = null;
            getItem = null;
            return false;
        }
    }

    /** 黏液科技重新載入或關閉時重新取得方法。 */
    public void reset() {
        resolved = false;
        getById = null;
        getItem = null;
    }
}
