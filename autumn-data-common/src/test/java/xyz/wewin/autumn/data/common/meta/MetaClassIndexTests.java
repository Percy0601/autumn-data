package xyz.wewin.autumn.data.common.meta;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MetaClassIndexTests {

	@Test
	void propertyLookupIsCaseInsensitiveAndDynamicAdditionsStayVisible() {
		MetaClass entity = new MetaClass();
		entity.setProperties(List.of(property("ID", 1L), property("Name", "first")));

		assertThat(entity.get("id")).isEqualTo(1L);
		assertThat(entity.get("NAME")).isEqualTo("first");
		entity.set("ID", 2L);
		assertThat(entity.get("id")).isEqualTo(2L);

		entity.set("Extra", true);
		assertThat(entity.get("EXTRA")).isEqualTo(true);
		assertThat(entity.property("extra")).isNotNull();
		assertThat(entity.getProperties()).extracting(MetaProperty::getName)
				.contains("ID", "Name", "Extra");
	}

	@Test
	void setPropertiesInvalidatesLookupIndex() {
		MetaClass entity = new MetaClass();
		entity.setProperties(List.of(property("OLD", 1)));
		assertThat(entity.get("old")).isEqualTo(1);

		List<MetaProperty> replacement = new ArrayList<>();
		replacement.add(property("NEW", 2));
		entity.setProperties(replacement);

		assertThat(entity.get("old")).isNull();
		assertThat(entity.get("NEW")).isEqualTo(2);
	}

	private static MetaProperty property(String name, Object value) {
		MetaProperty property = new MetaProperty();
		property.setName(name);
		property.setValue(value);
		return property;
	}
}
