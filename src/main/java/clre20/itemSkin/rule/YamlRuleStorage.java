package clre20.itemSkin.rule;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * 以 yml 檔存放：plugins/ItemSkin/rules/[分類/...]/<名稱>.yml，一條規則一個檔案。
 * 子資料夾只是分類，名稱在所有資料夾之間不可重複。
 */
final class YamlRuleStorage implements RuleStorage {

    private final Path root;
    /** 名稱 → 檔案位置（換分類時刪除舊檔）。只在背景執行緒使用。 */
    private final Map<String, Path> files = new HashMap<>();

    YamlRuleStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public List<Rule> loadAll(Consumer<String> warn) throws IOException {
        files.clear();
        Files.createDirectories(root);
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(root, Rule.MAX_FOLDER_DEPTH + 1)) {
            paths = walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yml"))
                    .sorted()
                    .toList();
        }
        List<Rule> out = new ArrayList<>();
        for (Path p : paths) {
            String file = p.getFileName().toString();
            String name = file.substring(0, file.length() - ".yml".length());
            Path rel = root.relativize(p.getParent());
            String folder = rel.toString().replace('\\', '/');
            if (!Rule.validName(name) || !Rule.validFolder(folder)) {
                warn.accept(root.relativize(p) + "：名稱或資料夾不符合命名規則，略過");
                continue;
            }
            if (files.containsKey(name)) {
                warn.accept(root.relativize(p) + "：規則名稱 " + name + " 重複，略過");
                continue;
            }
            if (Files.size(p) > 512 * 1024) {
                warn.accept(root.relativize(p) + "：檔案太大，略過");
                continue;
            }
            YamlConfiguration y = new YamlConfiguration();
            try {
                y.loadFromString(Files.readString(p, StandardCharsets.UTF_8));
            } catch (Exception e) {
                warn.accept(root.relativize(p) + "：格式錯誤（" + e.getMessage() + "），略過");
                continue;
            }
            RuleMode mode = RuleMode.of(y.getString("mode"));
            String skin = y.getString("skin");
            String material = y.getString("material");
            if (mode == null || skin == null || material == null) {
                warn.accept(root.relativize(p) + "：缺少 mode / skin / material，略過");
                continue;
            }
            byte[] template = null;
            String mythic = null;
            if (mode == RuleMode.TEMPLATE) {
                try {
                    template = Base64.getDecoder().decode(y.getString("template", ""));
                } catch (IllegalArgumentException e) {
                    template = null;
                }
                if (template == null || template.length == 0) {
                    warn.accept(root.relativize(p) + "：範本資料錯誤，略過");
                    continue;
                }
            } else {
                String key = mode == RuleMode.SLIMEFUN ? "slimefun-id" : "mythic-type";
                mythic = y.getString(key);
                if (mythic == null || mythic.isBlank()) {
                    warn.accept(root.relativize(p) + "：缺少 " + key + "，略過");
                    continue;
                }
            }
            files.put(name, p);
            out.add(new Rule(name, folder, mode, skin, material, template, mythic, y.getLong("removed-at", 0L)));
        }
        return out;
    }

    @Override
    public void save(Rule rule) throws IOException {
        Path dir = rule.folder().isEmpty() ? root : root.resolve(rule.folder()).normalize();
        Path target = dir.resolve(rule.name() + ".yml").normalize();
        if (!target.startsWith(root)) {
            throw new IOException("path outside rules folder");
        }
        YamlConfiguration y = new YamlConfiguration();
        y.set("mode", rule.mode().id());
        y.set("skin", rule.skinId());
        y.set("material", rule.material());
        if (rule.template() != null) {
            y.set("template", Base64.getEncoder().encodeToString(rule.template()));
        }
        if (rule.externalId() != null) {
            y.set(rule.mode() == RuleMode.SLIMEFUN ? "slimefun-id" : "mythic-type", rule.externalId());
        }
        if (rule.removedAt() > 0) {
            y.set("removed-at", rule.removedAt());
        }
        Files.createDirectories(dir);
        Path tmp = dir.resolve(rule.name() + ".yml.tmp");
        Files.writeString(tmp, y.saveToString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        Path old = files.put(rule.name(), target);
        if (old != null && !old.equals(target)) {
            Files.deleteIfExists(old);
        }
    }

    @Override
    public void purge(String name) throws IOException {
        Path old = files.remove(name);
        if (old != null) {
            Files.deleteIfExists(old);
        }
    }

    @Override
    public void close() {
        files.clear();
    }
}
