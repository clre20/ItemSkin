package clre20.itemSkin.skin;

import clre20.itemSkin.pack.PackBuilder;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import net.kyori.adventure.key.Key;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.EnumSet;
import java.util.Set;

/**
 * 物品上的外觀讀寫。
 * <ul>
 *   <li>外觀：item_model 組件，命名空間 itemskin（例如 itemskin:2d/dragon_sword）</li>
 *   <li>隱藏標籤：PDC itemskin:skin = 外觀 id（看不到，Item-lock 比對時會忽略）</li>
 *   <li>規則標記：PDC itemskin:rule = 規則名稱:版本（外觀由規則自動套用，Item-lock 比對時會忽略）</li>
 *   <li>複本標記：PDC itemskin:view（規則外觀只套在送給用戶端的複本上，伺服器上的物品維持原樣）</li>
 *   <li>盔甲穿戴外觀：equippable 組件的 asset_id 指向 itemskin:&lt;名稱&gt;（外觀有 skins/armor/&lt;名稱&gt;.png 時）</li>
 * </ul>
 * 只在主執行緒使用。
 */
public final class SkinItems {

    private final NamespacedKey tagKey;
    private final NamespacedKey ruleKey;
    private final NamespacedKey viewKey;
    private final Plugin plugin;
    private final Set<Material> tools;

    public SkinItems(Plugin plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "skin");
        this.ruleKey = new NamespacedKey(plugin, "rule");
        this.viewKey = new NamespacedKey(plugin, "view");
        Set<Material> t = EnumSet.noneOf(Material.class);
        for (Material m : Material.values()) {
            if (m.isLegacy() || !m.isItem()) {
                continue;
            }
            String n = m.name();
            if (n.endsWith("_SWORD") || n.endsWith("_AXE") || n.endsWith("_PICKAXE") || n.endsWith("_SHOVEL")
                    || n.endsWith("_HOE") || n.endsWith("_SPEAR")) {
                t.add(m);
            }
        }
        for (String n : new String[]{"TRIDENT", "MACE", "STICK", "BLAZE_ROD", "BREEZE_ROD", "DEBUG_STICK"}) {
            Material m = Material.getMaterial(n);
            if (m != null) {
                t.add(m);
            }
        }
        this.tools = t;
    }

    /** 套用外觀；tag 為 false 時順便移除舊的標籤。 */
    public void apply(ItemStack item, Skin skin, boolean tag, boolean handheldForTools) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        boolean handheld = handheldForTools && tools.contains(item.getType());
        if (plugin instanceof clre20.itemSkin.ItemSkin is && is.bedrockItems() != null) {
            is.bedrockItems().note(item.getType());
        }
        meta.setItemModel(new NamespacedKey(plugin, skin.modelPath(handheld)));
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (tag) {
            pdc.set(tagKey, PersistentDataType.STRING, skin.id());
        } else {
            pdc.remove(tagKey);
        }
        item.setItemMeta(meta);
        syncArmor(item);
    }

    /** 移除 ItemSkin 的外觀與標籤；沒有可移除的東西時回傳 false。其他插件設定的 item_model 不會動。 */
    public boolean remove(ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        boolean changed = false;
        if (isOurs(meta)) {
            meta.setItemModel(null);
            changed = true;
        }
        if (meta.getPersistentDataContainer().has(tagKey)) {
            meta.getPersistentDataContainer().remove(tagKey);
            changed = true;
        }
        if (meta.getPersistentDataContainer().has(ruleKey)) {
            meta.getPersistentDataContainer().remove(ruleKey);
            changed = true;
        }
        if (changed) {
            item.setItemMeta(meta);
        }
        return syncArmor(item) || changed;
    }

    /** 物品上的外觀 id（2d/xxx、3d/xxx）；沒有時回傳 null。優先看 item_model，其次看標籤。 */
    public String skinId(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        if (isOurs(meta)) {
            String key = meta.getItemModel().getKey();
            if (key.startsWith("2d_handheld/")) {
                return "2d/" + key.substring("2d_handheld/".length());
            }
            return key;
        }
        return meta.getPersistentDataContainer().get(tagKey, PersistentDataType.STRING);
    }

    public boolean hasTag(ItemMeta meta) {
        return meta != null && meta.getPersistentDataContainer().has(tagKey);
    }

    /** 物品的 item_model 是 ItemSkin 設定的。 */
    public boolean isOurs(ItemMeta meta) {
        return meta != null && meta.hasItemModel()
                && PackBuilder.NAMESPACE.equals(meta.getItemModel().getNamespace());
    }

    /** 物品的 item_model 是其他插件或材質包設定的。 */
    public boolean hasForeignModel(ItemMeta meta) {
        return meta != null && meta.hasItemModel()
                && !PackBuilder.NAMESPACE.equals(meta.getItemModel().getNamespace());
    }

    public boolean isTool(Material material) {
        return tools.contains(material);
    }

    /** 外觀要設定的 item_model 鍵。 */
    public NamespacedKey modelKey(Skin skin, Material material, boolean handheldForTools) {
        return new NamespacedKey(plugin, skin.modelPath(handheldForTools && tools.contains(material)));
    }

    /** 物品上的規則標記（規則名稱:版本）；沒有時回傳 null。 */
    public String ruleMarker(ItemMeta meta) {
        return meta == null ? null : meta.getPersistentDataContainer().get(ruleKey, PersistentDataType.STRING);
    }

    /** 由規則套用外觀：設定 item_model、規則標記，標籤依 tag 加上或移除。呼叫端負責 setItemMeta。 */
    public void applyRule(ItemMeta meta, NamespacedKey model, String skinId, String marker, boolean tag) {
        meta.setItemModel(model);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(ruleKey, PersistentDataType.STRING, marker);
        if (tag) {
            pdc.set(tagKey, PersistentDataType.STRING, skinId);
        } else {
            pdc.remove(tagKey);
        }
    }

    /** 移除規則套上的外觀（只動 itemskin 的 item_model）、規則標記與標籤。呼叫端負責 setItemMeta。 */
    public void stripRule(ItemMeta meta) {
        if (isOurs(meta)) {
            meta.setItemModel(null);
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.remove(ruleKey);
        pdc.remove(tagKey);
    }

    /**
     * 去掉 ItemSkin 的痕跡（itemskin 的 item_model、所有 itemskin: PDC）、耐久、修復成本與數量，
     * 用於規則的範本比對（與 Item-lock 的比對方式一致）。回傳新的物品，不改動原物品。
     */
    public ItemStack normalize(ItemStack item) {
        ItemStack copy = item.clone();
        copy.setAmount(1);
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        if (isOurs(meta)) {
            meta.setItemModel(null);
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (!pdc.isEmpty()) {
            for (NamespacedKey key : new java.util.ArrayList<>(pdc.getKeys())) {
                if (PackBuilder.NAMESPACE.equals(key.getNamespace())) {
                    pdc.remove(key);
                }
            }
        }
        if (meta instanceof org.bukkit.inventory.meta.Damageable d && d.hasDamage()) {
            d.setDamage(0);
        }
        if (meta instanceof org.bukkit.inventory.meta.Repairable r && r.hasRepairCost()) {
            r.setRepairCost(0);
        }
        copy.setItemMeta(meta);
        // 範本比對：穿戴外觀也還原成原版
        Equippable eq = copy.getData(DataComponentTypes.EQUIPPABLE);
        if (eq != null && eq.assetId() != null && PackBuilder.NAMESPACE.equals(eq.assetId().namespace())) {
            copy.resetData(DataComponentTypes.EQUIPPABLE);
        }
        return copy;
    }

    private static final Set<EquipmentSlot> ARMOR_SLOTS = EnumSet.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET);

    /**
     * 盔甲穿戴外觀跟著物品外觀：物品目前的外觀有 skins/armor/&lt;名稱&gt;.png 時，把 equippable 的 asset_id 指過去；
     * 沒有穿戴外觀或外觀拿掉時還原成原版。要在 setItemMeta 之後呼叫。
     *
     * @return 物品有改變
     */
    public boolean syncArmor(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        Equippable eq = item.getData(DataComponentTypes.EQUIPPABLE);
        if (eq == null || !ARMOR_SLOTS.contains(eq.slot())) {
            return false;
        }
        Key want = null;
        ItemMeta meta = item.getItemMeta();
        if (isOurs(meta) && plugin instanceof clre20.itemSkin.ItemSkin is && is.packs() != null) {
            Skin skin = is.packs().library().get(skinId(meta));
            if (skin != null && is.packs().library().hasArmor(skin.name())) {
                want = Key.key(PackBuilder.NAMESPACE, skin.name());
            }
        }
        Key current = eq.assetId();
        if (want != null) {
            if (want.equals(current)) {
                return false;
            }
            item.setData(DataComponentTypes.EQUIPPABLE, eq.toBuilder().assetId(want).build());
            return true;
        }
        if (current != null && PackBuilder.NAMESPACE.equals(current.namespace())) {
            item.resetData(DataComponentTypes.EQUIPPABLE);
            return true;
        }
        return false;
    }

    /** 物品上有規則標記（不讀 ItemMeta，給大量掃描用）。 */
    public boolean hasRuleMarker(ItemStack item) {
        return item != null && !item.isEmpty() && item.getPersistentDataContainer().has(ruleKey);
    }

    /** 標記成「只給用戶端看的複本」：用戶端（創造模式）送回來時用這個認出來還原。 */
    public void markView(ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().set(viewKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
    }

    /**
     * 還原用戶端送回來的複本（創造模式拿取、放下）：拿掉規則外觀、規則標記、標籤與複本標記，穿戴外觀跟著還原。
     *
     * @return 物品是 ItemSkin 給用戶端的複本（已還原）
     */
    public boolean unview(ItemStack item) {
        if (item == null || item.isEmpty() || !item.getPersistentDataContainer().has(viewKey)) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        stripRule(meta);
        meta.getPersistentDataContainer().remove(viewKey);
        item.setItemMeta(meta);
        syncArmor(item);
        return true;
    }

    /** 給介面預覽用：設定 item_model（不加標籤）。 */
    public void preview(ItemMeta meta, Skin skin) {
        meta.setItemModel(new NamespacedKey(plugin, skin.modelPath(false)));
    }
}
