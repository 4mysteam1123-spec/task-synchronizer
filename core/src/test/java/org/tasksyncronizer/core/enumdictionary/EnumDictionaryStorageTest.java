package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENM-3 and ENM-10.1: reversibility is a property of the store, not of the
 * service in front of it.
 *
 * <p>Every insert here goes in as raw SQL, deliberately. The realistic way a
 * dictionary of nine hundred area paths gets filled is a script, and an
 * invariant that only {@code EnumDictionaryService} enforces is not enforced on
 * that path at all — which is the whole reason ENM-3 asks for indexes.
 */
class EnumDictionaryStorageTest extends AbstractFlowConfigPostgresTest {

    private static final String TFS = "msTfs";
    private static final String SFERA = "sferaTasks";

    private DSLContext dsl;

    @BeforeEach
    void clean() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from enum_dictionary");
    }

    @Test
    @DisplayName("ENM-3.1: два нативных значения не могут претендовать на одно каноническое")
    void aSecondRowClaimingAnOccupiedCanonicalValueIsRefused() {
        insert("actualSprint", "MILESTONES\\2026\\Q3", "SPR-2026-Q3");

        assertThatThrownBy(() -> insert("actualSprint", "MILESTONES\\2026\\Q4", "SPR-2026-Q3"))
                .as("a canonical value claimed twice leaves the write direction with nothing to"
                        + " choose by (D44, ENM-3.1)")
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }

    @Test
    @DisplayName("ENM-3.2: одно нативное значение не может претендовать на два канонических")
    void aSecondRowClaimingAnOccupiedNativeHalfIsRefused() {
        insert("status", "Active", "in_progress");

        assertThatThrownBy(() -> insert("status", "Active", "review"))
                .as("the same native value of one system resolving to two canonical ones leaves the"
                        + " read direction with nothing to choose by (ENM-3.2)")
                .isInstanceOf(IntegrityConstraintViolationException.class);

        assertThatThrownBy(() -> insert("status", "Resolved", "in_progress", "IN_PROGRESS"))
                .as("uniqueness is required of each native half, not only of the first (ENM-3)")
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }

    @Test
    @DisplayName("ENM-3: уникальность действует в пределах адреса, а не глобально")
    void theSameValueIsFreeUnderAnotherCanonFieldAndAnotherPair() {
        insert("status", "Active", "in_progress");

        insert(TFS, SFERA, "resolution", "Active", "in_progress");
        insert("jira", TFS, "status", "in_progress", "Active");

        assertThat(dsl.fetchCount(DSL.table("enum_dictionary")))
                .as("the address is the pair plus the canonical field code; outside it nothing is"
                        + " claimed (ENM-1, ENM-3)")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("ENM-4: строки с незаполненной половиной не существует")
    void aRowWithAnEmptyHalfDoesNotExist() {
        assertThatThrownBy(() -> dsl.execute(
                "insert into enum_dictionary"
                        + " (id, connector_first, connector_second, canon_field, native_first,"
                        + "  native_second, canon_value, created_at, updated_at)"
                        + " values (gen_random_uuid(), ?, ?, 'status', 'Active', null, 'in_progress',"
                        + "  now(), now())",
                TFS, SFERA))
                .as("«значение известно, соответствия ещё нет» выражается отсутствием строки, а не"
                        + " строкой с дырой (ENM-4)")
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("ENM-6: имена коннекторов хранятся в нормализованном порядке")
    void connectorNamesAreStoredInNormalizedOrder() {
        assertThatThrownBy(() -> insert(SFERA, TFS, "status", "in_progress", "Active"))
                .as("колонка, заполненная в порядке меток стороны A/B, разъедется между двумя"
                        + " потоками одной пары молча — поэтому порядок держит сама схема (ENM-6)")
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }

    private void insert(String canonField, String first, String second) {
        insert(TFS, SFERA, canonField, first, second);
    }

    private void insert(String canonField, String first, String second, String canonValue) {
        insert(TFS, SFERA, canonField, first, second, canonValue);
    }

    private void insert(String a, String b, String canonField, String first, String second) {
        insert(a, b, canonField, first, second, second);
    }

    private void insert(
            String a, String b, String canonField, String first, String second, String canonValue) {
        dsl.execute(
                "insert into enum_dictionary"
                        + " (id, connector_first, connector_second, canon_field, native_first,"
                        + "  native_second, canon_value, created_at, updated_at)"
                        + " values (gen_random_uuid(), ?, ?, ?, ?, ?, ?, now(), now())",
                a, b, canonField, first, second, canonValue);
    }
}
