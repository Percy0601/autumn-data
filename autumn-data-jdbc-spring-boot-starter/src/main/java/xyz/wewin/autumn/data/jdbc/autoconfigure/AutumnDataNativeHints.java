package xyz.wewin.autumn.data.jdbc.autoconfigure;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaCollection;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaType;

/**
 * GraalVM Native Image 运行期声明（经 {@code META-INF/spring/aot.factories} 注册）。
 *
 * <p>动态层默认路径不生成类、不反射；这里声明的是外部框架与按名加载所需的部分：</p>
 * <ol>
 *     <li>{@link MetaClass} 等公开方法与构造器：Jackson 序列化 / 反序列化返回值；</li>
 *     <li>{@code meta-model.json}、{@code meta-data/**}{@code .xml}/{@code .json} 与
 *         {@code meta-data-custom/**}{@code .xml}/{@code .json}：元模型、生成 / 自定义语句文件与实体定义；</li>
 *     <li>{@code META-INF/autumn-data/repositories} 清单，以及清单里每个
 *         {@code <Repo>Impl} 的构造器与公开方法；</li>
 *     <li>XML 里出现的 Java {@code resultType} / {@code resultMap type} 类型。</li>
 * </ol>
 */
public class AutumnDataNativeHints implements RuntimeHintsRegistrar {

	private static final Logger LOG = Logger.getLogger(AutumnDataNativeHints.class.getName());

	private static final String REPOSITORY_REGISTRY = "META-INF/autumn-data/repositories";

	private static final MemberCategory[] META_CATEGORIES = {
			MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS };

	private static final MemberCategory[] RESULT_TYPE_CATEGORIES = {
			MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.DECLARED_FIELDS,
			MemberCategory.INVOKE_PUBLIC_METHODS };

	@Override
	public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
		ClassLoader loader = classLoader != null ? classLoader : AutumnDataNativeHints.class.getClassLoader();
		hints.reflection().registerType(MetaClass.class, META_CATEGORIES);
		hints.reflection().registerType(MetaProperty.class, META_CATEGORIES);
		hints.reflection().registerType(MetaCollection.class, META_CATEGORIES);
		hints.reflection().registerType(MetaType.class, META_CATEGORIES);
		hints.resources().registerPattern("meta-model.json");
		hints.resources().registerPattern("meta-data/**/*.xml");
		hints.resources().registerPattern("meta-data/**/*.json");
		hints.resources().registerPattern("meta-data-custom/**/*.xml");
		hints.resources().registerPattern("meta-data-custom/**/*.json");
		hints.resources().registerPattern(REPOSITORY_REGISTRY);
		registerGeneratedRepositories(hints, loader);
		registerXmlResultTypes(hints, loader);
		registerConfiguredDialect(hints);
	}

	private static void registerGeneratedRepositories(RuntimeHints hints, ClassLoader loader) {
		Set<String> implementations = new HashSet<>();
		try {
			Enumeration<URL> resources = loader.getResources(REPOSITORY_REGISTRY);
			while (resources.hasMoreElements()) {
				URL url = resources.nextElement();
				try (InputStream in = url.openStream();
						BufferedReader reader = new BufferedReader(
								new InputStreamReader(in, StandardCharsets.UTF_8))) {
					String line;
					while ((line = reader.readLine()) != null) {
						String trimmed = line.trim();
						if (!trimmed.isEmpty()) {
							implementations.add(trimmed + "Impl");
						}
					}
				}
			}
		}
		catch (IOException ex) {
			LOG.log(Level.FINE, "Failed to read repository registry for native hints", ex);
		}
		for (String implementation : implementations) {
			hints.reflection().registerType(TypeReference.of(implementation), META_CATEGORIES);
		}
	}

	private static void registerXmlResultTypes(RuntimeHints hints, ClassLoader loader) {
		try {
			PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
			for (Resource resource : resolver.getResources("classpath*:meta-data/**/*.xml")) {
				registerXmlResultTypes(hints, resource);
			}
			for (Resource resource : resolver.getResources("classpath*:meta-data-custom/**/*.xml")) {
				registerXmlResultTypes(hints, resource);
			}
		}
		catch (IOException ex) {
			LOG.log(Level.FINE, "Failed to scan meta-data XML for native hints", ex);
		}
	}

	private static void registerXmlResultTypes(RuntimeHints hints, Resource resource) {
		try (InputStream in = resource.getInputStream()) {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(false);
			factory.setValidating(false);
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
			factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);
			DocumentBuilder builder = factory.newDocumentBuilder();
			Document document = builder.parse(in);
			registerAttributeValues(hints, document.getElementsByTagName("select"), "resultType");
			registerAttributeValues(hints, document.getElementsByTagName("resultMap"), "type");
		}
		catch (Exception ex) {
			LOG.log(Level.FINE, "Failed to inspect meta-data XML for native hints: " + resource.getDescription(), ex);
		}
	}

	private static void registerAttributeValues(RuntimeHints hints, NodeList nodes, String attribute) {
		for (int i = 0; i < nodes.getLength(); i++) {
			if (!(nodes.item(i) instanceof Element element)) {
				continue;
			}
			String value = element.getAttribute(attribute);
			if (value != null && !value.isBlank()) {
				hints.reflection().registerType(TypeReference.of(value.trim()), RESULT_TYPE_CATEGORIES);
			}
		}
	}

	private static void registerConfiguredDialect(RuntimeHints hints) {
		String configured = System.getProperty("autumn.data.jdbc.dialect");
		if (configured == null) {
			configured = System.getenv("AUTUMN_DATA_JDBC_DIALECT");
		}
		if (configured != null && configured.trim().regionMatches(true, 0, "className:", 0,
				"className:".length())) {
			String className = configured.trim().substring("className:".length()).trim();
			if (!className.isEmpty()) {
				hints.reflection().registerType(TypeReference.of(className), META_CATEGORIES);
			}
		}
	}
}
