package xyz.wewin.autumn.data.jdbc.autoconfigure;

import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

import xyz.wewin.autumn.data.jdbc.spring.fixtures.WidgetRepositoryImpl;

import static org.assertj.core.api.Assertions.assertThat;

class AutumnDataNativeHintsTests {

	@Test
	void registersMetaModelStatementAndDefinitionResources() {
		RuntimeHints hints = hints();

		assertThat(RuntimeHintsPredicates.resource().forResource("meta-model.json")).accepts(hints);
		assertThat(RuntimeHintsPredicates.resource().forResource(
				"meta-data/native-hints-default/native-hints-default/spec/xml/native_hints.xml")).accepts(hints);
		assertThat(RuntimeHintsPredicates.resource().forResource(
				"meta-data/example-default/example-default/spec/DEMO_ORDER.json")).accepts(hints);
		assertThat(RuntimeHintsPredicates.resource().forResource("META-INF/autumn-data/repositories"))
				.accepts(hints);
	}

	@Test
	void registersGeneratedRepositoryImplementationsAndXmlResultTypes() {
		RuntimeHints hints = hints();

		assertThat(RuntimeHintsPredicates.reflection().onType(TypeReference.of(WidgetRepositoryImpl.class)))
				.accepts(hints);
		assertThat(hints.reflection().getTypeHint(TypeReference.of("java.lang.String"))).isNotNull();
		assertThat(hints.reflection().getTypeHint(TypeReference.of("java.lang.Long"))).isNotNull();
	}

	private static RuntimeHints hints() {
		RuntimeHints hints = new RuntimeHints();
		new AutumnDataNativeHints().registerHints(hints, AutumnDataNativeHintsTests.class.getClassLoader());
		return hints;
	}
}
