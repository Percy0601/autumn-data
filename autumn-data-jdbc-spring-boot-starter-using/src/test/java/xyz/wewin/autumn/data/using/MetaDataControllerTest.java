package xyz.wewin.autumn.data.using;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.using.demo.controller.MetaDataController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code MetaDataController} 端到端验证：表结构快照（schema）、条件查询（rows）、按主键取一行
 * （类型化 getter）、新增（save）与部分更新（update），这里同时验证直接调用与真实 HTTP 序列化，
 * 确认 @RestController 正常工作。
 */
@SpringBootTest(classes = UsingApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MetaDataControllerTest {

	@Autowired
	MetaDataController controller;

	@Autowired
	Environment environment;

	private final HttpClient http = HttpClient.newHttpClient();

	@Test
	void schemaDescribesTheDemoTable() {
		Map<String, Object> schema = this.controller.schema(null);

		assertThat(schema.get("table")).isEqualTo("meta_student");
		assertThat(schema.get("columnCount")).isEqualTo(5);
		assertThat(schema.get("primaryKeys")).isEqualTo(List.of("id"));
		assertThat(schema.get("entityClass")).isEqualTo(MetaClass.class.getName());
		assertThat(schema.get("unifiedMetaClass")).isEqualTo(true);

		List<Map<String, Object>> columns = columnsOf(schema);
		assertThat(columns).extracting(column -> column.get("name"))
				.containsExactly("id", "name", "amount", "qty", "created_at");
		assertThat(columns.get(0)).containsEntry("primaryKey", true).containsEntry("autoIncrement", true);
		assertThat(columns.get(2)).containsEntry("javaType", BigDecimal.class.getName())
				.containsEntry("sqlType", "DECIMAL").containsEntry("nullable", true);
		assertThat(columns.get(1)).containsEntry("nullable", false);
	}

	@Test
	void schemaAcceptsAnyTableAndIgnoresCase() {
		Map<String, Object> schema = this.controller.schema("  META_STUDENT ");

		assertThat(schema.get("table")).isEqualTo("meta_student");
		assertThat(columnsOf(schema)).hasSize(5);
	}

	@Test
	void schemaRejectsUnknownTable() {
		assertThatThrownBy(() -> this.controller.schema("meta_not_exists"))
				.hasMessageContaining("meta_not_exists");
	}

	@Test
	void findRowsAppliesEqualityConditions() {
		Map<String, Object> result = this.controller.findRows(Map.of("name", "张三"));

		assertThat(result.get("table")).isEqualTo("meta_student");
		assertThat(result.get("conditions")).isEqualTo(Map.of("name", "张三"));
		assertThat(result.get("total")).isEqualTo(1L);
		assertThat(rowsOf(result)).singleElement()
				.satisfies(row -> assertThat(row.getString("name")).isEqualTo("张三"));
	}

	@Test
	void findRowsConvertsStringValuesToColumnTypes() {
		Map<String, Object> result = this.controller.findRows(Map.of("qty", "4", "amount", "92.00"));

		assertThat(result.get("total")).isEqualTo(1L);
		assertThat(rowsOf(result)).singleElement()
				.satisfies(row -> assertThat(row.getString("name")).isEqualTo("李四"));
	}

	@Test
	void findRowsWithoutConditionsPagesByPrimaryKey() {
		Map<String, Object> result = this.controller.findRows(Map.of("page", "1", "size", "1"));

		assertThat(result.get("page")).isEqualTo(1);
		assertThat(result.get("size")).isEqualTo(1);
		// 同一个上下文里的新增用例会往这张表里插行，这里只断言分页不变量与主键顺序
		assertThat((Long) result.get("total")).isGreaterThanOrEqualTo(2L);
		assertThat(result.get("totalPages")).isEqualTo(((Long) result.get("total")).intValue());
		assertThat(rowsOf(result)).singleElement()
				.satisfies(row -> assertThat(row.getString("name")).isEqualTo("李四"));
	}

	@Test
	void findRowsTreatsBlankValueAsNoCondition() {
		Map<String, Object> result = this.controller.findRows(Map.of("name", " "));

		assertThat(result.get("conditions")).isEqualTo(Map.of());
		assertThat((Long) result.get("total")).isGreaterThanOrEqualTo(2L);
	}

	@Test
	void findRowsRejectsUnknownColumn() {
		assertThatThrownBy(() -> this.controller.findRows(Map.of("nickname", "张三")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unknown column 'nickname'")
				.hasMessageContaining("meta_student");
	}

	@Test
	void findByIdReturnsTypedMetaClass() {
		MetaClass row = this.controller.findById(1L);

		assertThat(row.getName()).isEqualToIgnoringCase("meta_student");
		assertThat(row.getString("name")).isEqualTo("张三");
		assertThat(row.getBigDecimal("amount")).isEqualByComparingTo("88.50");
		assertThat(row.getInt("qty")).isEqualTo(3);
		assertThat(row.get("id")).isNotNull();
	}

	@Test
	void missingRowIsReported() {
		assertThatThrownBy(() -> this.controller.findById(9999L))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("no row with id 9999");
	}

	@Test
	void saveWritesOnlySentColumnsAndBackfillsGeneratedKey() {
		MetaClass saved = this.controller.save(null,
				"{\"id\":null,\"name\":\"王五\",\"amount\":\"12.30\",\"qty\":1}");

		assertThat(saved.getLong("id")).isNotNull().isGreaterThanOrEqualTo(100L);
		assertThat(saved.getString("name")).isEqualTo("王五");
		assertThat(saved.getBigDecimal("amount")).isEqualByComparingTo("12.30");
		assertThat(saved.getInt("qty")).isEqualTo(1);
		assertThat(saved.get("created_at")).as("没写进请求体的列交给库默认值").isNull();

		MetaClass read = this.controller.findById(saved.getLong("id"));
		assertThat(read.getString("name")).isEqualTo("王五");
		assertThat(read.getBigDecimal("amount")).isEqualByComparingTo("12.30");
	}

	@Test
	void saveRejectsUnknownField() {
		assertThatThrownBy(() -> this.controller.save(null, "{\"nickname\":\"张三\"}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("nickname")
				.hasMessageContaining("created_at");
	}

	@Test
	void updateWritesOnlySentColumns() {
		MetaClass created = this.controller.save(null, student("赵六", "5.00", 2));

		Map<String, Object> result = this.controller.update(String.valueOf(created.getLong("id")), null,
				"{\"qty\":9}");

		assertThat(result.get("updated")).isEqualTo(1);
		MetaClass row = rowOf(result);
		assertThat(row.getInt("qty")).isEqualTo(9);
		assertThat(row.getString("name")).as("体里没提的列保持库里原值").isEqualTo("赵六");
		assertThat(row.getBigDecimal("amount")).isEqualByComparingTo("5.00");
	}

	@Test
	void updateIgnoresPrimaryKeyInBody() {
		MetaClass created = this.controller.save(null, student("钱七", "6.00", 1));

		Map<String, Object> result = this.controller.update(String.valueOf(created.getLong("id")), null,
				"{\"id\":9999,\"qty\":7}");

		assertThat(result.get("updated")).isEqualTo(1);
		assertThat(rowOf(result).getLong("id")).isEqualTo(created.getLong("id"));
		assertThat(rowOf(result).getInt("qty")).isEqualTo(7);
	}

	@Test
	void updateWithoutColumnsIsRejected() {
		MetaClass created = this.controller.save(null, student("孙八", "7.00", 1));

		assertThatThrownBy(() -> this.controller.update(String.valueOf(created.getLong("id")), null, "{}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("nothing to update");
	}

	@Test
	void updateWithOnlyNullValueIsRejected() {
		MetaClass created = this.controller.save(null, student("吴十", "7.50", 1));

		// null 等于「这个字段没提供」，不标脏，因此不构成一次更新
		assertThatThrownBy(
				() -> this.controller.update(String.valueOf(created.getLong("id")), null, "{\"amount\":null}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("nothing to update");
	}

	@Test
	void updateUnknownRowReportsZeroAndNoRow() {
		Map<String, Object> result = this.controller.update("9999", null, "{\"qty\":1}");

		assertThat(result.get("updated")).isEqualTo(0);
		assertThat(result.get("row")).isNull();
	}

	@Test
	void saveAllCommitsEveryRowInOneTransaction() {
		Map<String, Object> result = this.controller.saveAll(null,
				"[{\"name\":\"批量甲\",\"amount\":\"1.10\",\"qty\":1},{\"name\":\"批量乙\",\"amount\":\"2.20\",\"qty\":2}]");

		assertThat(result.get("table")).isEqualTo("meta_student");
		assertThat(result.get("saved")).isEqualTo(2);
		assertThat(rowsOf(result)).extracting(row -> row.getString("name")).containsExactly("批量甲", "批量乙");
		assertThat(rowsOf(result)).allSatisfy(row -> assertThat(row.getLong("id")).isNotNull());
		assertThat(this.controller.findRows(Map.of("name", "批量甲")).get("total")).isEqualTo(1L);
		assertThat(this.controller.findRows(Map.of("name", "批量乙")).get("total")).isEqualTo(1L);
	}

	@Test
	void saveAllRollsBackEveryRowWhenOneRowFails() {
		// 第二行缺必填列 name，落库时违反 NOT NULL；第一行已经插入，也必须跟着回滚
		assertThatThrownBy(() -> this.controller.saveAll(null,
				"[{\"name\":\"回滚甲\",\"amount\":\"1.00\",\"qty\":1},{\"amount\":\"2.00\",\"qty\":2}]"))
				.isInstanceOf(RuntimeException.class);

		assertThat(this.controller.findRows(Map.of("name", "回滚甲")).get("total")).isEqualTo(0L);
	}

	@Test
	void saveAllRejectsNonArrayListOrEmptyArray() {
		assertThatThrownBy(() -> this.controller.saveAll(null, "{\"name\":\"单对象\"}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("non-empty JSON array");
		assertThatThrownBy(() -> this.controller.saveAll(null, "[]"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("non-empty JSON array");
	}

	@Test
	void httpBatchSaveRollsBackOnFailureAndCommitsOnSuccess() throws Exception {
		send("POST", "/metadata/rows/batch",
				"[{\"name\":\"HTTP回滚甲\",\"amount\":\"1.00\",\"qty\":1},{\"name\":\"HTTP回滚乙\",\"amount\":\"2.00\",\"qty\":2},{\"amount\":\"3.00\"}]",
				500);
		assertThat(this.controller.findRows(Map.of("name", "HTTP回滚甲")).get("total")).isEqualTo(0L);
		assertThat(this.controller.findRows(Map.of("name", "HTTP回滚乙")).get("total")).isEqualTo(0L);

		String body = send("POST", "/metadata/rows/batch",
				"[{\"name\":\"HTTP提交甲\",\"amount\":\"4.00\",\"qty\":4},{\"name\":\"HTTP提交乙\",\"amount\":\"5.00\",\"qty\":5}]");
		assertThat(body).contains("\"saved\":2").contains("HTTP提交甲").contains("HTTP提交乙");
		assertThat(this.controller.findRows(Map.of("name", "HTTP提交甲")).get("total")).isEqualTo(1L);
		assertThat(this.controller.findRows(Map.of("name", "HTTP提交乙")).get("total")).isEqualTo(1L);
	}

	@Test
	void httpEndpointIsReachableAndSerializes() throws Exception {
		String body = get("/meta-data/rows/1", 200);
		assertThat(body).contains("张三").containsIgnoringCase("meta_student");
	}

	@Test
	void httpSchemaEndpointWorksOnBothPaths() throws Exception {
		assertThat(get("/metadata/schema", 200))
				.contains("\"table\":\"meta_student\"")
				.contains("\"columnCount\":5")
				.contains("created_at");
		assertThat(get("/meta-data/schema?table=meta_student", 200))
				.contains("\"unifiedMetaClass\":true");
	}

	@Test
	void httpQueryRowSaveAndUpdateWork() throws Exception {
		String queried = get("/metadata/rows?qty=3", 200);
		assertThat(queried).contains("\"total\":1").contains("张三");

		String created = send("POST", "/metadata/rows", "{\"name\":\"周九\",\"amount\":\"8.80\",\"id\":null}");
		assertThat(created).contains("周九");
		long id = rowsOf(this.controller.findRows(Map.of("name", "周九"))).get(0).getLong("id");

		String updated = send("PUT", "/metadata/rows/" + id, "{\"qty\":6}");
		assertThat(updated).contains("\"updated\":1").contains("周九");

		assertThat(send("PATCH", "/metadata/rows/" + id, "{\"qty\":5}", 200)).contains("\"updated\":1");
		assertThat(rowsOf(this.controller.findRows(Map.of("name", "周九"))).get(0).getInt("qty")).isEqualTo(5);
	}

	@Test
	void httpUnknownQueryColumnIsRejected() throws Exception {
		// 列名写错直接报错，不会静默返回全表；消息在控制器抛出的 IllegalArgumentException 上
		// （这两个端点没有全局异常映射，容器按默认行为返回 500）
		send("GET", "/metadata/rows?nickname=x", null, 500);
	}

	@Test
	void searchAppliesNestedCriteriaAndPaging() {
		String body = """
				{
				  "where": {"and": [
				    {"field": "qty", "op": "ge", "value": 2},
				    {"or": [
				      {"field": "name", "op": "like", "value": "张"},
				      {"field": "amount", "op": "gt", "value": 91}
				    ]}
				  ]},
				  "orderBy": [{"field": "qty", "desc": true}],
				  "page": 0, "size": 10
				}
				""";

		Map<String, Object> result = this.controller.search(body);

		assertThat(result.get("table")).isEqualTo("meta_student");
		assertThat((String) result.get("sql"))
				.containsIgnoringCase("WHERE \"qty\" >= ? AND (\"name\" LIKE ? OR \"amount\" > ?)");
		assertThat((List<Object>) result.get("args")).containsExactly(2, "%张%", 91);
		assertThat(result.get("total")).isEqualTo(2L);
		assertThat(rowsOf(result)).extracting(row -> row.getString("name")).containsExactly("李四", "张三");
	}

	@Test
	void searchSupportsEqDefaultBetweenNotInAndNotTo() {
		this.controller.save(null, student("测试甲", "10.00", 5));
		this.controller.save(null, student("测试乙", "20.00", 6));
		this.controller.save(null, student("测试丙", "30.00", 7));

		String body = """
				{"where": {"and": [
				  {"field": "name", "op": "like", "value": "测试"},
				  {"field": "qty", "op": "between", "value": [5, 7]},
				  {"not": {"field": "name", "op": "in", "value": ["测试乙"]}},
				  {"field": "qty", "op": "ne", "value": 7}
				]}, "orderBy": [{"field": "qty", "desc": true}]}
				""";

		Map<String, Object> result = this.controller.search(body);

		assertThat(rowsOf(result)).extracting(row -> row.getString("name")).containsExactly("测试甲");

		// 省略 op 时按 eq 处理
		Map<String, Object> eq = this.controller.search("{\"where\": {\"field\": \"name\", \"value\": \"张三\"}}");
		assertThat(eq.get("total")).isEqualTo(1L);
		assertThat(rowsOf(eq)).extracting(row -> row.getString("name")).containsExactly("张三");
	}

	@Test
	void searchRejectsMalformedCriteria() {
		assertThatThrownBy(() -> this.controller.search(
				"{\"where\": {\"field\": \"nickname\", \"value\": \"x\"}}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unknown column 'nickname'");
		assertThatThrownBy(() -> this.controller.search("{\"where\": {\"and\": []}}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("must not be empty");
		assertThatThrownBy(() -> this.controller.search(
				"{\"where\": {\"field\": \"qty\", \"op\": \"regex\", \"value\": \"x\"}}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unknown op 'regex'");
		assertThatThrownBy(() -> this.controller.search(
				"{\"where\": {\"field\": \"qty\", \"op\": \"between\", \"value\": [1]}}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("exactly two values");
	}

	@Test
	void httpSearchEndpointAppliesCriteriaJson() throws Exception {
		String body = send("POST", "/metadata/rows/search", """
				{"where": {"and": [
				  {"field": "qty", "op": "ge", "value": 2},
				  {"field": "name", "op": "like", "value": "张"}
				]}, "orderBy": [{"field": "qty", "desc": false}]}
				""");

		assertThat(body).contains("\"total\":1").contains("张三").contains("\"sql\":");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> columnsOf(Map<String, Object> schema) {
		return (List<Map<String, Object>>) schema.get("columns");
	}

	@SuppressWarnings("unchecked")
	private static List<MetaClass> rowsOf(Map<String, Object> result) {
		return (List<MetaClass>) result.get("rows");
	}

	private static MetaClass rowOf(Map<String, Object> result) {
		return (MetaClass) result.get("row");
	}

	private static String student(String name, String amount, int qty) {
		return "{\"name\":\"" + name + "\",\"amount\":\"" + amount + "\",\"qty\":" + qty + "}";
	}

	private String get(String path, int expectedStatus) throws Exception {
		return send("GET", path, null, expectedStatus);
	}

	private String send(String method, String path, String body) throws Exception {
		return send(method, path, body, 200);
	}

	private String send(String method, String path, String body, int expectedStatus) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path))
				.header("Accept", "application/json");
		builder = body == null
				? builder.method(method, HttpRequest.BodyPublishers.noBody())
				: builder.header("Content-Type", "application/json")
						.method(method, HttpRequest.BodyPublishers.ofString(body));
		HttpResponse<String> response = this.http.send(builder.build(), BodyHandlers.ofString());
		assertThat(response.statusCode()).as(method + " " + path + " -> " + response.body())
				.isEqualTo(expectedStatus);
		return response.body();
	}

	private String baseUrl() {
		return "http://localhost:" + this.environment.getProperty("local.server.port");
	}
}
