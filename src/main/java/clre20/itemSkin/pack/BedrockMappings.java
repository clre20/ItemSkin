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
