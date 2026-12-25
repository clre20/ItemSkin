package clre20.itemSkin.rule;

import java.util.regex.Pattern;

/**
 * 一條自動套用規則（只存資料，不持有 Bukkit 物件）。
 *
 * @param name      規則名稱（全域唯一，也是物品上規則標記的前半段）
 * @param folder    分類資料夾（以 / 分隔，空字串為根目錄）
 * @param mode      比對方式
 * @param skinId    要套用的外觀 id（2d/xxx、3d/xxx）
 * @param material  物品材質名稱（快速過濾用）
 * @param template  範本物品（ItemStack#serializeAsBytes，已去掉耐久等差異）；MYTHIC 模式為 null
 * @param externalId 外部 ID：MYTHIC 模式是 MythicMobs 物品 ID、SLIMEFUN 模式是黏液科技物品 ID；TEMPLATE 模式為 null
 * @param removedAt 刪除時間（毫秒）；0 代表規則有效。刪除後保留一段時間，讓已套用的物品被碰到時移除外觀
 */
public record Rule(String name, String folder, RuleMode mode, String skinId, String material,
                   byte[] template, String externalId, long removedAt) {

    /** 名稱與分類每一層只能用小寫英文、數字、底線、減號、點。 */
    public static final Pattern NAME = Pattern.compile("[a-z0-9_.-]{1,64}");
    public static final int MAX_FOLDER_DEPTH = 8;

    public boolean removed() {
        return removedAt > 0;
    }

    public Rule withSkin(String newSkin) {
        return new Rule(name, folder, mode, newSkin, material, template, externalId, 0L);
    }

    public Rule asRemoved(long at) {
        return new Rule(name, folder, mode, skinId, material, template, externalId, at);
    }

    /** 分類資料夾是否合法（空字串可以）。 */
    public static boolean validFolder(String folder) {
        if (folder == null) {
            return false;
        }
        if (folder.isEmpty()) {
            return true;
        }
        String[] parts = folder.split("/", -1);
        if (parts.length > MAX_FOLDER_DEPTH) {
            return false;
        }
        for (String p : parts) {
            if (!NAME.matcher(p).matches() || p.equals(".") || p.equals("..")) {
                return false;
            }
        }
        return true;
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches() && !name.equals(".") && !name.equals("..");
    }
}
