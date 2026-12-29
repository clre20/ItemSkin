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

    private java.lang.reflect.Field menusField;
    private Method toInventory;
    private boolean menusResolved;

    /**
     * 玩家開著的是不是黏液科技的介面（機器、指南、附加插件的介面）。
     * 黏液科技的介面沒有 InventoryHolder，改看它自己記錄的「玩家 → 開著的選單」（打開後才寫入，要晚一 tick 檢查）。
     */
    public boolean isMenu(java.util.UUID player, org.bukkit.inventory.Inventory top) {
        if (top == null || !available() || !resolveMenus()) {
            return false;
        }
        try {
            Object menu = ((java.util.Map<?, ?>) menusField.get(null)).get(player);
            return menu != null && toInventory.invoke(menu) == top;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private boolean resolveMenus() {
        if (menusResolved) {
            return menusField != null;
        }
        menusResolved = true;
        try {
            ClassLoader cl = Bukkit.getPluginManager().getPlugin("Slimefun").getClass().getClassLoader();
            Class<?> listener = Class.forName("me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.MenuListener", true, cl);
            Class<?> chestMenu = Class.forName("me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu", true, cl);
            menusField = listener.getDeclaredField("menus");
            menusField.setAccessible(true);
            toInventory = chestMenu.getMethod("toInventory");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            menusField = null;
            toInventory = null;
            return false;
        }
    }

    private Method checkId;
    private Method rawStorage;
    private boolean storageResolved;

    /** 這個位置放的黏液科技方塊 ID；不是黏液科技方塊時回傳 null。 */
    public String idAt(org.bukkit.Location loc) {
        if (loc == null || !available() || !resolveStorage()) {
            return null;
        }
        try {
            return (String) checkId.invoke(null, loc);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** 世界裡所有黏液科技方塊的位置（複製一份，可放心走訪）；失敗時回傳空清單。 */
    public java.util.List<org.bukkit.Location> locations(org.bukkit.World world) {
        if (world == null || !available() || !resolveStorage()) {
            return java.util.List.of();
        }
        try {
            java.util.Map<?, ?> map = (java.util.Map<?, ?>) rawStorage.invoke(null, world);
            java.util.List<org.bukkit.Location> out = new java.util.ArrayList<>(map.size());
            for (Object k : map.keySet().toArray()) {
                if (k instanceof org.bukkit.Location l) {
                    out.add(l);
                }
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return java.util.List.of();
        }
    }

    private boolean resolveStorage() {
        if (storageResolved) {
            return checkId != null;
        }
        storageResolved = true;
        try {
            ClassLoader cl = Bukkit.getPluginManager().getPlugin("Slimefun").getClass().getClassLoader();
            Class<?> bs = Class.forName("me.mrCookieSlime.Slimefun.api.BlockStorage", true, cl);
            checkId = bs.getMethod("checkID", org.bukkit.Location.class);
            rawStorage = bs.getMethod("getRawStorage", org.bukkit.World.class);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            checkId = null;
            rawStorage = null;
            return false;
        }
    }

    private Method getInventory;
    private Method markDirty;
    private boolean blockMenuResolved;

    /** 這個位置的黏液科技機器介面（BlockMenu）；沒有時回傳 null。型別用 Object，不必載入黏液科技的類別。 */
    public Object menuAt(org.bukkit.Location loc) {
        if (loc == null || !available() || !resolveBlockMenu() || !resolveMenus()) {
            return null;
        }
        try {
            return getInventory.invoke(null, loc);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** 機器介面的格子（直接改動會反映到機器上，改完要 {@link #markDirty(Object)} 才會存檔）。 */
    public org.bukkit.inventory.Inventory inventoryOf(Object menu) {
        if (menu == null || !resolveMenus()) {
            return null;
        }
        try {
            return (org.bukkit.inventory.Inventory) toInventory.invoke(menu);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** 標記機器介面有變動，黏液科技下次自動存檔時寫入。指南等不用存檔的介面忽略。 */
    public void markDirty(Object menu) {
        if (menu == null || !resolveBlockMenu()) {
            return;
        }
        try {
            if (markDirty.getDeclaringClass().isInstance(menu)) {
                markDirty.invoke(menu);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // 舊版沒有 markDirty 時不處理
        }
    }

    /** 玩家開著的黏液科技介面標記成有變動。 */
    public void markDirty(java.util.UUID player) {
        if (!available() || !resolveMenus()) {
            return;
        }
        try {
            markDirty(((java.util.Map<?, ?>) menusField.get(null)).get(player));
        } catch (ReflectiveOperationException | RuntimeException e) {
            // 讀不到時不處理
        }
    }

    /**
     * InfinityExpansion 的儲存單元在機器資料讀進來時就把範本快取起來（之後只比對快取）：格子清過後讓它依目前的格子重建快取。
     * 其他機器（例如 FluffyMachines 蓬鬆桶每次都讀格子）不用處理。
     */
    public void rebuildStorageCache(org.bukkit.Location loc, Object menu) {
        if (loc == null || menu == null || !resolveStorage()) {
            return;
        }
        try {
            Object sf = Class.forName(ITEM_CLASS, true, Bukkit.getPluginManager().getPlugin("Slimefun").getClass().getClassLoader())
                    .getMethod("getById", String.class).invoke(null, checkId.invoke(null, loc));
            for (Class<?> c = sf == null ? null : sf.getClass(); c != null; c = c.getSuperclass()) {
                if (c.getName().equals("io.github.mooy1.infinityexpansion.items.storage.StorageUnit")) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (m.getName().equals("onNewInstance") && m.getParameterCount() == 2) {
                            m.setAccessible(true);
                            m.invoke(sf, menu, loc.getBlock());
                            return;
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // 版本不同時不處理：下次重開伺服器會用清過的格子建立快取
        }
    }

    private boolean resolveBlockMenu() {
        if (blockMenuResolved) {
            return getInventory != null;
        }
        blockMenuResolved = true;
        try {
            ClassLoader cl = Bukkit.getPluginManager().getPlugin("Slimefun").getClass().getClassLoader();
            Class<?> bs = Class.forName("me.mrCookieSlime.Slimefun.api.BlockStorage", true, cl);
            Class<?> dirty = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu", true, cl);
            getInventory = bs.getMethod("getInventory", org.bukkit.Location.class);
            markDirty = dirty.getMethod("markDirty");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getInventory = null;
            markDirty = null;
            return false;
        }
    }

    /** 黏液科技物品原本的樣子（複製一份）；找不到時回傳 null。 */
    public ItemStack originalItem(String id) {
        if (id == null || !available() || !resolve()) {
            return null;
        }
        try {
            Object sf = getById.invoke(null, id.toUpperCase(Locale.ROOT));
            Object stack = sf == null ? null : getItem.invoke(sf);
            return stack instanceof ItemStack is && !is.isEmpty() ? is.clone() : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private final java.util.Map<String, Boolean> colorCycling = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 放好後會自己一直換顏色的方塊（彩虹羊毛、玻璃、陶土等，含節日版與附加插件）：ticker 是黏液科技的 RainbowTickHandler。
     * 這類方塊的變色就是它的外觀，放好的方塊不蓋外觀。
     */
    public boolean isColorCycling(String id) {
        if (id == null || !available() || !resolve()) {
            return false;
        }
        return colorCycling.computeIfAbsent(id.toUpperCase(Locale.ROOT), key -> {
            try {
                Object sf = getById.invoke(null, key);
                Object ticker = sf == null ? null : sf.getClass().getMethod("getBlockTicker").invoke(sf);
                for (Class<?> c = ticker == null ? null : ticker.getClass(); c != null; c = c.getSuperclass()) {
                    if (c.getSimpleName().equals("RainbowTickHandler")) {
                        return true;
                    }
                }
                return false;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        });
    }

    /** 一個已註冊的黏液科技物品。 */
    public record Entry(String id, String addon, Material material, boolean placeable, boolean disabled) {
    }

    /**
     * 列出所有已註冊的黏液科技物品（含附加插件）。可放置 = 原版材質是方塊（含頭顱）且沒有標記成不可放置。
     *
     * @return 黏液科技沒在執行或 API 不相容時回傳 null
     */
    public java.util.List<Entry> all() {
        if (!available()) {
            return null;
        }
        try {
            ClassLoader cl = Bukkit.getPluginManager().getPlugin("Slimefun").getClass().getClassLoader();
            Class<?> main = Class.forName("io.github.thebusybiscuit.slimefun4.implementation.Slimefun", true, cl);
            Class<?> notPlaceable = Class.forName("io.github.thebusybiscuit.slimefun4.core.attributes.NotPlaceable", true, cl);
            Object registry = main.getMethod("getRegistry").invoke(null);
            java.util.List<?> items = (java.util.List<?>) registry.getClass().getMethod("getAllSlimefunItems").invoke(registry);
            java.util.List<Entry> out = new java.util.ArrayList<>(items.size());
            for (Object sf : items) {
                Class<?> c = sf.getClass();
                String id = (String) c.getMethod("getId").invoke(sf);
                Object stack = c.getMethod("getItem").invoke(sf);
                Material m = stack instanceof ItemStack is && !is.isEmpty() ? is.getType() : Material.AIR;
                String addon = "?";
                try {
                    Object a = c.getMethod("getAddon").invoke(sf);
                    Object jp = a.getClass().getMethod("getJavaPlugin").invoke(a);
                    addon = ((Plugin) jp).getName();
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // 舊版沒有 getAddon 時顯示 ?
                }
                boolean disabled = false;
                try {
                    disabled = (Boolean) c.getMethod("isDisabled").invoke(sf);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // 沒有這個方法時當作啟用
                }
                boolean placeable = m.isBlock() && m != Material.AIR && !notPlaceable.isInstance(sf);
                out.add(new Entry(id, addon, m, placeable, disabled));
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** 黏液科技重新載入或關閉時重新取得方法。 */
    public void reset() {
        resolved = false;
        colorCycling.clear();
        getById = null;
        getItem = null;
        menusResolved = false;
        storageResolved = false;
        checkId = null;
        rawStorage = null;
        menusField = null;
        toInventory = null;
        blockMenuResolved = false;
        getInventory = null;
        markDirty = null;
    }
}
