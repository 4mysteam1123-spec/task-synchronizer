package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.3: the fixtures and the recorded responses are one artifact, and a
 * divergence between them is a failing test rather than a discovery made in
 * production.
 *
 * <p><b>Why this exists at all.</b> Everything else in this module is proved
 * against {@link MsTfsStub}, and a stub is only worth what its shapes are worth.
 * Before the live run those shapes were transcribed from the REST API
 * documentation; they are now the collection's own answers (TFS-19). Nothing
 * stops the next edit from "fixing" one of them back into what the
 * documentation says, and every other test in the module would stay green while
 * it did — which is exactly how the first connector came to be green against
 * twelve wrong assumptions.
 *
 * <p>So the guard is on the recorded set itself: the manifest carries the
 * SHA-256 of every file <em>as stored</em>, and a hand-edited response no longer
 * matches it. That is a stronger reconciliation than comparing two copies would
 * be, because it fails on an edit to either side.
 *
 * <p><b>Not one assertion here reads a value</b> (D-T16). What is checked is
 * that a key is present and what kind of thing its value is — never which
 * string it happens to be, because this collection's process template is
 * temporary and a test pinned to today's states would report a data change as a
 * broken connector.
 */
class MsTfsRecordedFixtureTest extends MsTfsTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The files of this directory that are not recordings: the manifest itself
     * and the two programs that produce it. Everything else under
     * {@code recorded/} is evidence and has to be accounted for.
     */
    private static final Set<String> TOOLING = Set.of("manifest.jsonl", "README.md", "record.sh", "scrub.py");

    /** The manifest, one entry per recorded response. */
    private record Recording(String file, String method, String url, int status, int bytes, String sha256,
                             Optional<JsonNode> requestBody) {

        /** The file {@code record.sh} stores a POST's body in, beside its response. */
        String requestFile() {
            return file().replaceFirst("\\.json$", ".request.json");
        }
    }

    private static List<Recording> manifest() {
        List<Recording> recordings = new ArrayList<>();
        String text = new String(read("recorded/manifest.jsonl"), java.nio.charset.StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode entry;
            try {
                entry = JSON.readTree(line);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            recordings.add(new Recording(
                    entry.path("file").asText(),
                    entry.path("method").asText(),
                    entry.path("url").asText(),
                    entry.path("status").asInt(),
                    entry.path("bytes").asInt(),
                    entry.path("sha256").asText(),
                    Optional.ofNullable(entry.get("requestBody"))));
        }
        return recordings;
    }

    private static byte[] read(String resource) {
        try (InputStream stream = MsTfsRecordedFixtureTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("missing recorded response: " + resource);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            stream.transferTo(bytes);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("TFS-19: every recorded response still is the response that was recorded")
    void everyRecordedResponseMatchesItsDigest() {
        assertThat(manifest())
                .as("the recorded set is not empty, or the manifest is not the manifest of anything")
                .isNotEmpty()
                .allSatisfy(recording -> {
                    byte[] content = read("recorded/" + recording.file());
                    assertThat(content.length)
                            .as("%s: byte count", recording.file())
                            .isEqualTo(recording.bytes());
                    assertThat(sha256(content))
                            .as("%s: edited by hand since it was recorded", recording.file())
                            .isEqualTo(recording.sha256());
                });
    }

    @Test
    @DisplayName("TFS-19: the manifest and the directory are the same set, checked both ways")
    void theManifestAccountsForEveryRecordedFile() {
        List<Recording> manifest = manifest();

        List<String> accountedFor = Stream.concat(
                        manifest.stream().map(Recording::file),
                        manifest.stream()
                                .filter(recording -> recording.requestBody().isPresent())
                                .map(Recording::requestFile))
                .toList();

        assertThat(recordedFiles())
                .as("a file under recorded/ that no manifest line names is checked by nothing: the digest"
                        + " check above walks the manifest, so an unlisted file is exactly the \"shape"
                        + " edited back into what the documentation says\" this test exists to catch."
                        + " Reachable without ill intent too — record.sh writes its manifest through a"
                        + " temporary and moves it into place only on a run that finished, but a set"
                        + " restored by hand or half-committed loses the same way")
                .containsExactlyInAnyOrderElementsOf(accountedFor);
    }

    @Test
    @DisplayName("TFS-19: a stored request body is the one the manifest says produced the response")
    void everyStoredRequestBodyIsTheOneTheManifestNames() {
        List<Recording> withBodies = manifest().stream()
                .filter(recording -> recording.requestBody().isPresent())
                .toList();

        assertThat(withBodies)
                .as("the POSTs are what a WIQL page and a batch read are made of; a set with none of"
                        + " them recorded is not this set")
                .isNotEmpty()
                .allSatisfy(recording -> assertThat(json("recorded/" + recording.requestFile()))
                        .as("%s: the request stored beside the response and the one the manifest names"
                                + " have to be the same request, or the pair explains nothing",
                                recording.requestFile())
                        .isEqualTo(recording.requestBody().orElseThrow()));
    }

    @Test
    @DisplayName("TFS-19: the manifest says which request produced each response")
    void everyRecordingNamesTheRequestThatProducedIt() {
        assertThat(manifest()).allSatisfy(recording -> {
            assertThat(recording.method()).as("%s: method", recording.file()).isNotBlank();
            assertThat(recording.url())
                    .as("%s: the collection is written as a placeholder, never as a host", recording.file())
                    .startsWith("{collectionUrl}");
            assertThat(recording.status()).as("%s: status", recording.file()).isBetween(200, 599);
        });
    }

    @Test
    @DisplayName("D-T20: a relation names its target under a project segment, as the collection does")
    void theStubServesTheObservedRelationUrlShape() {
        JsonNode recorded = json("recorded/entity/work-item-expand-relations.json");
        JsonNode observed = recorded.path("relations").path(0).path("url");
        assertThat(observed.isTextual())
                .as("the recorded work item carries a relation, or this proves nothing")
                .isTrue();

        int source = tfs.seed(PROJECT, "Bug", java.time.Instant.parse("2026-08-28T10:00:00Z"),
                java.util.Map.of("System.Title", "a linked work item"));
        int target = tfs.seed(PROJECT, "Bug", java.time.Instant.parse("2026-08-28T10:00:01Z"),
                java.util.Map.of("System.Title", "its target"));
        tfs.link(source, "System.LinkTypes.Related", target);

        String served = tfs.relationsOf(source).get(0).path("url").asText();

        assertThat(shapeOf(served))
                .as("the fixture must serve the shape TFS serves, or every test that reads a link"
                        + " proves the connector agrees with a URL TFS does not send")
                .isEqualTo(shapeOf(observed.asText()));
    }

    /**
     * A relation URL with its variable parts removed — the collection, the
     * GUID and the work item number — so what is compared is its construction
     * and never its content (D-T16).
     */
    private static String shapeOf(String url) {
        return url.replaceFirst("^\\{collectionUrl\\}|^https?://[^/]+", "{collection}")
                .replaceFirst("/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/",
                        "/{projectGuid}/")
                .replaceFirst("/\\d+$", "/{id}");
    }

    /**
     * Every file under {@code recorded/} that is evidence rather than tooling,
     * read off the classpath directory the manifest itself lives in.
     */
    private static List<String> recordedFiles() {
        URL manifest = MsTfsRecordedFixtureTest.class.getClassLoader().getResource("recorded/manifest.jsonl");
        if (manifest == null) {
            throw new IllegalStateException("missing recorded response: recorded/manifest.jsonl");
        }
        try {
            URI location = manifest.toURI();
            if (!"jar".equals(location.getScheme())) {
                return filesUnder(Path.of(location).getParent());
            }
            // These fixtures are published as a jar, so the set is walked inside
            // it: what is reconciled with the manifest is what a build carries,
            // not what happens to be lying in the source tree beside it.
            try (FileSystem jar = FileSystems.newFileSystem(location, Map.<String, Object>of())) {
                return filesUnder(jar.getPath("/recorded"));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> filesUnder(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> root.relativize(file).toString().replace(File.separatorChar, '/'))
                    .filter(name -> !TOOLING.contains(name))
                    .sorted()
                    .toList();
        }
    }

    private static JsonNode json(String resource) {
        try {
            return JSON.readTree(read(resource));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
