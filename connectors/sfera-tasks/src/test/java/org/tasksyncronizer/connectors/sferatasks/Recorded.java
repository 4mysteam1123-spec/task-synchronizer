package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The responses a running sferaTasks actually returned, as
 * {@code src/test/resources/recorded/} holds them.
 *
 * <p>Everything the fixture serves is built from these rather than from the
 * published schema, because the two disagree in ways that matter — a page
 * envelope with no {@code last}, a catalogue paged at twenty, an entity
 * carrying nineteen fields {@code VmEntity} never declares. Where they
 * disagree, the recording wins (SFERA-16).
 *
 * <p>{@code src/test/resources/recorded/README.md} says what each directory
 * proves and how the responses were captured.
 */
final class Recorded {

    static final String ROOT = "/recorded/";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Recorded() {
    }

    /** @param path a path under {@code recorded/}, e.g. {@code "entity/PPTS-1.json"} */
    static JsonNode json(String path) {
        try (InputStream in = Recorded.class.getResourceAsStream(ROOT + path)) {
            if (in == null) {
                throw new IllegalStateException("no recorded response at " + ROOT + path);
            }
            return MAPPER.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("unreadable recording: " + path, e);
        }
    }

    /** Every {@code content} element of the recordings named, in order. */
    static List<JsonNode> contentOf(String... paths) {
        List<JsonNode> all = new ArrayList<>();
        for (String path : paths) {
            json(path).path("content").forEach(all::add);
        }
        return all;
    }

    /**
     * One entry of {@code manifest.jsonl} per recording, in file order: which
     * request produced it, what it answered, and where the body is.
     */
    static List<Entry> manifest() {
        List<Entry> entries = new ArrayList<>();
        try (InputStream in = Recorded.class.getResourceAsStream(ROOT + "manifest.jsonl")) {
            if (in == null) {
                throw new IllegalStateException("no recorded manifest");
            }
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode entry = MAPPER.readTree(line);
                entries.add(new Entry(
                        entry.path("file").asText(),
                        entry.path("method").asText(),
                        entry.path("url").asText(),
                        entry.path("status").asInt(),
                        entry.path("bytes").asInt(-1),
                        entry.path("sha256").asText()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("unreadable manifest", e);
        }
        return entries;
    }

    /**
     * The manifest line for one recording, by the path it is filed under.
     *
     * <p>Out of the manifest rather than off the file, because what a recording
     * is evidence of includes the <b>status</b> the instance answered — and a
     * {@code 204} has no body at all, so there is nothing in the file to read
     * it from.
     */
    static Entry entry(String path) {
        return manifest().stream()
                .filter(entry -> entry.file().equals(path))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no recording filed as " + path));
    }

    /** The bytes of a recording exactly as they sit on disk, before any parsing. */
    static byte[] bytes(String path) {
        try (InputStream in = Recorded.class.getResourceAsStream(ROOT + path)) {
            if (in == null) {
                throw new IllegalStateException("no recorded response at " + ROOT + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("unreadable recording: " + path, e);
        }
    }

    /**
     * @param file   the recording's path under {@code recorded/}
     * @param method the HTTP method that produced it
     * @param url    the URL it was fetched from, host replaced by {@code {baseUrl}}
     * @param status the status sferaTasks answered with
     * @param bytes  the response's length when it was captured
     * @param sha256 the digest of the response as captured — what makes a
     *               recording evidence rather than a file anyone may adjust
     */
    record Entry(String file, String method, String url, int status, int bytes, String sha256) {

        /** The request path, with query string and the {@code {baseUrl}} stem removed. */
        String path() {
            return url.replace("{baseUrl}", "").split("\\?", 2)[0];
        }
    }
}
