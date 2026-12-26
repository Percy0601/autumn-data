package xyz.wewin.autumn.data.using;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import xyz.wewin.autumn.data.using.demo.repository.DemoCustomerRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 聚合保存 / 级联查询的 HTTP 端到端验证：直接请求 {@code /customers/*}，
 * 确认 JSON 绑定、根与子行主键回填、第二条语句装配子行、级联删除与编译期实现类名。
 */
@SpringBootTest(classes = UsingApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DemoCustomerControllerTest {

	@Autowired
	private DemoCustomerRepository repository;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Environment environment;

	@Autowired
	private ObjectMapper mapper;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void cleanUp() {
		this.repository.deleteAll();
	}

	@Test
	void wireReportsCompiledImplementation() throws Exception {
		String body = get("/customers/wire", 200);
		assertThat(body).contains("DemoCustomerRepositoryImpl").contains("\"compileTimeGenerated\":true");
	}

	@Test
	void postAggregateThenGetLoadsChildren() throws Exception {
		String created = send("POST", "/customers", """
				{"name":"ACME","orders":[
				  {"itemName":"键盘","quantity":2},
				  {"itemName":"显示器","quantity":1}
				]}
				""");
		JsonNode root = this.mapper.readTree(created);
		long id = root.get("id").asLong();
		assertThat(root.get("name").asText()).isEqualTo("ACME");
		assertThat(root.get("orders")).hasSize(2);
		assertThat(root.get("orders").get(0).get("id").asLong()).isPositive();
		assertThat(root.get("orders").get(0).get("customerId").asLong()).isEqualTo(id);

		String loaded = get("/customers/" + id, 200);
		JsonNode customer = this.mapper.readTree(loaded);
		assertThat(customer.get("name").asText()).isEqualTo("ACME");
		assertThat(customer.get("orders")).extracting(node -> node.get("itemName").asText())
				.containsExactly("键盘", "显示器");
		assertThat(customer.get("orders")).extracting(node -> node.get("quantity").asInt())
				.containsExactly(2, 1);

		String all = get("/customers", 200);
		assertThat(this.mapper.readTree(all)).hasSize(1);
	}

	@Test
	void saveActionCreatesAndUpdatesAggregate() throws Exception {
		JsonNode created = this.mapper.readTree(send("POST", "/customers/save", """
				{"name":"ACME","orders":[{"itemName":"键盘","quantity":2}]}
				"""));
		long id = created.get("id").asLong();
		long orderId = created.get("orders").get(0).get("id").asLong();

		JsonNode updated = this.mapper.readTree(send("POST", "/customers/save", """
				{"id":%d,"name":"ACME-2","orders":[{"id":%d,"itemName":"键盘","quantity":5}]}
				""".formatted(id, orderId)));
		assertThat(updated.get("id").asLong()).isEqualTo(id);
		assertThat(updated.get("name").asText()).isEqualTo("ACME-2");
		assertThat(updated.get("orders").get(0).get("id").asLong()).isEqualTo(orderId);
		assertThat(updated.get("orders").get(0).get("quantity").asInt()).isEqualTo(5);
	}

	@Test
	void updateActionReplacesChildrenAndRequiresId() throws Exception {
		send("POST", "/customers/update", "{\"name\":\"ACME\"}", 400);

		JsonNode created = this.mapper.readTree(send("POST", "/customers/save", """
				{"name":"ACME","orders":[{"itemName":"键盘","quantity":2}]}
				"""));
		long id = created.get("id").asLong();

		JsonNode updated = this.mapper.readTree(send("POST", "/customers/update", """
				{"id":%d,"name":"ACME-2","orders":[{"itemName":"鼠标","quantity":3}]}
				""".formatted(id)));
		assertThat(updated.get("name").asText()).isEqualTo("ACME-2");
		assertThat(updated.get("orders")).extracting(node -> node.get("itemName").asText())
				.containsExactly("鼠标");
		JsonNode reloaded = this.mapper.readTree(get("/customers/" + id, 200));
		assertThat(reloaded.get("orders")).extracting(node -> node.get("itemName").asText())
				.containsExactly("鼠标");
	}

	@Test
	void putReplacesChildRowsAndKeepsTheirIds() throws Exception {
		JsonNode created = this.mapper.readTree(send("POST", "/customers", """
				{"name":"ACME","orders":[
				  {"itemName":"键盘","quantity":2},
				  {"itemName":"显示器","quantity":1}
				]}
				"""));
		long id = created.get("id").asLong();
		long keptOrderId = created.get("orders").get(0).get("id").asLong();

		String updated = send("PUT", "/customers/" + id, """
				{"name":"ACME-2","orders":[
				  {"id":%d,"itemName":"键盘","quantity":5},
				  {"itemName":"鼠标","quantity":3}
				]}
				""".formatted(keptOrderId));
		JsonNode root = this.mapper.readTree(updated);
		assertThat(root.get("id").asLong()).isEqualTo(id);
		assertThat(root.get("name").asText()).isEqualTo("ACME-2");
		assertThat(root.get("orders")).extracting(node -> node.get("itemName").asText())
				.containsExactly("键盘", "鼠标");
		// 集合里带回 id 的子行显式主键重插，主键不变
		assertThat(root.get("orders").get(0).get("id").asLong()).isEqualTo(keptOrderId);
		assertThat(root.get("orders").get(0).get("quantity").asInt()).isEqualTo(5);

		JsonNode reloaded = this.mapper.readTree(get("/customers/" + id, 200));
		assertThat(reloaded.get("orders")).extracting(node -> node.get("itemName").asText())
				.containsExactly("键盘", "鼠标");
	}

	@Test
	void putWithExplicitNullOrdersLeavesChildrenUntouched() throws Exception {
		JsonNode created = this.mapper.readTree(send("POST", "/customers", """
				{"name":"ACME","orders":[{"itemName":"键盘","quantity":2}]}
				"""));
		long id = created.get("id").asLong();
		long orderId = created.get("orders").get(0).get("id").asLong();

		// 实体上 orders 默认初始化为空列表：JSON 省略 orders 会变成空集合（删光子行），
		// 只想改根字段必须显式传 null。
		String updated = send("PUT", "/customers/" + id,
				"{\"name\":\"ACME-renamed\",\"orders\":null}");
		assertThat(this.mapper.readTree(updated).get("orders").isNull()).isTrue();

		JsonNode reloaded = this.mapper.readTree(get("/customers/" + id, 200));
		assertThat(reloaded.get("name").asText()).isEqualTo("ACME-renamed");
		assertThat(reloaded.get("orders")).hasSize(1);
		assertThat(reloaded.get("orders").get(0).get("id").asLong()).isEqualTo(orderId);
	}

	@Test
	void deleteByIdRemovesChildrenFirst() throws Exception {
		JsonNode created = this.mapper.readTree(send("POST", "/customers", """
				{"name":"ACME","orders":[{"itemName":"键盘","quantity":2}]}
				"""));
		long id = created.get("id").asLong();

		String deleted = send("DELETE", "/customers/" + id, null);
		assertThat(deleted).contains("\"existed\":true").contains("\"remaining\":0");
		get("/customers/" + id, 404);
		Long children = this.jdbc.queryForObject("SELECT COUNT(*) FROM demo_customer_order", Long.class);
		assertThat(children).isZero();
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
