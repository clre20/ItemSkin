package clre20.itemSkin.pack;

import clre20.itemSkin.skin.Skin;
import clre20.itemSkin.skin.SkinLibrary;
import clre20.itemSkin.skin.SkinType;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 讀取 skins 資料夾並產生材質包（背景執行緒執行，不碰任何 Bukkit 物件）。
 * <ul>
 *   <li>只讀資料夾第一層（2D）或第二層（3D）的一般檔案，不跟隨捷徑（symlink）。</li>
 *   <li>讀檔前先檢查大小；PNG 檢查檔頭與尺寸；模型 .json 用 Gson 解析後重新輸出。</li>
 *   <li>zip 內的檔案依路徑排序、時間固定，內容沒變時雜湊也不變，玩家不用重新下載。</li>
 * </ul>
 */
public final class PackBuilder {

    public static final String NAMESPACE = "itemskin";
    private static final Pattern NAME = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final long ZIP_TIME = 1_000_000_000_000L; // 固定時間戳，讓雜湊只取決於內容
    private static final Gson GSON = new Gson();

    /** 建立材質包需要的設定（在主執行緒先讀好）。 */
    public record Settings(Path skinsDir, int maxTextureBytes, int maxTextureSize, int maxModelBytes,
                           int maxTexturesPerModel, int maxSkins, long maxPackBytes,
                           int minFormat, int maxFormat, String description, Bedrock bedrock) {
    }

    /**
     * 基岩版設定（在主執行緒先算好）。
     *
     * @param items        要對應的原版物品 id（小寫）
     * @param tools        手持工具類物品 id
     * @param mappingsFile Geyser 對應檔；null＝不寫
     * @param geyserPack   沒有 MCPackHub 時寫進 Geyser packs 的 .mcpack；null＝不寫
     * @param pinPrefix    檔名以這個前綴開頭的外觀只對應 pinned 裡列的物品（空字串＝不使用）
     * @param pinned       外觀 id → 只對應的物品 id（例如黏液科技規則用到的物品）
     */
    public record Bedrock(boolean enabled, boolean generate3d, List<String> items, Set<String> tools,
                          boolean handheldForTools, int maxItems, Path mappingsFile, Path geyserPack,
                          String pinPrefix, java.util.Map<String, Set<String>> pinned) {
        public static final Bedrock DISABLED = new Bedrock(false, false, List.of(), Set.of(), false, 0, null, null,
                "", java.util.Map.of());

        /** 這個外觀要對應的物品（items 的子集合，保持排序）。 */
        public List<String> itemsFor(String skinId) {
            String name = skinId.length() > 3 ? skinId.substring(3) : "";
            // CustomDisc 用的外觀（cd.）：只對應唱片與號角
            if (name.startsWith(clre20.itemSkin.rule.CustomDiscSkins.SKIN_PREFIX)) {
                List<String> out = new java.util.ArrayList<>();
                for (org.bukkit.Material m : clre20.itemSkin.rule.CustomDiscSkins.MATERIALS) {
                    String id = m.getKey().getKey();
                    if (items.contains(id)) {
                        out.add(id);
                    }
                }
                return out;
            }
            if (pinPrefix.isEmpty() || !name.startsWith(pinPrefix)) {
                return items;
            }
            Set<String> only = pinned.get(skinId);
            if (only == null || only.isEmpty()) {
                return List.of();
            }
            List<String> out = new java.util.ArrayList<>();
            for (String item : items) {
                if (only.contains(item)) {
                    out.add(item);
                }
            }
            return out;
        }
    }

    /**
     * 基岩版結果。
     *
     * @param mcpack          基岩版材質包；null＝沒有產生
     * @param mappingsChanged 對應檔內容有變（要重開伺服器 Geyser 才會讀到）
     * @param writeError      寫檔失敗的原因；null＝成功
     */
    public record BedrockResult(byte[] mcpack, List<BedrockPack.Note> notes, int items, int definitions,
                                boolean truncated, boolean mappingsChanged, boolean packChanged, String writeError) {
    }

    /** 略過某個外觀的原因：reasonKey 是 messages.yml console.reason-* 的鍵，vars 為變數。 */
    public record Skip(String skin, String reasonKey, Object[] vars) {
    }

    /** 結果。error 不為 null 時代表整個材質包無法使用（zip 為 null）。 */
    public record Result(SkinLibrary library, byte[] zip, String sha1, List<Skip> skipped,
                         String errorKey, Object[] errorVars, BedrockResult bedrock) {
        public Result(SkinLibrary library, byte[] zip, String sha1, List<Skip> skipped, String errorKey, Object[] errorVars) {
            this(library, zip, sha1, skipped, errorKey, errorVars, null);
        }
    }

    private final Settings s;
    private final List<Skip> skipped = new ArrayList<>();
    private final TreeMap<String, byte[]> files = new TreeMap<>();
    private final List<Skin> skins = new ArrayList<>();
    private final List<BedrockPack.Source2d> bedrock2d = new ArrayList<>();
    private final List<BedrockPack.Source3d> bedrock3d = new ArrayList<>();
    /** 盔甲穿戴外觀：外觀名稱 → 64×32 盔甲貼圖（skins/armor/&lt;名稱&gt;.png）。 */
    private final TreeMap<String, byte[]> armor = new TreeMap<>();
    /** 鞘翅穿戴外觀：外觀名稱 → 64×32 鞘翅貼圖（skins/wings/&lt;名稱&gt;.png）。 */
    private final TreeMap<String, byte[]> wings = new TreeMap<>();
    private long totalRead;

    private PackBuilder(Settings settings) {
        this.s = settings;
    }

    public static Result build(Settings settings) {
        return new PackBuilder(settings).run();
    }

    private Result run() {
        try {
            Files.createDirectories(s.skinsDir().resolve("2d"));
            Files.createDirectories(s.skinsDir().resolve("3d"));
            Files.createDirectories(s.skinsDir().resolve("armor"));
            Files.createDirectories(s.skinsDir().resolve("wings"));
        } catch (IOException e) {
            return new Result(SkinLibrary.EMPTY, null, null, skipped, "pack-build-failed", new Object[]{"error", e.getMessage()});
        }
        load2d(s.skinsDir().resolve("2d"));
        load3d(s.skinsDir().resolve("3d"));
        loadArmor(s.skinsDir().resolve("armor"), false);
        loadArmor(s.skinsDir().resolve("wings"), true);
        writeEquipment();

        files.put("pack.mcmeta", packMeta());
        byte[] zip;
        try {
            zip = zip();
        } catch (IOException e) {
            return new Result(SkinLibrary.EMPTY, null, null, skipped, "pack-build-failed", new Object[]{"error", e.getMessage()});
        }
        java.util.Set<String> worn = new java.util.HashSet<>(armor.keySet());
        worn.addAll(wings.keySet());
        SkinLibrary library = new SkinLibrary(skins, worn);
        if (zip.length > s.maxPackBytes()) {
            return new Result(library, null, null, skipped, "pack-too-large",
                    new Object[]{"size", size(zip.length), "max", size(s.maxPackBytes())});
        }
        return new Result(library, zip, sha1(zip), skipped, null, null, bedrock());
    }

    // ───────── 基岩版 ─────────

    private BedrockResult bedrock() {
        Bedrock b = s.bedrock();
        if (b == null || !b.enabled()) {
            return null;
        }
        BedrockPack.Result pack;
        try {
            pack = BedrockPack.build(bedrock2d, bedrock3d, armor, b.generate3d(), b::itemsFor, s.description());
        } catch (IOException | RuntimeException e) {
            return new BedrockResult(null, List.of(), b.items().size(), 0, false, false, false, shortError(e));
        }
        BedrockMappings.Result mappings = BedrockMappings.build(pack.skins(), b.items(), b::itemsFor, b.tools(),
                b.handheldForTools(), b.maxItems());
        boolean mappingsChanged = false;
        boolean packChanged = false;
        String error = null;
        try {
            if (b.mappingsFile() != null) {
                mappingsChanged = writeIfChanged(b.mappingsFile(), mappings.json());
            }
            if (b.geyserPack() != null) {
                packChanged = writeIfChanged(b.geyserPack(), pack.mcpack());
            }
        } catch (IOException | RuntimeException e) {
            error = shortError(e);
        }
        return new BedrockResult(pack.mcpack(), pack.notes(), b.items().size(), mappings.total(), mappings.truncated(),
                mappingsChanged, packChanged, error);
    }

    /** 內容不同才寫入（先寫暫存檔再取代）；回傳是否有寫入。不跟隨捷徑。 */
    private static boolean writeIfChanged(Path file, byte[] data) throws IOException {
        if (Files.isSymbolicLink(file)) {
            throw new IOException(file.getFileName() + " is a symbolic link");
        }
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && java.util.Arrays.equals(Files.readAllBytes(file), data)) {
            return false;
        }
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    // ───────── 2D ─────────

    private void load2d(Path dir) {
        Map<String, Path> found = new TreeMap<>();
        for (Path p : list(dir)) {
            String file = p.getFileName().toString();
            if (!file.toLowerCase(Locale.ROOT).endsWith(".png") || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String name = file.substring(0, file.length() - 4).toLowerCase(Locale.ROOT);
            found.putIfAbsent(name, p);
        }
        for (Map.Entry<String, Path> e : found.entrySet()) {
            String name = e.getKey();
            String id = "2d/" + name;
            if (!NAME.matcher(name).matches()) {
                skip(id, "reason-bad-name");
                continue;
            }
            if (skins.size() >= s.maxSkins()) {
                skip(id, "reason-limit", "max", s.maxSkins());
                continue;
            }
            byte[] png = readPng(id, e.getValue());
            if (png == null) {
                continue;
            }
            byte[] mcmeta = null;
            Path metaPath = e.getValue().resolveSibling(e.getValue().getFileName() + ".mcmeta");
            if (Files.isRegularFile(metaPath, LinkOption.NOFOLLOW_LINKS)) {
                mcmeta = readJson(id, metaPath);
                if (mcmeta == null) {
                    continue;
                }
            }
            String tex = NAMESPACE + ":item/2d/" + name;
            files.put("assets/itemskin/textures/item/2d/" + name + ".png", png);
            if (mcmeta != null) {
                files.put("assets/itemskin/textures/item/2d/" + name + ".png.mcmeta", mcmeta);
            }
            files.put("assets/itemskin/models/item/2d/" + name + ".json", flatModel("minecraft:item/generated", tex));
            files.put("assets/itemskin/models/item/2d_handheld/" + name + ".json", flatModel("minecraft:item/handheld", tex));
            files.put("assets/itemskin/items/2d/" + name + ".json", itemDefinition("item/2d/" + name));
            files.put("assets/itemskin/items/2d_handheld/" + name + ".json", itemDefinition("item/2d_handheld/" + name));
            skins.add(new Skin(SkinType.TWO_D, name));
            bedrock2d.add(new BedrockPack.Source2d(name, png, mcmeta != null));
        }
    }

    // ───────── 盔甲穿戴外觀 ─────────

    /**
     * skins/armor/&lt;名稱&gt;.png：和同名外觀一起用，穿在身上時顯示。格式同原版盔甲貼圖（64×32，或等比例放大）；
     * 頭盔、胸甲、靴子用的是頭／身體／手臂／腿的部分，護腿用的是腰與腿的部分（和原版的兩層貼圖相同）。
     * skins/wings/&lt;名稱&gt;.png：鞘翅的翅膀，格式同原版鞘翅貼圖（64×32）。
     */
    private void loadArmor(Path dir, boolean wing) {
        Map<String, Path> found = new TreeMap<>();
        for (Path p : list(dir)) {
            String file = p.getFileName().toString();
            if (file.toLowerCase(Locale.ROOT).endsWith(".png") && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                found.putIfAbsent(file.substring(0, file.length() - 4).toLowerCase(Locale.ROOT), p);
            }
        }
        for (Map.Entry<String, Path> e : found.entrySet()) {
            String name = e.getKey();
            String id = (wing ? "wings/" : "armor/") + name;
            if (!NAME.matcher(name).matches()) {
                skip(id, "reason-bad-name");
                continue;
            }
            byte[] png = readPng(id, e.getValue());
            if (png == null) {
                continue;
            }
            long w = readInt(png, 16);
            long h = readInt(png, 20);
            if (w != h * 2 || w % 64 != 0) {
                skip(id, "reason-armor-size", "width", w, "height", h);
                continue;
            }
            if (wing) {
                files.put("assets/itemskin/textures/entity/equipment/wings/" + name + ".png", png);
                wings.put(name, png);
            } else {
                files.put("assets/itemskin/textures/entity/equipment/humanoid/" + name + ".png", png);
                files.put("assets/itemskin/textures/entity/equipment/humanoid_leggings/" + name + ".png", png);
                armor.put(name, png);
            }
        }
    }

    /** 每個有穿戴外觀的名稱寫一個 equipment 模型（盔甲層、翅膀層依有哪些貼圖決定）。 */
    private void writeEquipment() {
        java.util.TreeSet<String> names = new java.util.TreeSet<>(armor.keySet());
        names.addAll(wings.keySet());
        for (String name : names) {
            JsonObject layers = new JsonObject();
            if (armor.containsKey(name)) {
                layers.add("humanoid", layerOf(name));
                layers.add("humanoid_leggings", layerOf(name));
            }
            if (wings.containsKey(name)) {
                layers.add("wings", layerOf(name));
            }
            JsonObject root = new JsonObject();
            root.add("layers", layers);
            files.put("assets/itemskin/equipment/" + name + ".json", GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static JsonArray layerOf(String name) {
        JsonObject layer = new JsonObject();
        layer.addProperty("texture", NAMESPACE + ":" + name);
        JsonArray one = new JsonArray();
        one.add(layer);
        return one;
    }

    // ───────── 3D ─────────

    private void load3d(Path dir) {
        Map<String, Path> found = new TreeMap<>();
        for (Path p : list(dir)) {
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                found.putIfAbsent(p.getFileName().toString().toLowerCase(Locale.ROOT), p);
            }
        }
        for (Map.Entry<String, Path> e : found.entrySet()) {
            String name = e.getKey();
            String id = "3d/" + name;
            if (!NAME.matcher(name).matches()) {
                skip(id, "reason-bad-name");
                continue;
            }
            if (skins.size() >= s.maxSkins()) {
                skip(id, "reason-limit", "max", s.maxSkins());
                continue;
            }
            load3dSkin(id, name, e.getValue());
        }
    }

    private void load3dSkin(String id, String name, Path folder) {
        List<Path> jsons = new ArrayList<>();
        Map<String, Path> pngs = new TreeMap<>();
        for (Path p : list(folder)) {
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String file = p.getFileName().toString();
            String lower = file.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".json")) {
                jsons.add(p);
            } else if (lower.endsWith(".png")) {
                String tex = lower.substring(0, lower.length() - 4);
                if (!NAME.matcher(tex).matches()) {
                    skip(id, "reason-bad-texture-name", "file", file);
                    return;
                }
                pngs.putIfAbsent(tex, p);
            }
        }
        Path modelPath = pickModel(name, jsons);
        if (modelPath == null) {
            skip(id, "reason-no-model", "skin", name);
            return;
        }
        if (pngs.size() > s.maxTexturesPerModel()) {
            skip(id, "reason-too-many-textures", "count", pngs.size(), "max", s.maxTexturesPerModel());
            return;
        }

        byte[] raw = readLimited(id, modelPath, s.maxModelBytes());
        if (raw == null) {
            return;
        }
        JsonObject model;
        try {
            JsonElement parsed = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                skip(id, "reason-bad-model", "error", "not an object");
                return;
            }
            model = parsed.getAsJsonObject();
        } catch (RuntimeException ex) {
            skip(id, "reason-bad-model", "error", shortError(ex));
            return;
        }
        if (!model.has("elements") && !model.has("parent")) {
            skip(id, "reason-bad-model", "error", "no elements / parent");
            return;
        }

        // 貼圖路徑改成指向同資料夾的 png（依檔名比對，不分大小寫）
        if (model.has("textures") && model.get("textures").isJsonObject()) {
            JsonObject textures = model.getAsJsonObject("textures");
            for (String key : new ArrayList<>(textures.keySet())) {
                JsonElement v = textures.get(key);
                if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
                    textures.remove(key);
                    continue;
                }
                String ref = v.getAsString();
                if (ref.startsWith("#")) {
                    continue;
                }
                String base = ref.substring(ref.lastIndexOf(':') + 1);
                base = base.substring(base.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (base.endsWith(".png")) {
                    base = base.substring(0, base.length() - 4);
                }
                if (pngs.containsKey(base)) {
                    textures.addProperty(key, NAMESPACE + ":item/3d/" + name + "/" + base);
                }
            }
        }
        // 只接受原版的 parent，其他命名空間的模型不在這個材質包裡
        if (model.has("parent")) {
            JsonElement parent = model.get("parent");
            String p = parent.isJsonPrimitive() ? parent.getAsString() : "";
            int colon = p.indexOf(':');
            if (p.isEmpty() || (colon >= 0 && !p.substring(0, colon).equals("minecraft"))) {
                model.remove("parent");
            }
        }
        model.remove("credit");

        Map<String, byte[]> texFiles = new HashMap<>();
        Map<String, byte[]> texByName = new java.util.LinkedHashMap<>();
        Map<String, Boolean> animated = new HashMap<>();
        for (Map.Entry<String, Path> t : pngs.entrySet()) {
            byte[] png = readPng(id, t.getValue());
            if (png == null) {
                return;
            }
            texFiles.put("assets/itemskin/textures/item/3d/" + name + "/" + t.getKey() + ".png", png);
            texByName.put(t.getKey(), png);
            Path metaPath = t.getValue().resolveSibling(t.getValue().getFileName() + ".mcmeta");
            if (Files.isRegularFile(metaPath, LinkOption.NOFOLLOW_LINKS)) {
                byte[] meta = readJson(id, metaPath);
                if (meta == null) {
                    return;
                }
                texFiles.put("assets/itemskin/textures/item/3d/" + name + "/" + t.getKey() + ".png.mcmeta", meta);
                animated.put(t.getKey(), true);
            }
        }
        files.putAll(texFiles);
        files.put("assets/itemskin/models/item/3d/" + name + ".json", GSON.toJson(model).getBytes(StandardCharsets.UTF_8));
        files.put("assets/itemskin/items/3d/" + name + ".json", itemDefinition("item/3d/" + name));
        skins.add(new Skin(SkinType.THREE_D, name));
        bedrock3d.add(new BedrockPack.Source3d(name, model.deepCopy(), texByName, animated));
    }

    private static Path pickModel(String name, List<Path> jsons) {
        if (jsons.size() == 1) {
            return jsons.getFirst();
        }
        for (Path p : jsons) {
            String f = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (f.equals("model.json") || f.equals(name + ".json")) {
                return p;
            }
        }
        return null;
    }

    // ───────── 檔案讀取 ─────────

    private List<Path> list(Path dir) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            int n = 0;
            for (Path p : stream) {
                out.add(p);
                if (++n >= 20000) { // 防止資料夾裡塞了大量檔案
                    break;
                }
            }
        } catch (IOException ignored) {
            // 讀不到就當作空的
        }
        return out;
    }

    private byte[] readLimited(String id, Path p, long max) {
        try {
            long size = Files.size(p);
            if (size > max) {
                skip(id, "reason-too-large", "size", size(size), "max", size(max));
                return null;
            }
            // 原始檔案總量也受材質包上限限制，避免一次讀進大量資料吃光記憶體
            if (totalRead + size > s.maxPackBytes()) {
                skip(id, "reason-too-large", "size", size(totalRead + size), "max", size(s.maxPackBytes()));
                return null;
            }
            byte[] data = Files.readAllBytes(p);
            if (data.length > max) {
                skip(id, "reason-too-large", "size", size(data.length), "max", size(max));
                return null;
            }
            totalRead += data.length;
            return data;
        } catch (IOException e) {
            skip(id, "reason-read-error", "error", shortError(e));
            return null;
        }
    }

    private byte[] readPng(String id, Path p) {
        byte[] data = readLimited(id, p, s.maxTextureBytes());
        if (data == null) {
            return null;
        }
        if (data.length < 24) {
            skip(id, "reason-bad-png");
            return null;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (data[i] != PNG_SIGNATURE[i]) {
                skip(id, "reason-bad-png");
                return null;
            }
        }
        if (data[12] != 'I' || data[13] != 'H' || data[14] != 'D' || data[15] != 'R') {
            skip(id, "reason-bad-png");
            return null;
        }
        long width = readInt(data, 16);
        long height = readInt(data, 20);
        if (width <= 0 || height <= 0) {
            skip(id, "reason-bad-png");
            return null;
        }
        int max = s.maxTextureSize();
        // 動畫貼圖是直的長條：寬度受限，高度最多可以是寬度上限的 64 倍
        if (width > max || height > (long) max * 64) {
            skip(id, "reason-png-size", "width", width, "height", height, "max", max);
            return null;
        }
        return data;
    }

    /** 讀取並重新輸出 JSON（.mcmeta），格式錯誤時略過整個外觀。 */
    private byte[] readJson(String id, Path p) {
        byte[] raw = readLimited(id, p, 64 * 1024);
        if (raw == null) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!el.isJsonObject()) {
                skip(id, "reason-bad-model", "error", p.getFileName() + " not an object");
                return null;
            }
            return GSON.toJson(el).getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            skip(id, "reason-bad-model", "error", p.getFileName() + " " + shortError(e));
            return null;
        }
    }

    private static long readInt(byte[] d, int o) {
        return ((d[o] & 0xffL) << 24) | ((d[o + 1] & 0xffL) << 16) | ((d[o + 2] & 0xffL) << 8) | (d[o + 3] & 0xffL);
    }

    // ───────── 產生 JSON 與 zip ─────────

    private static byte[] flatModel(String parent, String texture) {
        JsonObject o = new JsonObject();
        o.addProperty("parent", parent);
        JsonObject t = new JsonObject();
        t.addProperty("layer0", texture);
        o.add("textures", t);
        return GSON.toJson(o).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] itemDefinition(String modelPath) {
        JsonObject model = new JsonObject();
        model.addProperty("type", "minecraft:model");
        model.addProperty("model", NAMESPACE + ":" + modelPath);
        JsonObject o = new JsonObject();
        o.add("model", model);
        return GSON.toJson(o).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] packMeta() {
        JsonObject pack = new JsonObject();
        pack.addProperty("description", s.description());
        pack.addProperty("pack_format", s.minFormat());
        JsonArray supported = new JsonArray();
        supported.add(s.minFormat());
        supported.add(s.maxFormat());
        pack.add("supported_formats", supported);
        pack.addProperty("min_format", s.minFormat());
        pack.addProperty("max_format", s.maxFormat());
        JsonObject root = new JsonObject();
        root.add("pack", pack);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] zip() throws IOException {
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

    private static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void skip(String id, String key, Object... vars) {
        skipped.add(new Skip(id, key, vars));
    }

    private static String shortError(Exception e) {
        String m = e.getMessage();
        if (m == null) {
            return e.getClass().getSimpleName();
        }
        return m.length() > 120 ? m.substring(0, 120) + "…" : m;
    }

    public static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
