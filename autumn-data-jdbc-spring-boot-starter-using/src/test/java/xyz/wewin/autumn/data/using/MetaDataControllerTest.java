package xyz.wewin.autumn.data.using;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.using.demo.controller.MetaDataController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code MetaDataController} 精简版端到端验证：控制器只保留按主键取一行（类型化 getter 演示），
 * 这里同时验证直接调用与真实 HTTP 序列化，确认 @RestController 正常工作。
 */
@SpringBootTest(classes = UsingApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MetaDataControllerTest {

	@Autowired
	MetaDataController controller;

	@Autowired
	Environment environment;

	private final HttpClient http = HttpClient.newHttpClient();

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
	void httpEndpointIsReachableAndSerializes() throws Exception {
		String body = get("/meta-data/rows/1", 200);
		assertThat(body).contains("张三").containsIgnoringCase("meta_student");
	}

	private String get(String path, int expectedStatus) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
				.header("Accept", "application/json").GET().build();
		HttpResponse<String> response = this.http.send(request, BodyHandlers.ofString());
		assertThat(response.statusCode()).as("GET " + path + " -> " + response.body())
				.isEqualTo(expectedStatus);
		return response.body();
	}

	private String baseUrl() {
		return "http://localhost:" + this.environment.getProperty("local.server.port");
	}
}
