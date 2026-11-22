package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the D8 surface itself. The requirement "the core SHALL NOT require a
 * connector-specific extension to this surface" is only enforceable if the
 * surface is asserted somewhere — otherwise a method added for one external
 * system's convenience passes review as "just one more method".
 *
 * <p><b>Attachments are two methods, not four</b> (CONN-24): listing them left
 * because the core gets the same answer by mapping — a {@code kind:
 * attachmentRef} field arrives in the ordinary paged read the tick performs
 * anyway (LINK-27) — and removing one left because nothing calls it and nothing
 * will while the transfer takes nothing out of the collection (LINK-19). A
 * method with no caller is the same defect as a flag with no reader, which is
 * why neither was kept "for later".
 *
 * <p><b>Comments are three methods</b> (CMT-6), and none of them is gated by a
 * capability flag: a flag with no reader goes stale before its first reader, so
 * a system that carries no comments says so by refusing from {@code
 * listComments} and {@code addComment} — which costs one incident per pair
 * (CMT-10) and never an empty answer the platform would read as «this record
 * has none». {@code commentPresence} is the odd one of the three: it makes no
 * external call at all, and answers about a record the caller has already read.
 *
 * <p>The two revision methods (D83) are on the surface but capability-gated:
 * only a connector declaring {@code supportsRevisions} implements them, which
 * is why they are the only ones carrying a default. That distinction is
 * asserted too — a later method quietly given a default would make itself
 * optional for every connector, which is the closed surface leaking the other
 * way.
 */
class ConnectorSurfaceTest {

    @Test
    void declaresExactlyTheD8Surface() {
        Set<String> declared = Set.of(Connector.class.getMethods()).stream()
                .map(Method::getName)
                .collect(Collectors.toSet());

        assertThat(declared).containsExactlyInAnyOrder(
                "capabilities",
                "checkAccess",
                "listChanged",
                "listIds",
                "get",
                "create",
                "update",
                "delete",
                "downloadAttachment",
                "uploadAttachment",
                "commentPresence",
                "listComments",
                "addComment",
                "listRevisions",
                "getAtRevision");
    }

    @Test
    void addressesAnAttachmentDownloadByOneIdentifier() throws NoSuchMethodException {
        // CONN-24: the id the upload returned addresses the download by itself
        // — sferaTasks' storageId, TFS' attachment GUID — and a connector
        // needing anything more (TFS needs the file name for a query parameter)
        // fetches it privately rather than widening the surface.
        Method download = Connector.class.getMethod("downloadAttachment", String.class);

        assertThat(download.getParameterCount()).isEqualTo(1);
    }

    @Test
    void gatesOnlyTheRevisionMethodsBehindACapability() {
        Set<String> optional = Set.of(Connector.class.getMethods()).stream()
                .filter(Method::isDefault)
                .map(Method::getName)
                .collect(Collectors.toSet());

        assertThat(optional).containsExactlyInAnyOrder("listRevisions", "getAtRevision");
    }
}
