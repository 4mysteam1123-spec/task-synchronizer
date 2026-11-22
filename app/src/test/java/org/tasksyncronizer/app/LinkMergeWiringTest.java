package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.links.LinkWriteConfirmations;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * link-merge's one plug into the deployed service: the link pass confirms the
 * journal row a master's win on a link field was booked under (LINK-14,
 * CR-8.2).
 *
 * <p><b>Nothing else would notice it missing.</b> The pass falls back to
 * {@link LinkWriteConfirmations#none()}, which is the right answer for a
 * deployment that resolves no conflicts — so a wiring that lost the journal
 * would write master's link and leave its row unconfirmed, and the count of
 * master resolutions (CR-14) would read every link win as a decision never
 * carried out, with no failure anywhere.
 */
@Testcontainers
class LinkMergeWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theLinkPassConfirmsIntoTheSameJournalTheApplyingHalfWritesTo() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword())
                .run()) {
            LinkWriteConfirmations asThePassAsks = context.getBeanProvider(LinkWriteConfirmations.class)
                    .getIfAvailable(LinkWriteConfirmations::none);

            assertThat(asThePassAsks)
                    .as("asked exactly as InitialLoadConfiguration asks, the pass gets the journal"
                            + " the applying half books into, and not the no-op")
                    .isSameAs(context.getBean(MasterRule.class));
        }
    }
}
