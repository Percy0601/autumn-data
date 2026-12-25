package xyz.wewin.autumn.data.using;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.using.demo.controller.AutumnDataController;
import xyz.wewin.autumn.data.using.demo.dto.ProductSummary;
import xyz.wewin.autumn.data.using.demo.entity.Product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 静态仓储线端到端验证（{@code @AutumnRepository} + 编译期生成的 {@code ProductRepositoryImpl}）。
 *
 * <p>两类断言都在这里：</p>
 * <ul>
 *   <li>直调控制器：CRUD、派生查询、派生排序/分页、计数、{@code @Query} 的 VO 投影与写操作；</li>
 *   <li>真实 HTTP：确认 {@code @RestController} 与 Jackson 序列化正常工作，并且实现类确实是
 *       编译期产物（{@code …ProductRepositoryImpl}，不是 {@code $Proxy}）——这一点在
 *       GraalVM Native Image 下同样成立，是 native 一等公民的判据。</li>
 * </ul>
 *
 * <p>数据隔离：类上 {@code @Transactional} 让每个用例结束后回滚（starter 的静态线复用
 * {@code DataSourceUtils} 绑定的连接，写会加入测试事务）；用例里再按唯一 sku 收尾一次，
 * 即便事务没生效也不会污染后面的用例。</p>
 *
 * <p>另外这个类**独占一个内存库**（{@code autumn-using-products}）：模块里
 * {@code @SpringBootTest} 有 MOCK 与 RANDOM_PORT 两套上下文，若共用
 * {@code jdbc:h2:mem:autumn-using-test}，第二个上下文启动时会往同一个库里再跑一遍
 * {@code spring.sql.init} 脚本，之后 {@code MetaDataControllerTest} 的「批量失败要整批回滚」
 * 会真的留下半条数据（本类出现前不会，因为只有一套上下文）。给新上下文单独开库，既复现问题隔离，
 * 也避免示例数据渗进别人的断言。</p>
 */
@SpringBootTest(classes = UsingApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "spring.datasource.url=jdbc:h2:mem:autumn-using-products;DB_CLOSE_DELAY=-1")
@Transactional
class AutumnDataControllerTest {

	@Autowired
	AutumnDataController controller;

	@Autowired
	Environment environment;

	private final HttpClient http = HttpClient.newHttpClient();

	@Test
	void wireReportsCompileTimeGeneratedImplementation() {
		var wire = this.controller.wire();

		assertThat((String) wire.get("repositoryInterface"))
				.isEqualTo("xyz.wewin.autumn.data.using.demo.repository.ProductRepository");
		assertThat((String) wire.get("implementation")).endsWith("ProductRepositoryImpl").doesNotContain("$Proxy");
		assertThat(wire.get("compileTimeGenerated")).isEqualTo(true);
		assertThat(wire.get("table")).isEqualTo("demo_product");
	}

	@Test
	void findAllReturnsSeedRowsInPrimaryKeyOrder() {
		List<Product> rows = this.controller.findAll();

		assertThat(rows).extracting(Product::getSku).containsExactly("SKU-1001", "SKU-1002", "SKU-1003");
		assertThat(rows.get(0).getPrice()).isEqualByComparingTo("399.00");
		assertThat(rows.get(0).getCreatedAt()).isNotNull();
	}

	@Test
	void pageSlicesWithTotalCount() {
		Page<Product> page = this.controller.page(0, 2);

		assertThat(page.page()).isZero();
		assertThat(page.size()).isEqualTo(2);
		assertThat(page.total()).isEqualTo(3);
		assertThat(page.content()).extracting(Product::getSku).containsExactly("SKU-1001", "SKU-1002");
		assertThat(page.totalPages()).isEqualTo(2);
	}

	@Test
	void findByIdReturnsTypedRow() {
		Product row = this.controller.findById(1L);

		assertThat(row.getSku()).isEqualTo("SKU-1001");
		assertThat(row.getStock()).isEqualTo(20);
		assertThat(row.getStatus()).isEqualTo(1);
	}

	@Test
	void findByIdMissingRowIs404() {
		assertThatThrownBy(() -> this.controller.findById(9_999L))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("no product with id 9999");
	}

	@Test
	void derivedQueryByUniqueKey() {
		assertThat(this.controller.findBySku("SKU-1002").getName()).isEqualTo("人体工学鼠标");
	}

	@Test
	void derivedQuerySortsByPriceDesc() {
		List<Product> rows = this.controller.findByStatus(1);

		assertThat(rows).extracting(Product::getSku).containsExactly("SKU-1001", "SKU-1002");
		assertThat(rows).extracting(Product::getPrice).containsExactly(new BigDecimal("399.00"), new BigDecimal("199.00"));
	}

	@Test
	void derivedQueryPagesWithCount() {
		Page<Product> page = this.controller.pageByStatus(1, 0, 1);

		assertThat(page.total()).isEqualTo(2);
		assertThat(page.content()).singleElement()
				.satisfies(row -> assertThat(row.getSku()).isEqualTo("SKU-1001"));
	}

	@Test
	void countsByDerivedQuery() {
		assertThat(this.controller.count(1)).containsEntry("count", 2L);
		assertThat(this.controller.count(0)).containsEntry("count", 1L);
	}

	@Test
	void queryAnnotationProjectsIntoRecordVo() {
		List<ProductSummary> summaries = this.controller.summaries(1);

		assertThat(summaries).hasSize(2);
		assertThat(summaries.get(0)).isEqualTo(new ProductSummary("SKU-1001", "机械键盘", new BigDecimal("399.00")));
		assertThat(summaries.get(1).sku()).isEqualTo("SKU-1002");
	}

	@Test
	void saveBackfillsGeneratedKeyAndDefaults() {
		Product draft = new Product();
		draft.setSku("SKU-T-SAVE");
		draft.setName("测试商品");

		try {
			Product saved = this.controller.save(draft);

			assertThat(saved.getId()).isNotNull().isGreaterThanOrEqualTo(100L);
			assertThat(saved.getCreatedAt()).isNotNull();
			assertThat(saved.getStatus()).isEqualTo(1);
			assertThat(saved.getStock()).isZero();
			assertThat(saved.getPrice()).isEqualByComparingTo("0");
			assertThat(this.controller.findById(saved.getId()).getSku()).isEqualTo("SKU-T-SAVE");
		}
		finally {
			this.controller.deleteBySku("SKU-T-SAVE");
		}
	}

	@Test
	void updateOverwritesWholeRow() {
		Product replacement = new Product();
		replacement.setSku("SKU-1003");
		replacement.setName("显示器支架 Pro");
		replacement.setPrice(new BigDecimal("159.00"));
		replacement.setStock(5);
		replacement.setStatus(1);

		Product updated = this.controller.update(3L, replacement);

		assertThat(updated.getId()).isEqualTo(3L);
		assertThat(this.controller.findById(3L).getName()).isEqualTo("显示器支架 Pro");
		assertThat(this.controller.findById(3L).getStatus()).isEqualTo(1);
	}

	@Test
	void queryAnnotationUpdateChangesStockInOneStatement() {
		int before = this.controller.findById(1L).getStock();

		var result = this.controller.addStock(1L, 5);

		assertThat(result.get("updated")).isEqualTo(1);
		assertThat(this.controller.findById(1L).getStock()).isEqualTo(before + 5);
	}

	@Test
	void deleteByIdAndBySkuReportAffectedRows() {
		Product draft = new Product();
		draft.setSku("SKU-T-DELETE");
		draft.setName("待删商品");
		Product saved = this.controller.save(draft);

		var deletedById = this.controller.delete(saved.getId());
		assertThat(deletedById.get("existed")).isEqualTo(true);
		assertThatThrownBy(() -> this.controller.findById(saved.getId()))
				.isInstanceOf(ResponseStatusException.class);

		var deletedBySku = this.controller.deleteBySku("SKU-1003");
		assertThat(deletedBySku.get("deleted")).isEqualTo(1L);
	}

	@Test
	void httpEndpointsServeStaticLine() {
		String wire = this.call("/products/wire", 200);
		assertThat(JsonPath.<Boolean>read(wire, "$.compileTimeGenerated")).isEqualTo(true);
		assertThat(JsonPath.<String>read(wire, "$.implementation")).endsWith("ProductRepositoryImpl");

		String one = this.call("/products/1", 200);
		assertThat(JsonPath.<String>read(one, "$.sku")).isEqualTo("SKU-1001");
		assertThat(JsonPath.<Double>read(one, "$.price")).isEqualTo(399.00);

		String summaries = this.call("/products/summaries?status=1", 200);
		assertThat(JsonPath.<List<String>>read(summaries, "$[*].sku")).containsExactly("SKU-1001", "SKU-1002");
	}

	private String call(String path, int expectedStatus) {
		int port = this.environment.getRequiredProperty("local.server.port", Integer.class);
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
		try {
			HttpResponse<String> response = this.http.send(request, BodyHandlers.ofString());
			assertThat(response.statusCode()).as("HTTP %s -> %s", path, response.body()).isEqualTo(expectedStatus);
			return response.body();
		}
		catch (Exception ex) {
			throw new IllegalStateException("HTTP " + path + " failed", ex);
		}
	}
}
