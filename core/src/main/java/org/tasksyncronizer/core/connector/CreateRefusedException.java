package org.tasksyncronizer.core.connector;

/**
 * The external system answered a {@code create} by saying it did not accept the
 * request, and so wrote nothing (CONN-26, D149).
 *
 * <p><b>"Nothing was created" is a claim only a connector can make</b>, because
 * only it saw the answer (D104). The core draws no such conclusion from a
 * refusal's permanence, its status or its text: an unnamed failure out of
 * {@code create} is read as "a counterpart may exist" (IL-8.2). The two
 * mistakes do not cost alike. A write that did land, read as a refusal, becomes
 * a second {@code create} and a silent duplicate (F13); a refusal read as an
 * uncertainty costs an operator a search.
 *
 * <p>So this is <b>never</b> raised once the system has accepted the request —
 * a {@code 2xx} whose body carries no identifier is exactly the case IL-8.2
 * exists to name, since the record may well be there. It <em>is</em> raised for
 * a draft the connector itself cannot build a request from: nothing went out.
 *
 * <p>The three refusals the contract already names stay themselves on
 * {@code create} — {@link FieldRefusedException}, {@link PermissionDeniedException}
 * and {@link CredentialRefusedException} each also mean the request was not
 * taken. A refusal by credentials is never this one (CONN-21): it is about the
 * account, not the record, and is settled somewhere else.
 *
 * <p>Permanent, which is why it is a plain {@link ConnectorException}: the same
 * draft is refused the same way on the next attempt.
 */
public class CreateRefusedException extends ConnectorException {

    public CreateRefusedException(String message) {
        super(message);
    }

    public CreateRefusedException(String message, Throwable cause) {
        super(message, cause);
    }
}
