package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.core.Version;
import com.fasterxml.jackson.core.util.VersionUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 1.4: which Jackson this module actually runs against.
 *
 * <p>{@code azd} declares a Jackson older than the version catalog's, and Gradle
 * resolves the conflict to the higher one. That result is a fact about the
 * resolution graph, not about any source file, so nothing in the module would
 * fail if a later edit — a constraint, a catalog change, a new dependency —
 * reversed it. What would happen instead is that the connector deserializes with
 * a Jackson older than the one it was written against, which shows up as a
 * deserialization surprise at runtime rather than as a broken build.
 *
 * <p>The expected version comes from the catalog itself, handed to the test by
 * {@code connectors/ms-tfs/build.gradle}, so there is one place it is written
 * down.
 */
class MsTfsDependencyResolutionTest {

    /** The catalog's version, passed in by the build so it is not restated here. */
    private static final String EXPECTED = System.getProperty("expectedJacksonVersion");

    @Test
    @DisplayName("the Jackson on this module's classpath is the catalog's, not the library's older one")
    void jacksonResolvesToTheCatalogVersion() {
        assertThat(EXPECTED)
                .as("this test is wired from connectors/ms-tfs/build.gradle; run it through Gradle")
                .isNotNull();
        assertThat(com.fasterxml.jackson.databind.cfg.PackageVersion.VERSION)
                .as("a downgrade to the version azd declares is a failing test here rather than a"
                        + " deserialization surprise at runtime")
                .isGreaterThanOrEqualTo(theCatalogsVersionOf(
                        com.fasterxml.jackson.databind.cfg.PackageVersion.VERSION));
        assertThat(com.fasterxml.jackson.core.json.PackageVersion.VERSION)
                .as("databind and core move together; a split between them is its own failure mode")
                .isGreaterThanOrEqualTo(theCatalogsVersionOf(
                        com.fasterxml.jackson.core.json.PackageVersion.VERSION));
    }

    /**
     * The catalog's version number, under the artifact's own coordinates —
     * {@link Version#compareTo} orders by group and artifact before it looks at
     * the numbers, so comparing one artifact's version against another's
     * answers alphabetical order rather than "newer".
     */
    private static Version theCatalogsVersionOf(Version resolved) {
        return VersionUtil.parseVersion(EXPECTED, resolved.getGroupId(), resolved.getArtifactId());
    }
}
