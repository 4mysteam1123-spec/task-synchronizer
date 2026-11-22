package org.tasksyncronizer.app;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;

/**
 * Wires the two stores links-attachments owns and initial load is the first
 * caller of: the {@code pending_operation} rows a deferred pair waits on (F11,
 * D28) and the links an entity was created without (D29, D31).
 *
 * <p>{@link PendingOperations} is what {@code entity-pair-lifecycle} picks up
 * as its {@code DeferredOperations}: that capability shipped against an
 * interface whose only implementation refused every call, precisely so the
 * table could be added under it later. With this bean present, a pair can be
 * deferred; without a datasource there is no table and the refusing default
 * stands, which is the honest answer for a deployment that has no database.
 */
@Configuration
class LinksConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    PendingOperations pendingOperations() {
        return new PendingOperations();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    LinkAttachmentRepository linkAttachments() {
        return new LinkAttachmentRepository();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    LinkResolver linkResolver() {
        return new LinkResolver(new EntityPairRepository());
    }
}
