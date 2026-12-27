package clre20.itemSkin.skin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 目前載入的所有外觀（不可變的快照，可在任何執行緒讀取）。 */
public final class SkinLibrary {

    public static final SkinLibrary EMPTY = new SkinLibrary(List.of());

    private final List<Skin> all;
    private final List<Skin> twoD;
    private final List<Skin> threeD;
    private final Map<String, Skin> byId;
    private final Set<String> armor;

    public SkinLibrary(List<Skin> skins) {
        this(skins, Set.of());
    }

    /** @param armor 有盔甲穿戴外觀（skins/armor/&lt;名稱&gt;.png）的外觀名稱 */
    public SkinLibrary(List<Skin> skins, Set<String> armor) {
        this.armor = Set.copyOf(armor);
        List<Skin> sorted = new ArrayList<>(skins);
        sorted.sort((a, b) -> a.type() != b.type()
                ? a.type().compareTo(b.type())
                : a.name().compareTo(b.name()));
        List<Skin> d2 = new ArrayList<>();
        List<Skin> d3 = new ArrayList<>();
        Map<String, Skin> map = new HashMap<>();
        for (Skin s : sorted) {
            (s.type() == SkinType.TWO_D ? d2 : d3).add(s);
            map.put(s.id(), s);
        }
        this.all = Collections.unmodifiableList(sorted);
        this.twoD = Collections.unmodifiableList(d2);
        this.threeD = Collections.unmodifiableList(d3);
        this.byId = Collections.unmodifiableMap(map);
    }

    /** 這個外觀名稱有沒有盔甲穿戴外觀。 */
    public boolean hasArmor(String name) {
        return armor.contains(name);
    }

    public int armorCount() {
        return armor.size();
    }

    public List<Skin> all() {
        return all;
    }

    /** type 為 null 時回傳全部。 */
    public List<Skin> of(SkinType type) {
        if (type == null) {
            return all;
        }
        return type == SkinType.TWO_D ? twoD : threeD;
    }

    public Skin get(String id) {
        return id == null ? null : byId.get(id);
    }

    public int size() {
        return all.size();
    }

    public int count(SkinType type) {
        return of(type).size();
    }
}
