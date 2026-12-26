package clre20.itemSkin.pack;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Geyser 自訂物品對應檔（custom item API v2，format_version 2）。
 * <p>
 * Geyser 的對應以「Java 原版物品 + item_model」為單位，所以每個外觀要為每個可能套上的原版物品各寫一筆，
 * 每筆有自己的基岩版物品 id。Geyser 只在啟動時讀這個檔案，改了要重開伺服器才生效。
 * 格式：https://geysermc.org/wiki/geyser/custom-items/
 */
public final class BedrockMappings {

    private BedrockMappings() {
    }

    /** 基岩版物品 id：itemskin:&lt;外觀&gt;__&lt;原版物品&gt;（attachable 的 identifier 也用這個）。 */
    public static String identifier(String key, String item) {
        return PackBuilder.NAMESPACE + ":" + key + "__" + item;
    }

    /**
     * 可以疊加又可以戴在頭上的原版物品。基岩版不支援「可堆疊的可穿戴物品」：Geyser 會照原版加上 wearable，
     * 結果拿在手上時不用 attachable（3D 模型），只畫平面圖示。對應時拿掉 equippable 就正常；
     * 代價是基岩版玩家不能把這些物品直接戴到頭上（黏液科技的頭顱方塊本來就不是拿來戴的）。
     */
    static final Set<String> STACKABLE_WEARABLES = Set.of("player_head", "zombie_head", "creeper_head",
            "skeleton_skull", "wither_skeleton_skull", "dragon_head", "piglin_head", "carved_pumpkin");

    /** 結果；total 是寫入的定義數，truncated 代表超過上限、後面的沒有寫入。 */
    public record Result(byte[] json, int total, boolean truncated) {
    }

    /**
     * @param items            原版物品 id（小寫，不含 minecraft:）
     * @param tools            會用「手持工具」拿法的物品（2D 外觀在這些物品上用 2d_handheld 模型）
     * @param handheldForTools config 的 skins.handheld-for-tools
     */
    public static Result build(List<BedrockPack.Skin> skins, List<String> items,
                               java.util.function.Function<String, List<String>> itemsFor, Set<String> tools,
                               boolean handheldForTools, int max) {
        // 外觀 → 要對應的物品（先算好，內層迴圈只查 Set）
        java.util.Map<String, Set<String>> allowed = new java.util.HashMap<>();
        for (BedrockPack.Skin s : skins) {
            allowed.put(s.id(), new java.util.HashSet<>(itemsFor.apply(s.id())));
        }
        JsonObject itemsJson = new JsonObject();
        int total = 0;
        boolean truncated = false;
        outer:
        for (String item : items) {
            JsonArray defs = new JsonArray();
            boolean handheld = handheldForTools && tools.contains(item);
            for (BedrockPack.Skin s : skins) {
                if (!allowed.get(s.id()).contains(item)) {
                    continue;
                }
                if (total >= max) {
                    truncated = true;
                    if (!defs.isEmpty()) {
                        itemsJson.add("minecraft:" + item, defs);
                    }
                    break outer;
                }
                String name = s.id().substring(3);
                String model = s.threeD() ? "3d/" + name : (handheld ? "2d_handheld/" + name : "2d/" + name);
                JsonObject d = new JsonObject();
                d.addProperty("type", "definition");
                d.addProperty("model", PackBuilder.NAMESPACE + ":" + model);
                d.addProperty("bedrock_identifier", identifier(s.key(), item));
                d.addProperty("display_name", name);
                JsonObject opt = new JsonObject();
                opt.addProperty("icon", s.icon());
                if (handheld && !s.threeD()) {
                    opt.addProperty("display_handheld", true);
                }
                d.add("bedrock_options", opt);
                if (STACKABLE_WEARABLES.contains(item)) {
                    JsonObject comp = new JsonObject();
                    comp.add("!minecraft:equippable", new JsonObject());
                    d.add("components", comp);
                }
                if (item.equals("goat_horn")) {
                    // 基岩版的冷卻是看物品的冷卻類別：自訂物品沒有類別就不會顯示山羊角的冷卻。
                    // 給它自己的類別 itemskin:goat_horn，伺服器在山羊角冷卻時同步送這個類別（HornCooldownSync）
                    JsonObject comp = new JsonObject();
                    JsonObject cd = new JsonObject();
                    cd.addProperty("seconds", 7.0);
                    cd.addProperty("cooldown_group", "itemskin:goat_horn");
                    comp.add("minecraft:use_cooldown", cd);
                    d.add("components", comp);
                }
                defs.add(d);
                total++;
            }
            if (!defs.isEmpty()) {
                itemsJson.add("minecraft:" + item, defs);
            }
        }
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        root.add("items", itemsJson);
        byte[] json = new GsonBuilder().setPrettyPrinting().create().toJson(root).getBytes(StandardCharsets.UTF_8);
        return new Result(json, total, truncated);
    }
}
