package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The rows themselves: how they are addressed, and what a read of one address answers. */
class EnumDictionaryRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final ConnectorPair TFS_SFERA = ConnectorPair.of("sferaTasks", "msTfs");

    private final EnumDictionaryRepository repository = new EnumDictionaryRepository();
    private DSLContext dsl;

    @BeforeEach
    void clean() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from enum_dictionary");
    }

    @Test
    @DisplayName("ENM-6: пара нормализуется независимо от того, в каком порядке её назвали")
    void aPairIsTheSamePairWhicheverWayRound() {
        assertThat(ConnectorPair.of("msTfs", "sferaTasks"))
                .as("два потока одной пары вправе поставить коннекторы в разные метки сторон, и"
                        + " адрес справочника от этого меняться не должен (ENM-6.1)")
                .isEqualTo(TFS_SFERA);
        assertThat(TFS_SFERA.first()).isEqualTo("msTfs");
        assertThat(TFS_SFERA.second()).isEqualTo("sferaTasks");
    }

    @Test
    @DisplayName("ENM-6: пара из одного коннектора адресуема не была бы")
    void aPairOfOneConnectorWithItselfHasNoHalvesToChooseBetween() {
        assertThatThrownBy(() -> ConnectorPair.of("sferaTasks", "sferaTasks"))
                .as("половина записи выбирается по имени коннектора; если имя одно, выбирать нечем")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sferaTasks");
    }

    @Test
    @DisplayName("ENM-1: справочник читается целиком по адресу «пара + код канонического поля»")
    void oneAddressIsReadWhole() {
        add("actualSprint", "MILESTONES\\2026\\Q3", "SPR-2026-Q3");
        add("actualSprint", "MILESTONES\\2026\\Q4", "SPR-2026-Q4");
        add("status", "Active", "in_progress");

        assertThat(repository.entriesOf(dsl, TFS_SFERA, "actualSprint"))
                .extracting(EnumDictionaryEntry::canonValue)
                .containsExactlyInAnyOrder("SPR-2026-Q3", "SPR-2026-Q4");
    }

    @Test
    @DisplayName("ENM-1.2: справочники двух пар независимы")
    void anotherPairIsAnotherDictionary() {
        add("status", "Active", "in_progress");
        repository.insert(dsl, ConnectorPair.of("jira", "msTfs"), "status",
                EnumDictionaryEntry.of(TFS_SFERA, "msTfs", "Active", "In Progress", "in_progress"), Instant.now());

        assertThat(repository.entriesOf(dsl, TFS_SFERA, "status")).hasSize(1);
        assertThat(repository.entriesOf(dsl, ConnectorPair.of("jira", "msTfs"), "status")).hasSize(1);
    }

    @Test
    @DisplayName("ENM-8.2: какие коды полей пара вообще ведёт — один вопрос, не перебор полей")
    void theCanonFieldsAPairCarriesAreAskedForAtOnce() {
        add("status", "Active", "in_progress");
        add("actualSprint", "MILESTONES\\2026\\Q3", "SPR-2026-Q3");

        assertThat(repository.canonFieldsOf(dsl, TFS_SFERA))
                .containsExactlyInAnyOrder("status", "actualSprint");
        assertThat(repository.canonFieldsOf(dsl, ConnectorPair.of("jira", "msTfs"))).isEmpty();
    }

    @Test
    @DisplayName("Удаление адресуется значением, а не суррогатным ключом")
    void aRowIsRemovedByTheNativeValueAnOperatorHasInHand() {
        add("status", "Active", "in_progress");
        add("status", "Resolved", "done");

        assertThat(repository.delete(dsl, TFS_SFERA, "status", "Active", "msTfs")).isEqualTo(1);
        assertThat(repository.entriesOf(dsl, TFS_SFERA, "status"))
                .extracting(EnumDictionaryEntry::nativeFirst)
                .containsExactly("Resolved");

        assertThat(repository.deleteField(dsl, TFS_SFERA, "status")).isEqualTo(1);
        assertThat(repository.entriesOf(dsl, TFS_SFERA, "status")).isEmpty();
    }

    private void add(String canonField, String tfsValue, String sferaValue) {
        repository.insert(dsl, TFS_SFERA, canonField,
                EnumDictionaryEntry.of(TFS_SFERA, "msTfs", tfsValue, sferaValue, sferaValue), Instant.now());
    }
}
