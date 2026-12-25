package clre20.itemSkin.rule;

import java.util.Locale;

/** 規則的比對方式。 */
public enum RuleMode {
    /** 與範本物品相同（不比耐久、修復成本、數量與 ItemSkin 的外觀標記）。 */
    TEMPLATE("template"),
    /** MythicMobs 物品 ID 相同。 */
    MYTHIC("mythic"),
    /** 黏液科技物品 ID 相同（物品 PDC 的 slimefun:slimefun_item）。 */
    SLIMEFUN("slimefun");

    private final String id;

    RuleMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static RuleMode of(String s) {
        if (s == null) {
            return null;
        }
        String lower = s.trim().toLowerCase(Locale.ROOT);
        for (RuleMode m : values()) {
            if (m.id.equals(lower)) {
                return m;
            }
        }
        return null;
    }
}
