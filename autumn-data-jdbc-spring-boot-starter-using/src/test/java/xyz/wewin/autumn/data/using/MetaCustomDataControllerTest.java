package xyz.wewin.autumn.data.using;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import xyz.wewin.autumn.data.using.demo.controller.MetaCustomDataController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MetaCustomDataController} 端到端验证：XML 文件驱动的自定义查询（不挂表）从 HTTP 入口
 * 列出语句、按 MetaCriteria 条件树做 list / count / page 查询，以及错误提示。
 */
@SpringBootTest(classes = UsingApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MetaCustomDataControllerTest {

	private static final String REPORT = "custom_student_report.xml";

	@Autowired
	MetaCustomDataController controller;

	@Autowired
	Environment environment;

	private final HttpClient http = HttpClient.newHttpClient();

	@Test
	void statementsEndpointListsSelectIds() {
		String body = this.call("GET", "/metadata/custom/statements?file=" + REPORT, null, 200);

		assertThat(JsonPath.<String>read(body, "$.file")).isEqualTo(REPORT);
		assertThat(JsonPath.<List<String>>read(body, "$.available")).contains("students", "studentCount");
	}

	@Test
	void listQueryAcceptsCriteriaTreeAndOrderBy() {
		String body = this.call("POST", "/metadata/custom/query", """
				{
				  "file": "custom_student_report.xml",
				  "id": "students",
				  "where": {"and": [
				    {"field": "name", "op": "like", "value": "张"},
				    {"field": "amount", "op": "between", "value": [80, 90]},
				    {"field": "id", "op": "in", "value": [1, 2, 3]},
				    {"not": {"field": "id", "op": "eq", "value": 2}}
				  ]},
				  "orderBy": [{"field": "amount", "desc": true}]
				}
				""", 200);

		assertThat(JsonPath.<String>read(body, "$.mode")).isEqualTo("list");
		assertThat(JsonPath.<String>read(body, "$.sql"))
				.contains("WHERE (name LIKE ? AND amount BETWEEN ? AND ? AND id IN (?, ?, ?) AND NOT (id = ?))")
				.contains("ORDER BY amount DESC");
		assertThat(JsonPath.<List<Object>>read(body, "$.args"))
				.containsExactly("%张%", 80, 90, 1, 2, 3, 2);
		List<Map<String, Object>> rows = JsonPath.read(body, "$.rows");
		assertThat(rows).hasSize(1);
		assertThat(property(rows.get(0), "NAME")).isEqualTo("张三");
		assertThat(property(rows.get(0), "AMOUNT")).isEqualTo(88.5);
	}

	@Test
	void countAndPageModesWork() {
		String count = this.call("POST", "/metadata/custom/query", """
				{"file": "custom_student_report.xml", "id": "studentCount", "mode": "count",
				 "where": {"field": "id", "op": "in", "value": [1, 2]}}
				""", 200);
		assertThat(JsonPath.<Number>read(count, "$.count").intValue()).isEqualTo(2);

		String page = this.call("POST", "/metadata/custom/query", """
				{"file": "custom_student_report.xml", "id": "students",
				 "where": {"field": "id", "op": "in", "value": [1, 2]},
				 "orderBy": [{"field": "id"}], "page": 0, "size": 1}
				""", 200);
		assertThat(JsonPath.<String>read(page, "$.mode")).isEqualTo("page");
		assertThat(JsonPath.<Number>read(page, "$.total").intValue()).isEqualTo(2);
		assertThat(JsonPath.<Number>read(page, "$.totalPages").intValue()).isEqualTo(2);
		List<Map<String, Object>> rows = JsonPath.read(page, "$.rows");
		assertThat(rows).hasSize(1);
		assertThat(property(rows.get(0), "ID")).isEqualTo(1);
	}

	/** {@code where} 传空对象 / 空数组等价于「不带条件」：以前会报 condition node must be non-empty 而 500。 */
	@Test
	void emptyWhereObjectMeansNoCondition() {
		String emptyObject = this.call("POST", "/metadata/custom/query", """
				{"file": "custom_student_report.xml", "id": "students", "where": {}}
				""", 200);
		assertThat(JsonPath.<String>read(emptyObject, "$.mode")).isEqualTo("list");
		assertThat(JsonPath.<String>read(emptyObject, "$.sql")).doesNotContain("WHERE");

		String emptyArray = this.call("POST", "/metadata/custom/query", """
				{"file": "custom_student_report.xml", "id": "students",
				 "where": [], "orderBy": [{"field": "amount", "desc": true}]}
				""", 200);
		assertThat(JsonPath.<String>read(emptyArray, "$.sql")).doesNotContain("WHERE").contains("ORDER BY amount DESC");
	}

	@Test
	void typedVoQueryMapsToRequestedClass() {
		String body = this.call("POST", "/metadata/custom/query", """
				{"file": "custom_student_report.xml", "id": "studentStatsVo",
				 "type": "xyz.wewin.autumn.data.using.demo.dto.CourseStat",
				 "where": {"field": "id", "op": "eq", "value": 1},
				 "orderBy": [{"field": "id"}]}
				""", 200);

		assertThat(JsonPath.<String>read(body, "$.type"))
				.isEqualTo("xyz.wewin.autumn.data.using.demo.dto.CourseStat");
		List<Map<String, Object>> rows = JsonPath.read(body, "$.rows");
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0)).containsEntry("courseNo", "张三").containsEntry("enrolled", 3);
	}

	@Test
	void missingFileOrIdIsRejected() {
		assertThatThrownBy(() -> this.controller.query("{\"id\":\"students\"}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("'file' is required");
		assertThatThrownBy(() -> this.controller.query("{\"file\":\"" + REPORT + "\"}"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("'id' is required");
	}

	@Test
	void criteriaWithoutPlaceholderIsReported() {
		assertThatThrownBy(() -> this.controller.query("""
				{"file": "custom_plain.xml", "id": "allStudents",
				 "where": {"field": "name", "op": "eq", "value": "张三"}}
				"""))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("does not declare ${criteria}");
	}

	private String call(String method, String path, String body, int expectedStatus) {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path));
		if (body == null) {
			builder.method(method, HttpRequest.BodyPublishers.noBody());
		}
		else {
			builder.header("Content-Type", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(body));
		}
		HttpResponse<String> response;
		try {
			response = this.http.send(builder.build(), BodyHandlers.ofString());
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
		assertThat(response.statusCode()).as(method + " " + path + " -> " + response.body())
				.isEqualTo(expectedStatus);
		return response.body();
	}

	/** 动态 MetaClass 序列化后是 {metaType, properties:[{name,value,...}]}，按属性名取值。 */
	private static Object property(Map<String, Object> row, String name) {
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> properties = (List<Map<String, Object>>) row.get("properties");
		return properties.stream().filter(item -> name.equals(item.get("name")))
				.map(item -> item.get("value")).findFirst().orElse(null);
	}

	private String baseUrl() {
		return "http://localhost:" + this.environment.getProperty("local.server.port");
	}

}