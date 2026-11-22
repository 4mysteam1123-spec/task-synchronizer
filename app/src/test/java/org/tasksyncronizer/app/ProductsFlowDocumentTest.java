package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.connectors.mstfs.MsTfsStub;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TSP-11: the pilot's document goes through the validating save path whole.
 *
 * <p><b>It is read from {@code config/flows/} and not from a copy in test
 * resources</b> (D-M23). There is no loader that reads a document off disk —
 * {@code FlowActivation} takes a {@code JsonNode} — so the file an operator will
 * carry to a deployment is checked by nothing unless a test opens that exact
 * file. A copy here would pass while the file shipped rots.
 *
 * <p><b>Both sides are real connectors behind WireMock</b> — and <em>not</em>
 * because validation compares native names with anything. It does not, and
 * cannot: schema discovery is gone, the platform reads no external system's
 * schema, and D9/D10 are withdrawn, which is exactly what TSP-11.2 below pins by
 * having a misspelt {@code KL.MilestoneDate} accepted. The reason is
 * {@code checkAccess}: activation makes one authenticated round trip against
 * each side before it schedules anything (CONN-22, D124), so a stub connector on
 * either side would leave the one thing this class does exercise about the
 * external systems — that the flow starts against them at all — untested.
 */
@Testcontainers
class ProductsFlowDocumentTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MsTfsStub tfs;
    private SferaTasksApiStub sfera;
    private WireMockServer tfsServer;
    private WireMockServer sferaServer;
    private ConfigurableApplicationContext context;

    @BeforeEach
    void setUp() {
        tfs = new MsTfsStub();
        tfsServer = MsTfsStub.startServing(tfs);

        sfera = new SferaTasksApiStub();
        sferaServer = SferaTasksApiStub.startServing(sfera);
        start();
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
        // The accepted document leaves an activated, scheduled flow behind; the
        // next test's context would resume it against the next test's stubs.
        TestDatabase.wipe(POSTGRES);
        if (tfsServer.isRunning()) {
            tfsServer.stop();
        }
        sferaServer.stop();
    }

    @Test
    @DisplayName("TSP-11.1: the document shipped in config/flows/ is accepted whole")
    void theShippedDocumentIsAccepted() {
        FlowAdminOutcome result = submit(shippedDocument());

        assertThat(result)
                .as("the pilot's document, read from the file an operator will carry, goes through the"
                        + " validating save path whole: the envelope, every registered section's"
                        + " schema and every section check that owns a rule the schema cannot"
                        + " express — table reversibility (D44), the address of each inline table,"
                        + " the arity of every resolve call. Native names are not among them and"
                        + " never reach an external system to be compared with (TSP-11.2)")
                .isInstanceOf(FlowAdminOutcome.Started.class);
        assertThat(((FlowAdminOutcome.Started) result).configVersion())
                .as("the flow's configuration version advances")
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("TSP-11.2: a native field the collection does not have is accepted, not refused")
    void aFieldTheExternalSystemDoesNotHaveIsAccepted() {
        ObjectNode document = shippedDocument();
        readEntryOf(document, "B").set("milestonesDate", MAPPER.createArrayNode()
                .add(MAPPER.createObjectNode().put("nativeField", "KL.MilestoneDate")));

        FlowAdminOutcome result = submit(document);

        assertThat(result)
                .as("the misspelling the analytical table carried for this very field. Nothing in the"
                        + " platform reads TFS's field catalogue any more, so nothing here can tell it"
                        + " from a correct name; the pilot's last defence against it is the composition"
                        + " check against the work item field registry (TSP-2), and after that the"
                        + " first cycle against the live collection")
                .isInstanceOf(FlowAdminOutcome.Started.class);
    }

    @Test
    @DisplayName("TSP-11.3: every violation is reported, not the first")
    void everyViolationIsReportedAtOnce() {
        ObjectNode document = shippedDocument();
        ((ObjectNode) enumMapOf(document).get("type")).put("Major Version", "productOrProgram");
        ((ObjectNode) readEntryOf(document, "B").get("type").get(0))
                .put("expression", "$mapEnum(`System.WorkItemType`, 'type')");

        FlowAdminOutcome result = submit(document);

        // Two faults of the section's own rules, deliberately — not one of them
        // and one the schema catches. A subtree its schema rejected is never
        // shown to the check that owns it, so mixing the two would prove only
        // that the schema ran.
        List<String> violations = detailsOf(result);
        assertThat(violations)
                .as("fixing a document one refusal per attempt turns saving it into a search")
                .hasSize(2);
        // Probed by two things neither refusal can borrow from the other. The
        // canonical field both faults are about is called `type`, and the arity
        // refusal names it — in its pointer and in the expression it quotes — so
        // «one violation containing `type`, one containing `$mapEnum`» is
        // satisfied by the arity refusal alone, and the assertion passed on a
        // save path that stopped at the first fault. The reversibility refusal
        // is the only one that can name the colliding canonical value.
        assertThat(violations)
                .anySatisfy(detail -> assertThat(detail).contains("productOrProgram"))
                .anySatisfy(detail -> assertThat(detail).contains("$mapEnum"));
    }

    @Test
    @DisplayName("TSP-5.2: a document carrying the removed `direction` key is refused by that key")
    void theRemovedDirectionKeyIsRefusedByName() {
        ObjectNode document = shippedDocument();
        ((ObjectNode) canonFieldsOf(document, "B").get("name")).put("direction", "readOnly");

        FlowAdminOutcome result = submit(document);

        assertThat(result)
                .as("`direction` left the mapping contract (D105, D118); a document still carrying it"
                        + " must be refused rather than read as a field only on read")
                .isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
        assertThat(detailsOf(result))
                .anySatisfy(detail -> assertThat(detail).contains("direction"));
    }

    @Test
    @DisplayName("TSP-7.1: a table collapsing two native values into one canonical is refused")
    void anIrreversibleTableIsRefusedNamingIt() {
        ObjectNode document = shippedDocument();
        ((ObjectNode) enumMapOf(document).get("type")).put("Major Version", "productOrProgram");

        FlowAdminOutcome result = submit(document);

        assertThat(result)
                .as("D44: two native values mapped onto one canonical value make the write back"
                        + " ambiguous, and the ambiguity would surface as a wrong status months later")
                .isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
        assertThat(detailsOf(result))
                .as("the refusal names the table, or an author has eight to search")
                .anySatisfy(detail -> assertThat(detail).contains("type"));
    }

    @Test
    @DisplayName("TSP-7.2: a document carrying the removed `enumTable` key is refused by that key")
    void theRemovedTableKeyIsRefusedByName() {
        ObjectNode document = shippedDocument();
        ((ObjectNode) canonFieldsOf(document, "B").get("releaseState")).put("enumTable", "releaseStates");

        FlowAdminOutcome result = submit(document);

        assertThat(result)
                .as("correspondences are addressed by canonical field code (MAP-3), so there is no"
                        + " table to name; a document still naming one is refused rather than read"
                        + " as a field with no correspondences at all")
                .isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
        assertThat(detailsOf(result))
                .anySatisfy(detail -> assertThat(detail).contains("enumTable"));
    }

    @Test
    @DisplayName("TSP-7.3: $mapEnum carrying the retired table argument is refused at save")
    void theRetiredMapEnumArgumentIsRefusedAtSave() {
        ObjectNode document = shippedDocument();
        ((ObjectNode) readEntryOf(document, "B").get("status").get(0))
                .put("expression",
                        "$mapEnum(`System.WorkItemType` & '/' & `System.State`, 'status')");

        FlowAdminOutcome result = submit(document);

        assertThat(result)
                .as("the retired call is still legal JSONata, and its second argument would now read"
                        + " as 'resolve backwards': a document that validates and puts the wrong"
                        + " canonical value into every record (MAP-3.8)")
                .isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
        assertThat(detailsOf(result))
                .anySatisfy(detail -> assertThat(detail).contains("$mapEnum"));
    }

    @Test
    @DisplayName("FA-9.2: a side whose system does not answer refuses the activation")
    void anUnreachableSideRefusesTheActivation() {
        tfsServer.stop();

        UUID flowId = Flows.create(context);
        assertThat(Flows.configure(context, flowId, shippedDocument()))
                .as("the document is saved before anything is activated: activation reads a stored"
                        + " document and never one handed to it (FA-1)")
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);

        FlowAdminOutcome result = Flows.start(context, flowId);

        assertThat(result)
                .as("a flow whose external system cannot be reached is not a flow that is working, and"
                        + " re-running the start is the documented answer")
                .isInstanceOf(FlowAdminOutcome.SystemUnavailable.class);
        FlowAdminOutcome.SystemUnavailable refusal = (FlowAdminOutcome.SystemUnavailable) result;
        assertThat(refusal.connector()).isEqualTo("msTfs");

        assertThat(context.getBean(FlowConfigRepository.class)
                .find(context.getBean(DSLContext.class), flowId))
                .as("the document stays stored, because that is what re-running the start reads;"
                        + " what did not happen is the scheduling")
                .isPresent();
        assertThat(context.getBean(FlowJobScheduler.class)
                .nextExecution(flowId, FlowJobKind.INITIAL_LOAD))
                .isEmpty();
    }

    // ----------------------------------------------------------------- setup

    /** The document as it is shipped, read from the file an operator carries. */
    private static ObjectNode shippedDocument() {
        return ShippedFlow.productsDocument();
    }

    private static ObjectNode readEntryOf(ObjectNode document, String side) {
        return (ObjectNode) mappingsOf(document, side).get("read");
    }

    private static ObjectNode enumMapOf(ObjectNode document) {
        return (ObjectNode) mappingsOf(document, "B").get("enumMap");
    }

    private static ObjectNode canonFieldsOf(ObjectNode document, String side) {
        return (ObjectNode) mappingsOf(document, side).get("canonFields");
    }

    private static JsonNode mappingsOf(ObjectNode document, String side) {
        return document.get("selections").get(ShippedFlow.SELECTION).get("mappings").get(side);
    }

    private static List<String> detailsOf(FlowAdminOutcome outcome) {
        assertThat(outcome).isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
        return ((FlowAdminOutcome.DocumentRejected) outcome).violations().stream()
                .map(ConfigViolation::toString)
                .toList();
    }

    /**
     * Заводит поток, подаёт ему документ и, если тот принят, запускает поток.
     *
     * <p>Отвергнутый документ возвращается отказом сохранения, а не отказом
     * активации: с появлением поверхности документ проверяется при подаче, до
     * всякой активации (FA-1.2), и попыток запустить поток, у которого документ
     * не сохранился, тут быть не должно.
     */
    private FlowAdminOutcome submit(JsonNode document) {
        UUID flowId = Flows.create(context);
        FlowAdminOutcome saved = Flows.configure(context, flowId, document);
        return saved instanceof FlowAdminOutcome.ConfigurationSaved
                ? Flows.start(context, flowId)
                : saved;
    }

    private void start() {
        context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        MsTfsSettings.COLLECTION_URL_VARIABLE + "=" + tfsServer.baseUrl(),
                        // Fake credentials; nothing in this repository reads a
                        // real one (D90, D91).
                        MsTfsSettings.PAT_VARIABLE + "=test-only-personal-access-token",
                        "SFERA_TASKS_BASE_URL=" + sferaServer.baseUrl(),
                        "SFERA_TASKS_TOKEN=test-only-bearer-token",
                        "tasksyncronizer.activation.initial-load-interval=PT1H",
                        "tasksyncronizer.orchestration.polling-interval=200ms")
                .run();
    }
}
