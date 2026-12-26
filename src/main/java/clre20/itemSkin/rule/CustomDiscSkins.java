package clre20.itemSkin.rule;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.EnumSet;
import java.util.Set;

/**
 * CustomDisc 整合：CustomDisc 的唱片／號角可以在設定裡指定一個 ItemSkin 外觀（外觀檔名以 cd. 開頭），
 * CustomDisc 把外觀 id 寫在物品的 customdisc:skin 上，ItemSkin 看到就套用。
 */
public final class CustomDiscSkins {

    /** 物品上的外觀 id（例如 2d/cd.aurora_song），由 CustomDisc 寫入。 */
    static final NamespacedKey SKIN_KEY = new NamespacedKey("customdisc", "skin");
    /** 規則標記：CustomDisc 套上的外觀。 */
    static final String MARKER_PREFIX = "customdisc:";
    /** 外觀檔名前綴：只有這些外觀會出現在 CustomDisc 的選單，基岩版也只對應唱片與號角。 */
    public static final String SKIN_PREFIX = "cd.";
    public static final Set<Material> MATERIALS = materials();

    private CustomDiscSkins() {
    }

    private static Set<Material> materials() {
        Set<Material> set = EnumSet.of(Material.GOAT_HORN);
        for (Material m : Material.values()) {
            if (m.name().startsWith("MUSIC_DISC_") && m.isItem() && !m.isLegacy()) {
                set.add(m);
            }
        }
        return set;
    }

    public static boolean available() {
        return Bukkit.getPluginManager().getPlugin("CustomDisc") != null;
    }

    static String skinOf(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        String id = meta.getPersistentDataContainer().get(SKIN_KEY, PersistentDataType.STRING);
        return id == null || id.isBlank() ? null : id;
    }
}
