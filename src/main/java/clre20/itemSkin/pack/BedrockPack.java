package clre20.itemSkin.pack;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 基岩版材質包（背景執行緒，不碰 Bukkit 物件）。
 * <ul>
 *   <li>2D：同一張 png 當物品圖示（動畫貼圖取第一格）。</li>
 *   <li>3D：背包圖示用資料夾裡的 icon.png；沒有時用模型的 particle 貼圖或第一張貼圖。</li>
 *   <li>3D 模型的 elements 轉成基岩 geometry，並為每個「外觀 × 原版物品」產生 attachable，手持時顯示立體。</li>
 * </ul>
 * Geyser 對應檔（custom_mappings）由 {@link BedrockMappings} 依同一份 {@link Skin} 清單產生，attachable 的
 * identifier 必須和對應檔的 bedrock_identifier 相同。
 */
public final class BedrockPack {

    private static final Gson GSON = new Gson();
    private static final long ZIP_TIME = 1_000_000_000_000L;

    /** 2D 外觀的原始資料。 */
    public record Source2d(String name, byte[] png, boolean animated) {
    }

    /** 3D 外觀的原始資料；textures 的鍵是貼圖檔名（不含 .png）。 */
    public record Source3d(String name, JsonObject model, Map<String, byte[]> textures, Map<String, Boolean> animated) {
    }

    /**
     * 一個外觀在基岩版的資料。
     *
     * @param id       外觀 id（2d/xxx、3d/xxx）
     * @param key      基岩版用的名稱（只有小寫英數與底線）
     * @param icon     item_texture.json 的圖示名稱
     * @param geometry 有沒有產生 3D 模型（attachable）
     */
    public record Skin(String id, boolean threeD, String key, String icon, boolean geometry) {
    }

    /** 給後台看的提示：key 是 messages.yml console.* 的鍵。 */
    public record Note(String skin, String key, Object[] vars) {
    }

    public record Result(byte[] mcpack, List<Skin> skins, List<Note> notes) {
    }

    private final boolean generate3d;
    private final java.util.function.Function<String, List<String>> itemsFor;
    private final TreeMap<String, byte[]> files = new TreeMap<>();
    private final JsonObject textureData = new JsonObject();
    private final List<Skin> skins = new ArrayList<>();
    private final List<Note> notes = new ArrayList<>();
    private final Map<String, String> usedKeys = new LinkedHashMap<>();

    private BedrockPack(boolean generate3d, java.util.function.Function<String, List<String>> itemsFor) {
        this.generate3d = generate3d;
        this.itemsFor = itemsFor;
    }

    /**
     * @param itemsFor 外觀 id → 要產生 attachable 的原版物品 id（小寫，不含 minecraft:），和對應檔使用同一份
     */
    public static Result build(List<Source2d> twoD, List<Source3d> threeD, Map<String, byte[]> armor, boolean generate3d,
                               java.util.function.Function<String, List<String>> itemsFor,
                               String description) throws IOException {
        BedrockPack b = new BedrockPack(generate3d, itemsFor);
        for (Source2d s : twoD) {
            b.add2d(s);
        }
        for (Source3d s : threeD) {
            b.add3d(s);
        }
        b.addArmor(armor);
        return new Result(b.zip(description), List.copyOf(b.skins), List.copyOf(b.notes));
    }

    // ───────── 2D ─────────

    private void add2d(Source2d s) {
        String id = "2d/" + s.name();
        byte[] png = s.animated() ? firstFrame(s.png()) : s.png();
        if (png == null) {
            notes.add(new Note(id, "bedrock-bad-image", new Object[0]));
            return;
        }
        String key = key(id);
        String path = "textures/itemskin/" + key;
        files.put(path + ".png", png);
        String icon = "itemskin." + key;
        textureEntry(icon, path);
        skins.add(new Skin(id, false, key, icon, false));
    }

    // ───────── 盔甲穿戴外觀 ─────────

    /**
     * 2D 外觀有同名的盔甲穿戴貼圖時，替套用到的原版盔甲各寫一個 attachable：穿在身上用原版盔甲的人形模型畫這張貼圖。
     * 盔甲在基岩版是可穿戴物品，拿在手上只畫平面圖示，不會用到這個 attachable。
     */
    private void addArmor(Map<String, byte[]> armor) {
        if (armor.isEmpty()) {
            return;
        }
        for (Skin skin : List.copyOf(skins)) {
            if (skin.threeD()) {
                continue;
            }
            byte[] png = armor.get(skin.id().substring(3));
            if (png == null) {
                continue;
            }
            String texPath = "textures/itemskin/" + skin.key() + "_armor";
            boolean used = false;
            for (String item : itemsFor.apply(skin.id())) {
                String[] part = armorPart(item);
                if (part == null) {
                    continue;
                }
                String file = item.length() > 20 ? item.substring(0, 13) + "_" + hash(item).substring(0, 6) : item;
                files.put("attachables/itemskin/" + skin.key() + "/" + file + ".json",
                        json(armorAttachable(BedrockMappings.identifier(skin.key(), item), texPath, part[0], part[1])));
                used = true;
            }
            if (used) {
                files.put(texPath + ".png", png);
            }
        }
    }

    /** 原版盔甲 → {人形盔甲模型, 要隱藏的原版盔甲層變數}；不是盔甲時回傳 null。 */
    private static String[] armorPart(String item) {
        if (item.endsWith("_helmet")) {
            return new String[]{"geometry.humanoid.armor.helmet", "variable.helmet_layer_visible = 0.0;"};
        }
        if (item.endsWith("_chestplate")) {
            return new String[]{"geometry.humanoid.armor.chestplate", "variable.chest_layer_visible = 0.0;"};
        }
        if (item.endsWith("_leggings")) {
            return new String[]{"geometry.humanoid.armor.leggings", "variable.leg_layer_visible = 0.0;"};
        }
        if (item.endsWith("_boots")) {
            return new String[]{"geometry.humanoid.armor.boots", "variable.boot_layer_visible = 0.0;"};
        }
        return null;
    }

    private static JsonObject armorAttachable(String identifier, String texPath, String geo, String hideLayer) {
        JsonObject materials = new JsonObject();
        materials.addProperty("default", "armor");
        materials.addProperty("enchanted", "armor_enchanted");
        JsonObject textures = new JsonObject();
        textures.addProperty("default", texPath);
        textures.addProperty("enchanted", "textures/misc/enchanted_actor_glint");
        JsonObject geometry = new JsonObject();
        geometry.addProperty("default", geo);
        JsonObject scripts = new JsonObject();
        scripts.addProperty("parent_setup", hideLayer);
        JsonArray rc = new JsonArray();
        rc.add("controller.render.armor");
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", identifier);
        desc.add("materials", materials);
        desc.add("textures", textures);
        desc.add("geometry", geometry);
        desc.add("scripts", scripts);
        desc.add("render_controllers", rc);
        JsonObject a = new JsonObject();
        a.add("description", desc);
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        root.add("minecraft:attachable", a);
        return root;
    }

    // ───────── 3D ─────────

    private void add3d(Source3d s) {
        String id = "3d/" + s.name();
        String key = key(id);
        JsonObject textures = s.model().has("textures") && s.model().get("textures").isJsonObject()
                ? s.model().getAsJsonObject("textures") : new JsonObject();

        // 圖示：icon.png → particle → 第一張貼圖
        String iconName = null;
        if (s.textures().containsKey("icon")) {
            iconName = "icon";
        } else {
            String particle = localTexture(resolve(textures, "particle"), s.name());
            if (particle != null && s.textures().containsKey(particle)) {
                iconName = particle;
            } else if (!s.textures().isEmpty()) {
                iconName = s.textures().keySet().iterator().next();
            }
            notes.add(new Note(id, iconName == null ? "bedrock-no-icon" : "bedrock-icon-fallback",
                    new Object[]{"texture", iconName == null ? "-" : iconName + ".png"}));
        }
        if (iconName == null) {
            return;
        }
        byte[] icon = Boolean.TRUE.equals(s.animated().get(iconName)) ? firstFrame(s.textures().get(iconName))
                : s.textures().get(iconName);
        if (icon == null) {
            notes.add(new Note(id, "bedrock-bad-image", new Object[0]));
            return;
        }
        String iconPath = "textures/itemskin/" + key + "_icon";
        files.put(iconPath + ".png", icon);
        String iconKey = "itemskin." + key;
        textureEntry(iconKey, iconPath);

        boolean geometry = false;
        if (generate3d) {
            String reason = geometry(s, key, textures);
            if (reason == null) {
                geometry = true;
            } else {
                notes.add(new Note(id, "bedrock-3d-fallback", new Object[]{"reason", reason}));
            }
        }
        skins.add(new Skin(id, true, key, iconKey, geometry));
    }

    /** 產生 geometry、animation 與 attachable；不能轉換時回傳原因（不寫入任何檔案）。 */
    private String geometry(Source3d s, String key, JsonObject textures) {
        JsonObject model = s.model();
        if (!model.has("elements") || !model.get("elements").isJsonArray() || model.getAsJsonArray("elements").isEmpty()) {
            return "no elements (uses a parent model)";
        }
        JsonArray elements = model.getAsJsonArray("elements");
        if (elements.size() > 1024) {
            return "too many elements";
        }

        // 找出用到的貼圖，橫向拼成一張
        List<String> used = new ArrayList<>();
        for (JsonElement el : elements) {
            JsonObject e = obj(el);
            JsonObject faces = e == null ? null : obj(e.get("faces"));
            if (faces == null) {
                continue;
            }
            for (String f : faces.keySet()) {
                JsonObject face = obj(faces.get(f));
                if (face == null || !face.has("texture")) {
                    continue;
                }
                String tex = localTexture(resolve(textures, str(face.get("texture"))), s.name());
                if (tex == null || !s.textures().containsKey(tex)) {
                    return "face texture " + str(face.get("texture")) + " is not in the skin folder";
                }
                if (!used.contains(tex)) {
                    used.add(tex);
                }
            }
        }
        if (used.isEmpty()) {
            return "no textured faces";
        }
        Map<String, int[]> layout = new LinkedHashMap<>(); // 貼圖 → {x, 寬, 高}
        List<BufferedImage> images = new ArrayList<>();
        int width = 0;
        int height = 0;
        for (String t : used) {
            BufferedImage img = read(s.textures().get(t));
            if (img == null) {
                return "cannot read " + t + ".png";
            }
            if (Boolean.TRUE.equals(s.animated().get(t)) && img.getHeight() > img.getWidth()) {
                img = img.getSubimage(0, 0, img.getWidth(), img.getWidth());
            }
            layout.put(t, new int[]{width, img.getWidth(), img.getHeight()});
            images.add(img);
            width += img.getWidth();
            height = Math.max(height, img.getHeight());
        }
        if (width > 4096 || height > 4096) {
            return "textures too large to combine";
        }
        BufferedImage atlas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int x = 0;
        for (BufferedImage img : images) {
            atlas.getGraphics().drawImage(img, x, 0, null);
            x += img.getWidth();
        }
        byte[] atlasPng = write(atlas);
        if (atlasPng == null) {
            return "cannot write texture";
        }

        JsonArray cubes = new JsonArray();
        double minY = 16;
        double[] lo = {16, 16, 16};
        double[] hi = {0, 0, 0};
        for (JsonElement el : elements) {
            JsonObject e = obj(el);
            if (e == null) {
                continue;
            }
            double[] from = vec(e.get("from"));
            double[] to = vec(e.get("to"));
            if (from != null) {
                minY = Math.min(minY, from[1]);
            }
            if (from == null || to == null) {
                return "element without from/to";
            }
            for (int i = 0; i < 3; i++) {
                lo[i] = Math.min(lo[i], from[i]);
                hi[i] = Math.max(hi[i], to[i]);
            }
            JsonObject cube = new JsonObject();
            cube.add("origin", arr(-to[0] + 8, from[1], from[2] - 8));
            cube.add("size", arr(to[0] - from[0], to[1] - from[1], to[2] - from[2]));
            JsonObject rot = obj(e.get("rotation"));
            if (rot != null) {
                double[] origin = vec(rot.get("origin"));
                double angle = rot.has("angle") ? rot.get("angle").getAsDouble() : 0;
                String axis = str(rot.get("axis"));
                if (origin != null && angle != 0 && axis != null) {
                    cube.add("pivot", arr(-origin[0] + 8, origin[1], origin[2] - 8));
                    switch (axis) {
                        case "x" -> cube.add("rotation", arr(-angle, 0, 0));
                        case "y" -> cube.add("rotation", arr(0, -angle, 0));
                        case "z" -> cube.add("rotation", arr(0, 0, angle));
                        default -> {
                            return "unsupported rotation axis " + axis;
                        }
                    }
                }
            }
            JsonObject uv = new JsonObject();
            JsonObject faces = obj(e.get("faces"));
            if (faces != null) {
                for (String f : faces.keySet()) {
                    JsonObject face = obj(faces.get(f));
                    if (face == null || !face.has("texture")) {
                        continue;
                    }
                    String tex = localTexture(resolve(textures, str(face.get("texture"))), s.name());
                    int[] l = layout.get(tex);
                    double[] fuv = uv4(face.get("uv"), f, from, to);
                    double sx = l[1] / 16.0;
                    double sy = l[2] / 16.0;
                    double u1 = l[0] + fuv[0] * sx;
                    double v1 = fuv[1] * sy;
                    double u2 = l[0] + fuv[2] * sx;
                    double v2 = fuv[3] * sy;
                    JsonObject bf = new JsonObject();
                    if (f.equals("up") || f.equals("down")) {
                        // 基岩版上下兩面的 UV 方向和 Java 相反
                        bf.add("uv", arr(u2, v2));
                        bf.add("uv_size", arr(u1 - u2, v1 - v2));
                    } else {
                        bf.add("uv", arr(u1, v1));
                        bf.add("uv_size", arr(u2 - u1, v2 - v1));
                    }
                    uv.add(f, bf);
                }
            }
            cube.add("uv", uv);
            cubes.add(cube);
        }

        String geo = "geometry.itemskin." + key;
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geo);
        desc.addProperty("texture_width", width);
        desc.addProperty("texture_height", height);
        desc.addProperty("visible_bounds_width", 4);
        desc.addProperty("visible_bounds_height", 4.5);
        desc.add("visible_bounds_offset", arr(0, 0.75, 0));
        JsonArray bones = new JsonArray();
        bones.add(bone("itemskin", null, true, null));
        bones.add(bone("itemskin_x", "itemskin", false, null));
        bones.add(bone("itemskin_y", "itemskin_x", false, null));
        bones.add(bone("itemskin_z", "itemskin_y", false, cubes));
        JsonObject g = new JsonObject();
        g.add("description", desc);
        g.add("bones", bones);
        JsonArray geos = new JsonArray();
        geos.add(g);
        JsonObject geoFile = new JsonObject();
        geoFile.addProperty("format_version", "1.16.0");
        geoFile.add("minecraft:geometry", geos);

        JsonObject display = obj(model.get("display"));
        JsonObject anims = new JsonObject();
        anims.add("animation.itemskin." + key + ".thirdperson", pose(display, "thirdperson_righthand",
                new double[]{90, 0, 0}, new double[]{0, 13, -3}, 1.0,
                new double[]{75, 45, 0}, new double[]{0, 2.5, 0}, 0.375));
        // 第一人稱：和 Java 版對照調過（看得到頂面、斜 45°、大小相近）；原本 {90, 60, -40}、1.5 比 Java 大又正對畫面
        anims.add("animation.itemskin." + key + ".firstperson", pose(display, "firstperson_righthand",
                new double[]{70, 50, -40}, new double[]{4, 10, 4}, 1.35,
                new double[]{0, 45, 0}, new double[]{0, 0, 0}, 0.4));
        boolean headSized = hi[0] - lo[0] <= 8.01 && hi[1] - lo[1] <= 8.01 && hi[2] - lo[2] <= 8.01;
        anims.add("animation.itemskin." + key + ".head", headPose(minY, headSized));
        JsonObject animFile = new JsonObject();
        animFile.addProperty("format_version", "1.8.0");
        animFile.add("animations", anims);

        String texPath = "textures/itemskin/" + key + "_model";
        files.put(texPath + ".png", atlasPng);
        files.put("models/entity/itemskin/" + key + ".geo.json", json(geoFile));
        files.put("animations/itemskin/" + key + ".animation.json", json(animFile));
        for (String item : itemsFor.apply("3d/" + s.name())) {
            // 檔名只用來區分，物品名稱太長時縮短，讓路徑維持在 80 字元內
            String file = item.length() > 20 ? item.substring(0, 13) + "_" + hash(item).substring(0, 6) : item;
            files.put("attachables/itemskin/" + key + "/" + file + ".json",
                    json(attachable(BedrockMappings.identifier(key, item), key, geo, texPath)));
        }
        return null;
    }

    private static JsonObject bone(String name, String parent, boolean binding, JsonArray cubes) {
        JsonObject b = new JsonObject();
        b.addProperty("name", name);
        if (parent != null) {
            b.addProperty("parent", parent);
        }
        if (binding) {
            b.addProperty("binding", "q.item_slot_to_bone_name(c.item_slot)");
        }
        b.add("pivot", arr(0, 8, 0));
        if (cubes != null) {
            b.add("cubes", cubes);
        }
        return b;
    }

    /**
     * 手持姿勢：底層骨頭放基岩版手上的基本位置，x／y／z 三層骨頭套用 Java 模型 display 的旋轉、位移與縮放。
     * 模型沒有寫 display 時用 Java 方塊物品的預設值。
     */
    private static JsonObject pose(JsonObject display, String slot, double[] baseRot, double[] basePos, double baseScale,
                                   double[] defRot, double[] defPos, double defScale) {
        JsonObject d = display == null ? null : obj(display.get(slot));
        double[] r = d == null ? null : vec(d.get("rotation"));
        double[] t = d == null ? null : vec(d.get("translation"));
        double[] sc = d == null ? null : vec(d.get("scale"));
        if (r == null) r = defRot;
        if (t == null) t = defPos;
        if (sc == null) sc = new double[]{defScale, defScale, defScale};
        JsonObject bones = new JsonObject();
        JsonObject root = new JsonObject();
        root.add("rotation", arr(baseRot[0], baseRot[1], baseRot[2]));
        root.add("position", arr(basePos[0], basePos[1], basePos[2]));
        root.add("scale", arr(baseScale, baseScale, baseScale));
        bones.add("itemskin", root);
        JsonObject bx = new JsonObject();
        bx.add("rotation", arr(-r[0], 0, 0));
        bx.add("position", arr(-t[0], t[1], t[2]));
        bones.add("itemskin_x", bx);
        JsonObject by = new JsonObject();
        by.add("rotation", arr(0, -r[1], 0));
        bones.add("itemskin_y", by);
        JsonObject bz = new JsonObject();
        bz.add("rotation", arr(0, 0, r[2]));
        bz.add("scale", arr(sc[0], sc[1], sc[2]));
        bones.add("itemskin_z", bz);
        JsonObject a = new JsonObject();
        a.addProperty("loop", true);
        a.add("bones", bones);
        return a;
    }

    /**
     * 戴在頭上（ItemSkin 用隱形盔甲座顯示放好的方塊）：盔甲座站在方塊上面一格，模型往下移到方塊的位置，
     * 模型底部對齊方塊底部（頭顱大小的模型也是放在地上的樣子）。
     */
    private static JsonObject headPose(double minY, boolean headSized) {
        JsonObject bones = new JsonObject();
        JsonObject root = new JsonObject();
        root.add("rotation", arr(0, 0, 0));
        root.add("position", arr(0, HEAD_OFFSET - minY, 0));
        // 頭顱大小的模型放在頭顱方塊上：基岩版頭顱的外層（帽子層）每邊大 0.5 像素（9 像素寬），要放大到 1.14 倍才蓋得住
        double scale = headSized ? 1.14 : 1.03;
        root.add("scale", arr(scale, scale, scale));
        bones.add("itemskin", root);
        JsonObject a = new JsonObject();
        a.addProperty("loop", true);
        a.add("bones", bones);
        return a;
    }

    /** 盔甲座腳下到「下面那格方塊底部」的距離（像素，盔甲座站在方塊上面一格）。 */
    static final double HEAD_OFFSET = -15;

    private static JsonObject attachable(String identifier, String key, String geo, String texPath) {
        JsonObject materials = new JsonObject();
        materials.addProperty("default", "entity_alphatest");
        materials.addProperty("enchanted", "entity_alphatest_glint");
        JsonObject textures = new JsonObject();
        textures.addProperty("default", texPath);
        textures.addProperty("enchanted", "textures/misc/enchanted_item_glint");
        JsonObject geometry = new JsonObject();
        geometry.addProperty("default", geo);
        JsonArray pre = new JsonArray();
        pre.add("v.main_hand = c.item_slot == 'main_hand';");
        pre.add("v.off_hand = c.item_slot == 'off_hand';");
        pre.add("v.head = c.item_slot == 'head';");
        JsonArray animate = new JsonArray();
        JsonObject third = new JsonObject();
        third.addProperty("thirdperson", "!c.is_first_person && !v.head");
        JsonObject first = new JsonObject();
        first.addProperty("firstperson", "c.is_first_person && !v.head");
        JsonObject head = new JsonObject();
        head.addProperty("head", "v.head");
        animate.add(third);
        animate.add(first);
        animate.add(head);
        JsonObject scripts = new JsonObject();
        scripts.add("pre_animation", pre);
        scripts.add("animate", animate);
        JsonObject animations = new JsonObject();
        animations.addProperty("thirdperson", "animation.itemskin." + key + ".thirdperson");
        animations.addProperty("firstperson", "animation.itemskin." + key + ".firstperson");
        animations.addProperty("head", "animation.itemskin." + key + ".head");
        JsonArray rc = new JsonArray();
        rc.add("controller.render.item_default");
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", identifier);
        desc.add("materials", materials);
        desc.add("textures", textures);
        desc.add("geometry", geometry);
        desc.add("scripts", scripts);
        desc.add("animations", animations);
        desc.add("render_controllers", rc);
        JsonObject a = new JsonObject();
        a.add("description", desc);
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        root.add("minecraft:attachable", a);
        return root;
    }

    // ───────── 共用 ─────────

    /** 基岩版名稱：外觀 id 換成小寫英數與底線；換過字的加上雜湊避免重複（例如 my-sword 與 my_sword）。 */
    private static final int MAX_KEY = 24;

    private String key(String id) {
        // 前面加 s：基岩版的 id 與 geometry 名稱不要用數字開頭（2d/xxx → s2d_xxx）
        String k = ("s" + id).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (!k.equals(("s" + id).replace('/', '_')) || usedKeys.containsKey(k)) {
            k = k + "_" + hash(id).substring(0, 6);
        }
        // 基岩版的檔案路徑超過 80 字元可能讀不到（attachables/itemskin/<名稱>/<物品>.json），名稱太長時縮短
        if (k.length() > MAX_KEY) {
            k = k.substring(0, MAX_KEY - 7) + "_" + hash(id).substring(0, 6);
        }
        usedKeys.put(k, id);
        return k;
    }

    private void textureEntry(String name, String path) {
        JsonObject t = new JsonObject();
        t.addProperty("textures", path);
        textureData.add(name, t);
    }

    /** 跟著 #變數 找到實際的貼圖參照（最多 16 層）。 */
    private static String resolve(JsonObject textures, String ref) {
        for (int i = 0; ref != null && ref.startsWith("#") && i < 16; i++) {
            JsonElement v = textures.get(ref.substring(1));
            ref = v == null ? null : str(v);
        }
        return ref;
    }

    /** itemskin:item/3d/&lt;外觀&gt;/&lt;檔名&gt; → 檔名；其他（原版貼圖等）回傳 null。 */
    private static String localTexture(String ref, String skin) {
        String prefix = PackBuilder.NAMESPACE + ":item/3d/" + skin + "/";
        return ref != null && ref.startsWith(prefix) ? ref.substring(prefix.length()) : null;
    }

    /** 面的 UV（0～16）；沒寫時照 Java 的規則由方塊位置推算。 */
    private static double[] uv4(JsonElement uv, String face, double[] from, double[] to) {
        if (uv != null && uv.isJsonArray() && uv.getAsJsonArray().size() == 4) {
            JsonArray a = uv.getAsJsonArray();
            return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble()};
        }
        return switch (face) {
            case "north", "south" -> new double[]{from[0], 16 - to[1], to[0], 16 - from[1]};
            case "east", "west" -> new double[]{from[2], 16 - to[1], to[2], 16 - from[1]};
            default -> new double[]{from[0], from[2], to[0], to[2]};
        };
    }

    private static byte[] firstFrame(byte[] png) {
        BufferedImage img = read(png);
        if (img == null) {
            return null;
        }
        if (img.getHeight() <= img.getWidth()) {
            return png;
        }
        return write(img.getSubimage(0, 0, img.getWidth(), img.getWidth()));
    }

    private static BufferedImage read(byte[] png) {
        try {
            return ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] write(BufferedImage img) {
        try {
            BufferedImage copy = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
            copy.getGraphics().drawImage(img, 0, 0, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(copy, "png", out);
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private byte[] zip(String description) throws IOException {
        JsonObject itemTexture = new JsonObject();
        itemTexture.addProperty("resource_pack_name", "itemskin");
        itemTexture.addProperty("texture_name", "atlas.items");
        itemTexture.add("texture_data", textureData);
        files.put("textures/item_texture.json", json(itemTexture));

        // 版本號取自內容雜湊：內容變了版本就變，基岩版用戶端不會用到快取的舊包
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-1");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            md.update(e.getKey().getBytes(StandardCharsets.UTF_8));
            md.update(e.getValue());
        }
        byte[] d = md.digest();
        JsonArray version = arr(1, ((d[0] & 0x7f) << 8) | (d[1] & 0xff), ((d[2] & 0x7f) << 8) | (d[3] & 0xff));
        JsonObject header = new JsonObject();
        header.addProperty("name", "ItemSkin");
        header.addProperty("description", description);
        header.addProperty("uuid", UUID.nameUUIDFromBytes("ItemSkin:bedrock-header".getBytes(StandardCharsets.UTF_8)).toString());
        header.add("version", version);
        header.add("min_engine_version", arr(1, 21, 0));
        JsonObject module = new JsonObject();
        module.addProperty("type", "resources");
        module.addProperty("uuid", UUID.nameUUIDFromBytes("ItemSkin:bedrock-module".getBytes(StandardCharsets.UTF_8)).toString());
        module.add("version", version);
        JsonArray modules = new JsonArray();
        modules.add(module);
        JsonObject manifest = new JsonObject();
        manifest.addProperty("format_version", 2);
        manifest.add("header", header);
        manifest.add("modules", modules);
        files.put("manifest.json", json(manifest));

        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                entry.setTime(ZIP_TIME);
                zos.putNextEntry(entry);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] json(JsonObject o) {
        return GSON.toJson(o).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject obj(JsonElement e) {
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static String str(JsonElement e) {
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static double[] vec(JsonElement e) {
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != 3) {
            return null;
        }
        JsonArray a = e.getAsJsonArray();
        try {
            return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static JsonArray arr(double... v) {
        JsonArray a = new JsonArray();
        for (double d : v) {
            if (d == Math.rint(d) && Math.abs(d) < 1e9) {
                a.add((long) d);
            } else {
                a.add(Math.round(d * 10000) / 10000.0);
            }
        }
        return a;
    }
}
