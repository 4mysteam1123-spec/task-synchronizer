package org.tasksyncronizer.core.connector;

/**
 * The external system did not accept the request as authenticated (CONN-21).
 *
 * <p><b>Never an absence.</b> This is the one wrong answer the D8 surface
 * admits that would otherwise raise nothing, spend no retry and reach the
 * platform as a coherent "the records are gone" — a deployment whose secret had
 * been truncated once read a whole collection as having vanished. Classified as
 * its own type so that a connector cannot let it fall through to "no such
 * record" by omission, and so that the core can report it as what it is: a
 * refusal about the flow's credential, not about any record (OPS-3).
 *
 * <p>Permanent: a credential the server rejected is rejected on the next
 * attempt too.
 */
public class CredentialRefusedException extends ConnectorException {

    public CredentialRefusedException(String message) {
        super(message);
    }

    public CredentialRefusedException(String message, Throwable cause) {
        super(message, cause);
    }
}
