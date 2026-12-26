package ps.e7gz.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.reflect.Field;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.OutboxConsumer;

/**
 * E7-100: an event no consumer takes stays PENDING for good. Were it counted, the Sev-2 outbox lag would fire for ever;
 * so {@link IntegrationEvents#WITHOUT_CONSUMER} must be exactly the published events nobody takes.
 */
class OutboxMetricsTest {

    @Test
    void theEventsWithoutAConsumerAreListed() throws Exception {
        Set<String> consumed = new TreeSet<>();
        var production = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ps.e7gz");
        for (var type : production.get(OutboxConsumer.class).getAllSubclasses()) {
            if (!type.isInterface()) {
                // The types are constants of the class: no collaborator is needed to ask for them.
                consumed.addAll(((OutboxConsumer) new ObjenesisStd().newInstance(type.reflect())).eventTypes());
            }
        }
        Set<String> published = new TreeSet<>();
        for (Field field : IntegrationEvents.class.getFields()) {
            if (field.getType() == String.class && ((String) field.get(null)).matches("[A-Z][a-z]\\w*")) {
                published.add((String) field.get(null));                 // the others are payload members and values
            }
        }
        assertThat(published).hasSizeGreaterThan(20);

        published.removeAll(consumed);
        assertThat(IntegrationEvents.WITHOUT_CONSUMER).containsExactlyInAnyOrderElementsOf(published);
    }
}
