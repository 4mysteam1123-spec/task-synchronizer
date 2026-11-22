package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.mapping.MappingSections;

/**
 * Contributes mapping-config's two sections of the configuration document
 * (F3, D100, D106) to the registry {@link FlowConfigConfiguration} assembles.
 *
 * <p>Two descriptor beans and nothing else: this module never learns what a
 * field {@code kind} is or how a skip rule reads. Registration is the whole
 * dependency, which is what lets a capability's configuration schema ship next
 * to the code that reads it.
 *
 * <p>Unconditional, unlike the beans that need a database: a section's schema
 * is a constant, and a deployment that registers it without a datasource simply
 * has nothing to validate yet — including no enum dictionary, which is why the
 * mappings section takes its dictionary port through an {@link ObjectProvider}
 * rather than requiring one.
 */
@Configuration
class MappingConfiguration {

    /**
     * @param dictionaryFields enum-dictionary's answer to the one rule of this
     *                         section that reaches outside the document
     *                         (MAP-3.9). A deployment with no datasource has no
     *                         dictionary, and {@link EnumDictionaryFields#none()}
     *                         is what "this pair records nothing" means — the
     *                         truth for such a deployment, not a weakening of
     *                         the rule
     */
    @Bean
    SectionDescriptor mappingsSection(ObjectProvider<EnumDictionaryFields> dictionaryFields) {
        return MappingSections.mappings(dictionaryFields.getIfAvailable(EnumDictionaryFields::none));
    }

    @Bean
    SectionDescriptor skipRulesSection() {
        return MappingSections.SKIP_RULES;
    }
}
