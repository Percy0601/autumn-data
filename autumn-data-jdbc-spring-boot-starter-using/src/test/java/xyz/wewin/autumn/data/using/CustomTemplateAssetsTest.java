package xyz.wewin.autumn.data.using;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import xyz.wewin.autumn.data.using.demo.controller.MetaCustomDataController;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自定义资产的「模板可用性」守门测试：{@code src/main/resources/meta-data-custom} 下放着
 * 别人复制就能改的两份模板（手写语句 XML + MetaClass 定义 JSON）。
 *
 * <p>模板放在 classpath 上，一旦语法写坏、路径改了名字，这里先失败，
 * 不会等使用者复制走之后才发现跑不起来。断言只做解析与结构，不碰数据：
 * 模板针对的是 {@code demo_order} 表，示例主库没有这张表也不影响解析。</p>
 */
@SpringBootTest(classes = UsingApplication.class)
class CustomTemplateAssetsTest {

	/** 模板在 classpath 上的位置（与 README「自定义资产模板」一节一致）。 */
	private static final String XML_TEMPLATE = "meta-data-custom/xml/example-default/DEMO_ORDER.xml";

	private static final String JSON_TEMPLATE = "meta-data-custom/class/example-default/DEMO_ORDER.json";

	@Autowired
	MetaCustomDataController custom;

	@Test
	@SuppressWarnings("unchecked")
	void handWrittenXmlTemplateParsesIntoStatements() {
		Map<String, Object> result = this.custom.statements("example-default/DEMO_ORDER.xml");

		assertThat(result.get("file")).isEqualTo("example-default/DEMO_ORDER.xml");
		// 列出来的只有 <select>（自定义查询只开放读）；<insert>/<update>/<delete> 与 <resultMap>、<sql>、<include>、
		// <choose> 在解析时一并校验，写错任何一处整份文件都解析不过，这个断言就先失败了。
		assertThat((List<String>) result.get("available")).contains("search", "byOrderNo", "countMatching", "findOne");
	}

	@Test
	void metaClassJsonTemplateIsWellFormed() throws Exception {
		String json = read(JSON_TEMPLATE);

		assertThat(JsonPath.<String>read(json, "$.name")).isEqualTo("DEMO_ORDER");
		assertThat(JsonPath.<String>read(json, "$.namespace")).isEqualTo("PUBLIC");
		assertThat(JsonPath.<List<Map<String, Object>>>read(json, "$.properties")).hasSize(4)
				.extracting(property -> property.get("name"))
				.containsExactly("ID", "USER_ID", "ORDER_NO", "AMOUNT");
		assertThat(JsonPath.<Boolean>read(json, "$.properties[0].primaryKey")).isEqualTo(true);
		assertThat(JsonPath.<Boolean>read(json, "$.properties[0].autoIncrement")).isEqualTo(true);
	}

	private static String read(String resource) throws Exception {
		try (InputStream in = CustomTemplateAssetsTest.class.getClassLoader().getResourceAsStream(resource)) {
			assertThat(in).as("classpath resource %s", resource).isNotNull();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
