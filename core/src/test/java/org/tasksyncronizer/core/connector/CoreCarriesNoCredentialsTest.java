package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 7.1 (D90, N10): the core has no place to put a credential.
 *
 * <p>D90 is usually read as a rule people follow. It is stronger than that
 * here, and this test is the difference: if no type in the contract has a
 * field, parameter, or return value that could carry a credential, then a
 * connector <em>cannot</em> hand one to the core even by mistake, and the core
 * cannot be asked to store or forward one. The rule is enforced by the shape of
 * the API rather than by review attention.
 *
 * <p>It is an inspection of names, so it cannot stop someone stuffing a token
 * into a {@code String id}. What it does stop is the drift that actually
 * happens: a well-meaning {@code withToken(...)} overload added so the core can
 * "help" a connector authenticate, which is the moment secrets become the
 * core's problem and reach every core-owned table (D91).
 */
class CoreCarriesNoCredentialsTest {

    /** Every type a connector and the core exchange through this contract. */
    private static final List<Class<?>> CONTRACT_TYPES = List.of(
            Connector.class,
            ConnectorCapabilities.class,
            PartialUpdateSupport.class,
            PartialUpdateSupport.Supported.class,
            PartialUpdateSupport.Unsupported.class,
            ScopeDescriptor.class,
            PageCursor.class,
            ExternalEntity.class,
            EntityDraft.class,
            EntityPatch.class,
            CanonFieldChange.ResolvedValue.class,
            CanonFieldChange.LinkSetChange.class,
            VersionedEntity.class,
            AttachmentRef.class,
            AttachmentUpload.class,
            AttachmentContent.class,
            PatchFieldSpec.class);

    @Test
    void noContractTypeHasAMemberThatCouldCarryACredential() {
        List<String> offenders = new ArrayList<>();

        for (Class<?> type : CONTRACT_TYPES) {
            for (RecordComponent component : componentsOf(type)) {
                if (isSuspect(component.getName())) {
                    offenders.add(type.getSimpleName() + "." + component.getName());
                }
            }
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic()) {
                    continue;
                }
                if (isSuspect(method.getName())) {
                    offenders.add(type.getSimpleName() + "#" + method.getName() + "()");
                }
                for (Parameter parameter : method.getParameters()) {
                    if (parameter.isNamePresent() && isSuspect(parameter.getName())) {
                        offenders.add(type.getSimpleName() + "#" + method.getName()
                                + "(" + parameter.getName() + ")");
                    }
                }
            }
        }

        assertThat(offenders)
                .as("the core must have no field, parameter, or code path for a credential (D90, N10)")
                .isEmpty();
    }

    @Test
    void theConnectorInterfaceHasNoAuthenticationMethod() {
        List<String> methodNames = new ArrayList<>();
        for (Method method : Connector.class.getMethods()) {
            methodNames.add(method.getName());
        }

        assertThat(methodNames)
                .as("a connector authenticates itself; the core never participates (D90)")
                .doesNotContain("authenticate", "login", "setCredentials", "withToken", "refreshToken");
    }

    /**
     * Guards the guard: a name-based check is worthless if the matcher has
     * quietly stopped matching.
     */
    @Test
    void theCheckWouldActuallyCatchACredentialShapedName() {
        assertThat(isSuspect("apiToken")).isTrue();
        assertThat(isSuspect("clientSecret")).isTrue();
        assertThat(isSuspect("nativePayload")).isFalse();
    }

    /**
     * Guards the other half of the guard. Parameter names survive compilation
     * only with {@code -parameters}; without it {@link Parameter#isNamePresent}
     * is false for every parameter in the project, the parameter branch of the
     * scan above never executes, and the test passes on any input whatsoever —
     * green forever, checking nothing. That failure is invisible from the test
     * result, so it needs its own assertion: the build flag is part of the
     * guarantee, and dropping it must break the build rather than the guarantee.
     */
    @Test
    void parameterNamesSurviveCompilationSoTheScanAboveIsNotVacuous() throws NoSuchMethodException {
        Method get = Connector.class.getMethod("get", String.class);

        assertThat(get.getParameters()[0].isNamePresent())
                .as("compile with -parameters (set in the root build.gradle); "
                        + "without it the parameter half of this guardrail silently checks nothing")
                .isTrue();
        assertThat(get.getParameters()[0].getName())
                .as("arg0 means the names were discarded even though the flag looked present")
                .isEqualTo("id");
    }

    private static boolean isSuspect(String name) {
        return !SecretFieldGuard.suspectFieldNames(List.of(name)).isEmpty();
    }

    private static RecordComponent[] componentsOf(Class<?> type) {
        return type.isRecord() ? type.getRecordComponents() : new RecordComponent[0];
    }
}
