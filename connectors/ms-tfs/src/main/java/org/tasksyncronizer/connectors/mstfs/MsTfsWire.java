package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.azd.abstractions.ClientConfiguration;
import org.azd.abstractions.RequestOption;
import org.azd.authentication.AccessTokenCredential;
import org.azd.authentication.PersonalAccessTokenCredential;
import org.azd.enums.CustomHeader;
import org.azd.http.ClientRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * Every request this connector makes, and the only place it makes one.
 *
 * <p><b>Through the client library, not around it.</b> Requests are built with
 * {@code azd}'s own {@code ClientRequest} — its personal-access-token
 * credential, its process-wide transport configuration and proxy support, its
 * retry layer, its response pipeline and its exception hierarchy — using the
 * generic request the library offers for exactly this (D-T1).
 *
 * <p><b>Why the generic request rather than the typed area builders.</b> The
 * design foresaw the typed builders being used wherever the result does not
 * reach the core; measured against the library, they are the wrong tool for
 * this module, and the reason is the compliance suite's own:
 *
 * <ul>
 *   <li>A typed builder does not build its URL. It resolves the collection's
 *       resource areas ({@code OPTIONS /_apis/location}) and then the work item
 *       tracking area's <em>route templates</em>
 *       ({@code OPTIONS /_apis/wit}), and composes the path out of what the
 *       server answered. Against a fixture, every path the suite then observes
 *       is a function of a hand-written locations document rather than of this
 *       connector — and TFS-1.2 asks for "the real bytes, not the connector's
 *       account of its own intentions".</li>
 *   <li>Both negotiations are cached process-wide, keyed by collection URL and
 *       token — state shared between calls, which D-T14 rules out.</li>
 *   <li>The typed builders target the current api-version and downgrade
 *       through that negotiation; this module's declared range is Azure DevOps
 *       Server 2019 and later, and pinning {@code api-version} per call is what
 *       makes "one shape without version branching" (D-T2) true rather than
 *       hoped for.</li>
 * </ul>
 *
 * <p>The rule D-T15 actually states is kept strictly and more simply: <b>no
 * library type crosses the boundary of this module</b>. Reads return raw
 * {@link JsonNode} exactly as TFS served it, so a field no flow maps arrives in
 * {@code nativePayload} untouched and an absent field stays distinguishable
 * from one holding a default (D6, D100, D104, TFS-5.3).
 *
 * <p><b>The library retries underneath this class</b>, on 429 and 503 carrying
 * {@code Retry-After}, up to six attempts, and that is not switchable. So one
 * attempt as {@link ExternalApiGuard} counts them is several requests on the
 * wire, and the guard's timeouts, rate window and breaker threshold are set
 * with that multiplier in mind (D-T13). The library configures a <em>connect</em>
 * timeout and no request timeout, so bounding a call's duration is the guard's
 * and nothing else's.
 */
final class MsTfsWire {

    private static final Logger LOG = LoggerFactory.getLogger(MsTfsWire.class);

    /**
     * The api-version every request pins.
     *
     * <p>{@code 5.0} is what Azure DevOps Server 2019 serves, and it is the
     * floor of this module's declared range: batch reads, {@code $expand=relations}
     * and {@code timePrecision} all exist at it, so reading has one shape with
     * no branching by server version (D-T2). A newer server serves it too.
     */
    static final String API_VERSION = "5.0";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static {
        pinTheHttpVersion();
    }

    /**
     * Pins the client library's transport to HTTP/1.1.
     *
     * <p><b>Because a streaming upload must not depend on a protocol upgrade
     * succeeding.</b> The library defaults to HTTP/2, and over cleartext that
     * means an upgrade handshake the JDK client cannot replay a streaming
     * request body across: an attachment upload — the one request whose body is
     * an {@link InputStream} rather than a string, because D16 forbids
     * buffering it — dies on a cancelled stream. Over TLS the same negotiation
     * happens through ALPN and does not, which is exactly what makes this the
     * kind of defect that passes every test and appears at one deployment: a
     * TFS behind a plain-HTTP gateway loses every attachment upload and nothing
     * else.
     *
     * <p><b>The setting is process-wide</b>, not per client — the library keeps
     * one configuration singleton (D-T4) — so this module is setting it for
     * every user of the library in the deployment. That is honest here because
     * this module is the only one, and a second collection would be a second
     * bean sharing these same settings either way. Whatever a deployment
     * configured before is preserved: only the version is pinned, so a proxy,
     * an authenticator or a connect timeout set elsewhere survives.
     */
    private static void pinTheHttpVersion() {
        ClientConfiguration configuration = ClientConfiguration.getInstance();
        RequestOption option = configuration.getRequestOption();
        if (option == null) {
            option = RequestOption.getInstance();
        }
        option.setVersion(HttpClient.Version.HTTP_1_1);
        configuration.configureRequestOption(option);
    }

    private final String collectionUrl;
    private final AccessTokenCredential credential;
    private final ExternalApiGuard guard;

    MsTfsWire(MsTfsSettings settings, ExternalApiGuard guard) {
        Objects.requireNonNull(settings, "settings");
        this.collectionUrl = settings.collectionUrl();
        this.credential =
                new PersonalAccessTokenCredential(settings.collectionUrl(), settings.personalAccessToken());
        this.guard = Objects.requireNonNull(guard, "guard");
    }

    /** A path under the collection, with query parameters appended and encoded. */
    String url(String path, String... queryParameters) {
        return urlAtVersion(path, API_VERSION, queryParameters);
    }

    /**
     * {@code /_apis/connectionData}, requesting the "-preview" flag of the
     * pinned {@link #API_VERSION}.
     *
     * <p>The endpoint belongs to the Location service, and at least one
     * observed installation still marks it preview-only at {@link
     * #API_VERSION}: it refuses the plain version outright with {@code
     * VssInvalidPreviewVersionException} rather than serving it. That is a
     * quirk of this one endpoint, not of the server's overall API level —
     * every other call in this module still pins {@link #API_VERSION}
     * exactly, so this does not become per-call version branching (D-T2).
     */
    String connectionDataUrl() {
        return urlAtVersion(MsTfsConnector.CONNECTION_DATA_PATH, API_VERSION + "-preview");
    }

    /**
     * A path under the collection pinned to an api-version of its own — for the
     * one resource that cannot share {@link #API_VERSION} because it exists
     * only as a preview (CMT-6).
     *
     * <p>Not a general escape from D-T2's "one shape without version
     * branching": what it admits is a <em>resource</em> at a fixed version of
     * its own, never a branch on what a given server turns out to serve.
     */
    String urlAt(String path, String apiVersion, String... queryParameters) {
        return urlAtVersion(path, apiVersion, queryParameters);
    }

    private String urlAtVersion(String path, String apiVersion, String... queryParameters) {
        StringBuilder url = new StringBuilder(collectionUrl).append(path);
        List<String> pairs = new ArrayList<>();
        pairs.add("api-version=" + apiVersion);
        for (int index = 0; index + 1 < queryParameters.length; index += 2) {
            pairs.add(encode(queryParameters[index]) + "=" + encode(queryParameters[index + 1]));
        }
        return url.append('?').append(String.join("&", pairs)).toString();
    }

    /** A path segment, encoded so a team project with a space stays one segment. */
    static String segment(String value) {
        return encode(value).replace("+", "%20");
    }

    JsonNode get(String url) {
        return parse(call("GET " + strip(url), () ->
                ClientRequest.builder(credential).URI(url).GET().build().executeStringAsync().join()));
    }

    /**
     * A {@code GET} whose "no such thing" answer is an outcome rather than a
     * failure — an absent work item is what {@code get} returns empty for
     * (TFS-7).
     */
    Optional<JsonNode> getIfPresent(String url) {
        try {
            return Optional.of(get(url));
        } catch (ConnectorException e) {
            if (MsTfsFailures.isAbsence(e)) {
                return Optional.empty();
            }
            throw e;
        }
    }

    JsonNode post(String url, JsonNode body) {
        return parse(call("POST " + strip(url), () ->
                ClientRequest.builder(credential).URI(url).POST(body).build().executeStringAsync().join()));
    }

    /**
     * A {@code POST} that is <b>not retried by this process</b> — for a write
     * whose repetition the receiving system cannot tell from a second request
     * (CMT-9).
     *
     * <p>The throttle and the breaker stay; only the retry goes. {@code
     * addComment} is the one caller: TFS gives a comment no identity by
     * content, so a retried response timeout is a second comment, written
     * before the reservation that exists to settle the first has looked.
     *
     * <p><b>What this cannot switch off is the client library's own retry</b>,
     * which replays a 429 or a 503 carrying {@code Retry-After} underneath this
     * class and is not configurable (D-T13). Those two are refusals the server
     * made <em>before</em> doing anything, so replaying one writes nothing
     * twice; a response that never arrives is not among them.
     */
    JsonNode postOnce(String url, JsonNode body) {
        return parse(callOnce("POST " + strip(url), () ->
                ClientRequest.builder(credential).URI(url).POST(body).build().executeStringAsync().join()));
    }

    /**
     * A JSON Patch write — the content type TFS requires of a work item write,
     * and the reason this connector can declare partial update at all (D-T8).
     */
    JsonNode patchDocument(String method, String url, JsonNode document) {
        return parse(call(method + " " + strip(url), () -> {
            ClientRequest.Builder builder = ClientRequest.builder(credential).URI(url);
            ClientRequest.Builder withBody = method.equals("POST")
                    ? builder.POST(document)
                    : builder.PATCH(document);
            return withBody.header(CustomHeader.JSON_PATCH).build().executeStringAsync().join();
        }));
    }

    JsonNode delete(String url) {
        return parse(call("DELETE " + strip(url), () ->
                ClientRequest.builder(credential).URI(url).DELETE().build().executeStringAsync().join()));
    }

    /** Streams a response body; the caller closes it (D16). */
    InputStream stream(String url) {
        return call("GET " + strip(url), () ->
                ClientRequest.builder(credential).URI(url).GET()
                        .header(CustomHeader.STREAM_ACCEPT).build().executeStreamAsync().join());
    }

    /**
     * Uploads bytes.
     *
     * <p><b>A source that is opened per attempt, never one stream.</b>
     * {@link #call} is under D19's protections and replays its request on a
     * transient failure (D35); a stream already read through would make the
     * second attempt POST nothing at all, TFS would answer with a fresh
     * attachment URL, and the platform would record that URL under the hash of
     * the whole file (see {@code AttachmentUpload}). Each stream this opens is
     * closed here, on every attempt and on every outcome.
     */
    JsonNode upload(String url, Supplier<InputStream> content) {
        return parse(call("POST " + strip(url), () -> {
            try (InputStream bytes = content.get()) {
                return ClientRequest.builder(credential).URI(url).POST(bytes)
                        .header(CustomHeader.STREAM).build().executeStringAsync().join();
            } catch (IOException e) {
                throw new TransientConnectorException("POST " + strip(url) + " failed", e);
            }
        }));
    }

    /**
     * One call under D19's three protections, with the classification the retry
     * tiers key on (D35).
     *
     * <p>The asynchronous variant is joined here rather than the library's
     * blocking one being used, and that is not a style choice: the blocking
     * variants rebuild a transport failure as {@code new AzDException(message)}
     * and drop its cause, so a dropped connection would reach the classifier as
     * a bare string. Joining leaves the {@link IOException} intact, which is the
     * one part of the classification that does not rest on text the server
     * chose (D-T13).
     */
    private <T> T call(String what, java.util.function.Supplier<T> request) {
        return guard.call(() -> guarded(what, request));
    }

    /** {@link #call} with the retry taken out (CMT-9). */
    private <T> T callOnce(String what, java.util.function.Supplier<T> request) {
        return guard.callOnce(() -> guarded(what, request));
    }

    private <T> T guarded(String what, java.util.function.Supplier<T> request) {
        {
            // What went out and how long it took, at DEBUG, at the one place
            // every request of this connector passes. This is the connector's
            // whole account of itself: without it, a flow making no progress
            // against TFS produced not one line naming a request, and the only
            // way to find out what the platform had actually asked for was a
            // packet capture or the server's own log — which, for a TFS
            // somebody else operates, is nobody here can read.
            //
            // `what` is a method and a path with its query string already
            // removed (see strip): the credential travels as a header and
            // never in a URL, so this is about noise rather than secrecy — but
            // building every message from paths alone is what makes "no token
            // in any log line" (D90, D91) checkable by inspection rather than
            // by trust. No response body is logged, for the same reason and
            // one more: a body is where an echoed authorization header
            // arrives.
            long startedAt = System.nanoTime();
            try {
                T answer = request.get();
                LOG.debug("{} -> ok in {} ms", what, millisSince(startedAt));
                return answer;
            } catch (CompletionException e) {
                throw reported(what, startedAt,
                        MsTfsFailures.classify(what, e.getCause() == null ? e : e.getCause()));
            } catch (ConnectorException e) {
                throw reported(what, startedAt, e);
            } catch (RuntimeException e) {
                throw reported(what, startedAt, MsTfsFailures.classify(what, e));
            }
        }
    }

    /**
     * The same refusal, with one DEBUG line saying which request met it.
     *
     * <p>Not louder than DEBUG on purpose: a refusal reaches an operator as an
     * incident, as the guard's own WARN once the retries are spent, or as the
     * job boundary's line — three places that already say it once. What this
     * adds is the request, which none of them carries and which is the whole
     * question when a mapping writes a field TFS will not take.
     */
    private static RuntimeException reported(String what, long startedAt, RuntimeException failure) {
        // The type and never the message, and the paragraph above is the whole
        // reason: a message MsTfsFailures.classify built is
        // `what + " failed: " + summarize(cause)`, and summarize carries up to
        // 512 characters of what TFS itself answered — the recorded
        // unauthenticated case is a 20 089-byte HTML sign-in page from a
        // gateway. The library's own 401 message also names the request URI
        // *with* its query string, which strip() removed from `what` two lines
        // above for exactly this reason; through getMessage() it comes back.
        LOG.debug("{} -> {} in {} ms", what, failure.getClass().getSimpleName(),
                millisSince(startedAt));
        return failure;
    }

    private static long millisSince(long startedAt) {
        return java.time.Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw new ConnectorException("TFS answered with a body that is not JSON", e);
        }
    }

    /**
     * A URL with its query string removed, for a failure message.
     *
     * <p>The credential travels as a header and never in a URL, so this is
     * about noise rather than about secrecy — but keeping messages built from
     * paths alone is what makes "no token in any message" (D90) something a
     * reader can check by inspection.
     */
    private static String strip(String url) {
        int mark = url.indexOf('?');
        return mark < 0 ? url : url.substring(0, mark);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
