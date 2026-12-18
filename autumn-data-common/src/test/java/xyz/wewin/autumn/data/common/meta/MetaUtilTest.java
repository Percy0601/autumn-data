package xyz.wewin.autumn.data.common.meta;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MetaUtil 验证（由 spring-boot-native-samples-meta-converter 移植）：
 * 4 个 P0 修复 + 深拷贝 + 元模型外部化。
 *
 * @author: baoxin.zhao
 * @date: 2026/10/31
 */
public class MetaUtilTest {

    private String readJson(String path) {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("测试资源未找到: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private MetaProperty findProperty(MetaClass metaClass, String name) {
        return metaClass.getProperties().stream()
                .filter(p -> name.equals(p.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("属性不存在: " + name + " in " + metaClass.getName()));
    }

    @SuppressWarnings("unchecked")
    private List<MetaClass> asMetas(Object value) {
        return (List<MetaClass>) value;
    }

    @Test
    void metaClass_should_fill_nested_object_and_collection() {
        MetaClass market = MetaUtil.metaClass("Market", readJson("/222.json"));

        // 基础类型
        assertEquals(10, findProperty(market, "expensive").getValue());

        // 嵌套对象 store
        MetaClass store = (MetaClass) findProperty(market, "store").getValue();
        assertNotNull(store);

        // 集合 book：4 本
        List<MetaClass> books = asMetas(findProperty(store, "book").getValue());
        assertEquals(4, books.size());
        assertEquals("reference", findProperty(books.get(0), "category").getValue());
        assertEquals("Nigel Rees", findProperty(books.get(0), "author").getValue());
        assertEquals(8.95, findProperty(books.get(0), "price").getValue());
        // 集合元素互不共享实例
        assertEquals("fiction", findProperty(books.get(1), "category").getValue());

        // 嵌套对象 bicycle
        MetaClass bicycle = (MetaClass) findProperty(store, "bicycle").getValue();
        assertEquals("red", findProperty(bicycle, "color").getValue());
        assertEquals(3, findProperty(bicycle, "count").getValue());
    }

    @Test
    void metaClass_should_not_pollute_template_between_calls() {
        MetaClass first = MetaUtil.metaClass("Market", readJson("/222.json"));

        // 第二次调用：换一批数据
        String json2 = "{\"store\":{\"book\":[{\"category\":\"changed\",\"author\":\"A2\",\"title\":\"T2\",\"price\":1.0}],"
                + "\"bicycle\":{\"color\":\"blue\",\"price\":1.0,\"count\":1}},\"expensive\":999}";
        MetaClass second = MetaUtil.metaClass("Market", json2);

        // 第二次的结果正确
        assertEquals(999, findProperty(second, "expensive").getValue());
        MetaClass store2 = (MetaClass) findProperty(second, "store").getValue();
        List<MetaClass> books2 = asMetas(findProperty(store2, "book").getValue());
        assertEquals("changed", findProperty(books2.get(0), "category").getValue());

        // 第一次的结果必须保持原值（深拷贝，模板未被污染）
        assertEquals(10, findProperty(first, "expensive").getValue());
        MetaClass store1 = (MetaClass) findProperty(first, "store").getValue();
        List<MetaClass> books1 = asMetas(findProperty(store1, "book").getValue());
        assertEquals("reference", findProperty(books1.get(0), "category").getValue());
        assertEquals("red", findProperty((MetaClass) findProperty(store1, "bicycle").getValue(), "color").getValue());
    }

    @Test
    void metaClass_should_tolerate_missing_fields() {
        // 缺 bicycle.price / bicycle.count / book 数组为空 / expensive 显式 null
        String json = "{\"store\":{\"book\":[],\"bicycle\":{\"color\":\"blue\"}},\"expensive\":null}";
        MetaClass market = MetaUtil.metaClass("Market", json);

        MetaClass bicycle = (MetaClass) findProperty((MetaClass) findProperty(market, "store").getValue(), "bicycle").getValue();
        assertEquals("blue", findProperty(bicycle, "color").getValue());
        assertNull(findProperty(bicycle, "price").getValue());
        assertNull(findProperty(bicycle, "count").getValue());
        // 显式 null 字段
        assertNull(findProperty(market, "expensive").getValue());
    }

    @Test
    void metaClass_should_accept_qualified_name_with_default_fallback() {
        // 全限定名不再触发 split 正则陷阱，namespace 未命中回退 default
        MetaClass market = MetaUtil.metaClass("com.example.Market", readJson("/222.json"));
        assertEquals("Market", market.getName());
        assertEquals(10, findProperty(market, "expensive").getValue());
    }

    @Test
    void metaCollection_should_parse_array() {
        MetaCollection mc = MetaUtil.metaCollection("Market", readJson("/333.json"));
        assertEquals("Market", mc.getName());
        List<MetaClass> metas = mc.getMetas();
        assertNotNull(metas);
        assertEquals(2, metas.size());

        assertEquals(10, findProperty(metas.get(0), "expensive").getValue());
        assertEquals(9, findProperty(metas.get(1), "expensive").getValue());

        MetaClass store2 = (MetaClass) findProperty(metas.get(1), "store").getValue();
        List<MetaClass> books2 = asMetas(findProperty(store2, "book").getValue());
        assertEquals("reference3", findProperty(books2.get(0), "category").getValue());
    }

    @Test
    void metaCollection_should_reject_non_array_root() {
        assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaCollection("Market", "{\"a\":1}"),
                "顶层非数组应抛出清晰异常而非 ClassCastException");
    }

    @Test
    void metaClass_should_reject_undefined_meta_class() {
        assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass("NotExist", "{}"),
                "未定义元类应抛出清晰异常而非 NPE");
    }

    // ------------------------------------------------------------------
    // 按实体填值重载：嵌套递归（参考 handleMetaClass），3 层及以上
    // ------------------------------------------------------------------

    @Test
    void entityOverload_should_fill_three_levels_and_mark_changed_at_every_level() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        MetaUtil.metaClass(market,
                "{\"expensive\":10,\"store\":{\"bicycle\":{\"color\":\"red\",\"price\":12.5,\"count\":3}}}");

        // 第一层
        assertEquals(10, ((Number) market.get("expensive")).intValue());
        assertTrue(market.isChanged("expensive"));
        assertTrue(market.isChanged("store"));
        // 第二层
        MetaClass store = (MetaClass) market.get("store");
        assertNotNull(store);
        assertTrue(store.isChanged("bicycle"));
        assertFalse(store.isChanged("book"));
        // 第三层
        MetaClass bicycle = (MetaClass) store.get("bicycle");
        assertNotNull(bicycle);
        assertEquals("red", bicycle.get("color"));
        assertEquals(12.5, ((Number) bicycle.get("price")).doubleValue());
        assertEquals(3, ((Number) bicycle.get("count")).intValue());
        assertTrue(bicycle.isChanged("color"));
        assertTrue(bicycle.isChanged("price"));
        assertTrue(bicycle.isChanged("count"));
    }

    @Test
    void entityOverload_should_keep_untouched_nested_values_on_partial_fill() {
        MetaClass market = MetaUtil.metaClass("Market", readJson("/222.json"));
        MetaClass store = (MetaClass) market.get("store");
        MetaClass bicycle = (MetaClass) store.get("bicycle");
        market.clearChanged();
        store.clearChanged();
        bicycle.clearChanged();

        MetaUtil.metaClass(market, "{\"store\":{\"bicycle\":{\"color\":\"green\"}}}");

        // 被提到的内层字段更新并标脏，未提到的内层字段、兄弟字段、兄弟集合保持原值且不标脏
        assertEquals("green", bicycle.get("color"));
        assertTrue(bicycle.isChanged("color"));
        assertEquals(19.958876567765, ((Number) bicycle.get("price")).doubleValue());
        assertFalse(bicycle.isChanged("price"));
        assertEquals(3, ((Number) bicycle.get("count")).intValue());
        assertFalse(bicycle.isChanged("count"));

        assertTrue(store.isChanged("bicycle"));
        assertFalse(store.isChanged("book"));
        assertEquals(4, asMetas(store.get("book")).size());
        assertEquals("reference", asMetas(store.get("book")).get(0).get("category"));

        assertTrue(market.isChanged("store"));
        assertFalse(market.isChanged("expensive"));
        assertEquals(10, ((Number) market.get("expensive")).intValue());
    }

    @Test
    void entityOverload_should_fill_nested_collection_recursively() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        MetaUtil.metaClass(market,
                "{\"store\":{\"book\":[{\"title\":\"A\",\"price\":1.5},{\"title\":\"B\",\"price\":2.0}]}}");

        MetaClass store = (MetaClass) market.get("store");
        List<MetaClass> books = asMetas(store.get("book"));
        assertEquals(2, books.size());
        assertEquals("A", books.get(0).get("title"));
        assertEquals(1.5, ((Number) books.get(0).get("price")).doubleValue());
        assertNull(books.get(0).get("author"));
        assertEquals("B", books.get(1).get("title"));
        assertEquals(2.0, ((Number) books.get(1).get("price")).doubleValue());
        assertTrue(books.get(0).isChanged("title"));
        assertFalse(books.get(0).isChanged("author"));
        assertTrue(store.isChanged("book"));
        assertTrue(market.isChanged("store"));
    }

    @Test
    void entityOverload_should_report_unknown_nested_field_with_path_and_available_fields() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass(market, "{\"store\":{\"bicycle\":{\"weight\":5}}}"));
        assertTrue(error.getMessage().contains("weight"), error.getMessage());
        assertTrue(error.getMessage().contains("store.bicycle"), error.getMessage());
        assertTrue(error.getMessage().contains("color"), error.getMessage());
        // 校验失败时上层不被标脏
        assertFalse(market.hasChanges());
        assertNull(market.get("store"));
    }

    @Test
    void entityOverload_should_report_unknown_collection_element_field_with_index() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass(market, "{\"store\":{\"book\":[{\"title\":\"A\"},{\"title\":\"B\",\"isbn\":\"x\"}]}}"));
        assertTrue(error.getMessage().contains("isbn"), error.getMessage());
        assertTrue(error.getMessage().contains("store.book[1]"), error.getMessage());
        assertFalse(market.hasChanges());
    }

    @Test
    void entityOverload_should_skip_null_nested_and_ignored_top_level_fields() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        MetaUtil.metaClass(market, "{\"expensive\":5,\"store\":null}", "expensive");

        assertNull(market.get("expensive"));
        assertFalse(market.hasChanges());
    }

    @Test
    void entityOverload_should_reject_value_shape_mismatch_for_nested_fields() {
        MetaClass market = MetaUtil.metaClass("Market", "{}");

        assertThrows(IllegalArgumentException.class, () -> MetaUtil.metaClass(market, "{\"store\":\"oops\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass(market, "{\"store\":{\"book\":{\"title\":\"A\"}}}"));
        assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass(market, "{\"store\":{\"book\":[\"not-an-object\"]}}"));
        assertFalse(market.hasChanges());
    }

    @Test
    void entityOverload_should_keep_flat_entity_semantics() {
        MetaClass entity = new MetaClass();
        entity.setName("flat_order");
        MetaProperty qty = new MetaProperty();
        qty.setName("qty");
        qty.setType(Integer.class.getName());
        MetaProperty name = new MetaProperty();
        name.setName("name");
        name.setType(String.class.getName());
        MetaProperty id = new MetaProperty();
        id.setName("id");
        id.setType(Long.class.getName());
        entity.setProperties(new java.util.ArrayList<>(List.of(id, qty, name)));

        MetaUtil.metaClass(entity, "{\"id\":999,\"name\":\"苹果\",\"qty\":2,\"ignored\":null}", "id", "ignored");

        assertNull(entity.get("id"));
        assertFalse(entity.isChanged("id"));
        assertEquals("苹果", entity.get("name"));
        assertEquals(2, ((Number) entity.get("qty")).intValue());
        assertTrue(entity.isChanged("name"));
        assertTrue(entity.isChanged("qty"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> MetaUtil.metaClass(entity, "{\"nickname\":\"x\"}"));
        assertTrue(error.getMessage().contains("nickname"), error.getMessage());
        assertTrue(error.getMessage().contains("qty"), error.getMessage());
    }
}
