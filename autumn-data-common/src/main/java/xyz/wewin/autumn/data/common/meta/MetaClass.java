package xyz.wewin.autumn.data.common.meta;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 元类：既是 JSON 元模型的描述对象，也是运行期实体的公共契约。
 *
 * <p>统一用一层 API：{@code new MetaClass()} 后 {@code setProperties(...)} 是完全动态形态；
 * 按数据库表结构构造出来的 {@code MetaClass} 把列类型、主键、自增等信息放在属性列表上。
 * 调用方只面向 {@code MetaClass} 编程，动态层不再运行期生成实体子类，也不依赖反射。</p>
 *
 * <p>{@link #get(String)} / {@link #set(String, Object)} 按属性名读写（大小写不敏感），
 * 属性查找用惰性索引，避免逐列线性扫描；通过 {@link #setProperties(List)} 替换列视图时索引自动失效。</p>
 *
 * <p>两种形态共用同一套变更追踪（{@link #markChanged(String)} / {@link #isChanged(String)}）：
 * 写值才算脏，从结果集读值不算脏，因此「部分更新只写改过的列」这件事不依赖调用方额外传一个字段清单。</p>
 *
 * @author: baoxin.zhao
 * @date: 2026/2/26
 */
public class MetaClass {

    private String name;
    private String namespace;
    private MetaType metaType;
    private List<MetaProperty> properties;

    /**
     * 被写过的属性名（小写归一），为「部分更新」服务。
     *
     * <p>脏集为空即代表「这行和库里一致」：从结果集映射出来的行走直接字段赋值，不写这里；
     * 调用方经 {@link #set(String, Object)} 或生成类的类型化 setter 改动才写。于是
     * {@code update(entity)} 只写真正碰过的列，不会把没看的列顺手刷成当前值。
     * 懒分配，未改动过的实体不占这份内存。</p>
     */
    private Set<String> changed;

    /**
     * 列之外的名字：命名语句的业务开关、排序字段，以及完全动态形态下后加的字段。
     *
     * <p>单独放一处而不是塞进 {@link #properties}：运行期生成的实体子类用真实字段摊出列视图，
     * 覆写后的 {@link #getProperties()} 里不会有这份数据的容身之地；给它一个独立的袋子，
     * 子类只要在 {@code getProperties()} 末尾接上 {@link #dynamicProperties()} 就能完整可见。</p>
     *
     * <p>键按小写归一，读写因此大小写不敏感；懒分配，纯读出来的行不占这份内存。</p>
     */
    private Map<String, MetaProperty> dynamic;

    /**
     * 属性名（小写归一）到属性的惰性索引：避免每次 {@code get/set/has} 都线性遍历属性列表。
     * {@code setProperties(...)} 或动态新增属性时增量维护；纯读实体不占这份内存。
     */
    private Map<String, MetaProperty> propertyIndex;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getNamespace() {
        return namespace;
    }

    public void setNamespace(String namespace) {
        this.namespace = namespace;
    }

    public MetaType getMetaType() {
        return metaType;
    }

    public void setMetaType(MetaType metaType) {
        this.metaType = metaType;
    }

    public List<MetaProperty> getProperties() {
        if (this.dynamic == null || this.dynamic.isEmpty()) {
            return properties;
        }
        List<MetaProperty> merged = new ArrayList<>(
                (properties == null ? 0 : properties.size()) + this.dynamic.size());
        if (properties != null) {
            merged.addAll(properties);
        }
        merged.addAll(this.dynamic.values());
        return merged;
    }

    /**
     * 列以外的动态属性（按写入顺序）。
     *
     * <p>覆写 {@link #getProperties()} 的子类（运行期生成的实体）用它把这部分接回自己的视图，
     * 否则 {@code set("orderBy", ...)} 这类写进非列名字的值会静默消失。</p>
     */
    protected List<MetaProperty> dynamicProperties() {
        return this.dynamic == null ? List.of() : List.copyOf(this.dynamic.values());
    }

    public void setProperties(List<MetaProperty> properties) {
        this.properties = properties;
        this.propertyIndex = null;
    }

    // ------------------------------------------------------------------
    // 公共契约：按属性名读写（大小写不敏感）
    // ------------------------------------------------------------------

    /**
     * 按属性名取描述对象；不存在返回 {@code null}。
     *
     * <p>第一次访问时按 {@link #getProperties()} 建惰性索引，后续查找 O(1)；
     * 索引刻意走可覆写的 {@code getProperties()}，兼容自定义列视图。</p>
     */
    public MetaProperty property(String propertyName) {
        if (propertyName == null) {
            return null;
        }
        Map<String, MetaProperty> index = this.propertyIndex;
        if (index == null) {
            index = new LinkedHashMap<>();
            List<MetaProperty> current = getProperties();
            if (current != null) {
                for (MetaProperty property : current) {
                    if (property != null && property.getName() != null) {
                        index.putIfAbsent(normalize(property.getName()), property);
                    }
                }
            }
            this.propertyIndex = index;
        }
        return index.get(normalize(propertyName));
    }

    /** 按属性名取值（大小写不敏感）；不存在返回 {@code null}。 */
    public Object get(String propertyName) {
        MetaProperty property = property(propertyName);
        return property == null ? null : property.getValue();
    }

    /** 按属性名写值（大小写不敏感）；属性不存在时记成一个动态属性。写入即标脏。 */
    public void set(String propertyName, Object value) {
        MetaProperty property = property(propertyName);
        if (property != null) {
            property.setValue(value);
            markChanged(propertyName);
            return;
        }
        if (propertyName == null) {
            throw new IllegalArgumentException("property name must not be null");
        }
        MetaProperty added = new MetaProperty();
        added.setName(propertyName);
        added.setValue(value);
        if (this.dynamic == null) {
            this.dynamic = new LinkedHashMap<>();
        }
        String key = normalize(propertyName);
        this.dynamic.put(key, added);
        if (this.propertyIndex != null) {
            this.propertyIndex.put(key, added);
        }
        markChanged(propertyName);
    }

    // ------------------------------------------------------------------
    // 变更追踪：部分更新的唯一依据
    // ------------------------------------------------------------------

    /**
     * 记下一次「这一列被写过」。
     *
     * <p>基类的 {@link #set(String, Object)} 已经调用它；运行期生成的实体子类因为走真实字段，
     * 必须在自己的类型化 setter 里显式调用，否则那一次改动对更新层不可见。
     * 从数据库读取结果集时<b>不要</b>调用——读出来的行应当是干净的。</p>
     */
    public void markChanged(String propertyName) {
        if (propertyName == null || propertyName.isEmpty()) {
            return;
        }
        if (this.changed == null) {
            this.changed = new LinkedHashSet<>();
        }
        this.changed.add(propertyName.toLowerCase(Locale.ROOT));
    }

    /** 该属性是否被写过（大小写不敏感）；干净实体上恒为 {@code false}。 */
    public boolean isChanged(String propertyName) {
        return this.changed != null && propertyName != null
                && this.changed.contains(propertyName.toLowerCase(Locale.ROOT));
    }

    /** 脏属性名的只读视图（小写归一）；没有改动时为空集。 */
    public Set<String> changedNames() {
        return this.changed == null ? Set.of() : Collections.unmodifiableSet(this.changed);
    }

    /** 是否有任何改动。更新入口用它拒绝「无意义的空 UPDATE」。 */
    public boolean hasChanges() {
        return this.changed != null && !this.changed.isEmpty();
    }

    /**
     * 清脏，让实体回到「与库中一致」。
     *
     * <p>写库成功后由数据访问层调用：主键回填一类的内部写也走 {@link #set(String, Object)}，
     * 不清就会让下一次更新把主键当成待写列。</p>
     */
    public void clearChanged() {
        this.changed = null;
    }

    // ------------------------------------------------------------------
    // 类型化读取：基类按值转换，生成子类可直接覆写成字段访问
    // ------------------------------------------------------------------

    public String getString(String propertyName) {
        return MetaValueReader.asString(get(propertyName));
    }

    public Integer getInt(String propertyName) {
        return MetaValueReader.asInt(get(propertyName));
    }

    public Long getLong(String propertyName) {
        return MetaValueReader.asLong(get(propertyName));
    }

    public Double getDouble(String propertyName) {
        return MetaValueReader.asDouble(get(propertyName));
    }

    public BigDecimal getBigDecimal(String propertyName) {
        return MetaValueReader.asBigDecimal(get(propertyName));
    }

    public Boolean getBoolean(String propertyName) {
        return MetaValueReader.asBoolean(get(propertyName));
    }

    public LocalDate getLocalDate(String propertyName) {
        return MetaValueReader.asLocalDate(get(propertyName));
    }

    public LocalTime getLocalTime(String propertyName) {
        return MetaValueReader.asLocalTime(get(propertyName));
    }

    public LocalDateTime getLocalDateTime(String propertyName) {
        return MetaValueReader.asLocalDateTime(get(propertyName));
    }

    /** 转成有序 Map（键为属性名，null 保留）。 */
    public Map<String, Object> toMap() {
        return MetaUtil.toMap(this);
    }

    /** 转成 JSON 字符串（null 保留）。 */
    public String toJson() {
        return MetaUtil.toJson(this);
    }

    /** 是否包含指定属性（大小写不敏感）。 */
    public boolean has(String propertyName) {
        return property(propertyName) != null;
    }

    /** 属性名归一：生成实体与元数据对齐时用。 */
    protected static String normalize(String name) {
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return "MetaClass{" + "name='" + name + '\'' + ", namespace='" + namespace + '\'' + ", metaType=" + metaType + ", properties=" + properties + '}';
    }
}
