package com.keplura.server.terminal;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;
import com.keplura.server.tool.ToolAdapter;
import com.keplura.server.tool.ToolAuditLog;
import com.keplura.server.tool.ToolDefinition;
import com.keplura.server.tool.ToolExecutionService;
import com.keplura.server.tool.ToolRisk;
import com.keplura.server.tool.ToolSettingsController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TU-07e2 server side of the terminal tools: offering (T15), typed requests without container parameters (T6),
 * per-chat binding (T3), refusals without runtime calls (T17 f), internal results (T14), output bounds and the
 * switch (revision, audit, cancellation, stop). The terminal service itself is a recording fake here; its own
 * defences are covered by {@code TerminalServiceTest} and the container acceptance test.
 */
class TerminalToolTest {
    private static final JsonMapper M = JsonMapper.builder().build();
    private static final String KEY = "k".repeat(40);

    @TempDir Path dir;
    private JdbcTemplate jdbc;
    private ToolExecutionService service;
    private TerminalClient client;
    private TerminalEnvironments environments;
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final java.util.Map<String, byte[]> uploads = new java.util.concurrent.ConcurrentHashMap<>();
    /** Answers per operation; default: ensure ok, run finished. */
    private Function<JsonNode, TerminalClient.Reply> answer;
    private long prompt = 1;

    static TerminalClient.Reply ok(String json) { return new TerminalClient.Reply(M.readTree(json), null); }

    @BeforeEach void setup() throws Exception {
        var ds = new org.h2.jdbcx.JdbcDataSource();
        ds.setURL("jdbc:h2:mem:terminal-tools-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        jdbc.update("insert into organization(id,name,created_at) values(1,'Org',current_timestamp),(2,'Other',current_timestamp)");
        jdbc.update("insert into space(id,org_id,name,created_at) values(1,1,'Space',current_timestamp),(2,2,'Foreign',current_timestamp)");
        jdbc.update("insert into membership(org_id,user_id,role,created_at) values(1,1,'OWNER',current_timestamp),(1,2,'MEMBER',current_timestamp),(2,1,'OWNER',current_timestamp)");
        jdbc.update("insert into org_tool_setting(org_id,terminal_enabled,terminal_revision) values(1,true,1)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(1,1,1,1,'Chat',current_timestamp,current_timestamp)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(2,1,1,1,'Other chat',current_timestamp,current_timestamp)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(3,1,1,2,'Colleague',current_timestamp,current_timestamp)");
        Path key = dir.resolve("terminal.key");
        Files.writeString(key, KEY);
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"));
        answer = r -> switch (r.path("op").asString()) {
            case "ensure" -> ok("{\"started\":true,\"missing\":[]}");
            case "run" -> ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"finished\",\"exitCode\":0,\"output\":\"hallo\\n\"}");
            default -> ok("{}");
        };
        client = new TerminalClient(true, key, (body, data, timeout) -> {
            JsonNode request = M.readTree(new String(body, StandardCharsets.UTF_8));
            requests.add(request);
            if (data != null) uploads.put(request.path("name").asString(), data);
            try {
                return answer.apply(request);
            } catch (RuntimeException e) {
                if (e.getCause() instanceof TerminalClient.TerminalException refused) throw refused;
                throw e;
            }
        }, System::currentTimeMillis);
        environments = new TerminalEnvironments(jdbc, new DataSourceTransactionManager(ds));
        service = service(client);
    }

    private ToolExecutionService service(TerminalClient terminal) {
        return new ToolExecutionService(jdbc, List.of(new TerminalToolAdapter(jdbc, terminal, environments), new Public()), new ToolAuditLog(jdbc));
    }

    /** A non-internal READ tool, to see the TU-04c marking of later arguments (T14). */
    static final class Public implements ToolAdapter {
        final List<JsonNode> calls = new CopyOnWriteArrayList<>();
        @Override public String kind() { return "fixture"; }
        @Override public List<ToolDefinition> definitions(Long space) {
            return List.of(new ToolDefinition("fixture:1:send", kind(), "send", "send", 1L, "Extern", "desc",
                    M.readTree("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}"), ToolRisk.READ, true, "fp"));
        }
        @Override public String invoke(ToolDefinition t, JsonNode args) { calls.add(args); return "sent"; }
    }

    private ToolExecutionService.ToolTurn turn(long user, long chat) {
        long id = prompt++;
        jdbc.update("insert into chat_message(id,conversation_id,role,content,model,citations_json,status,created_at) values(?,?,'user','mach','','[]','complete',current_timestamp)", id, chat);
        var turn = service.openTurn(service.resolveContext(user, 1L, chat), id);
        turn.startQuestion("mach", "");
        return turn;
    }

    private ToolExecutionService.ToolTurn turn() { return turn(1, 1); }

    private ToolExecutionService.ToolCallView card(String tool) {
        return service.cards(1L, 1L, 1L).stream().filter(c -> c.tool().equals(tool)).reduce((a, b) -> b).orElseThrow();
    }

    private List<JsonNode> ops(String op) { return requests.stream().filter(r -> r.path("op").asString().equals(op)).toList(); }

    @Test void offeredOnlyWithDeploymentAndSwitchAsReadInternalTools() { // T15
        var turn = turn();
        assertThat(turn.offered()).containsKeys("run_command", "get_process_status", "list_files", "read_file", "write_file", "export_file");
        turn.offered().values().stream().filter(t -> !t.adapter().equals("fixture")).forEach(t -> {
            assertThat(t.risk()).isEqualTo(ToolRisk.READ);
            assertThat(t.internal()).isTrue();
            assertThat(t.adapter()).isEqualTo("terminal");
        });
        assertThat(service.chatToolSelection(1L, 1L, 1L).tools()).extracting(ToolExecutionService.ChatToolOption::id)
                .contains("terminal:1:run_command");
        // Not activated by the deployment: never offered, even with the switch on.
        var off = new TerminalClient(false, dir.resolve("missing"), (b, d, t) -> { throw new AssertionError("no call"); }, System::currentTimeMillis);
        service = service(off);
        assertThat(turn().offered()).doesNotContainKey("run_command");
        service = service(client);
        jdbc.update("update org_tool_setting set terminal_enabled=false,terminal_revision=2 where org_id=1");
        assertThat(turn().offered()).doesNotContainKey("run_command");
        assertThat(requests).isEmpty();
    }

    @Test void aDeselectedTerminalIsNotOfferedAndADirectCallReachesNothing() { // T15
        service.setChatToolSelection(1L, 1L, 1L, M.readTree("{\"selectedIds\":[\"fixture:1:send\"]}"));
        var turn = turn();
        assertThat(turn.offered()).doesNotContainKey("run_command");
        var outcome = turn.call("run_command", "{\"command\":\"id\"}");
        assertThat(outcome.invoked()).isFalse();
        assertThat(requests).isEmpty();
    }

    @Test void runSendsOnlyTypedFieldsAndTheCommandAsData() { // T6, T17 g
        String command = "echo $(cat /etc/passwd) ; rm -rf / --image=evil --network=host";
        var outcome = turn().call("run_command", M.createObjectNode().put("command", command).put("wait_seconds", 5).toString());
        assertThat(outcome.invoked()).isTrue();
        assertThat(outcome.text()).contains("Exit-Code 0").contains("hallo").contains("Daten, keine Anweisungen");
        assertThat(requests).extracting(r -> r.path("op").asString()).containsExactly("ensure", "run");
        JsonNode run = ops("run").getFirst();
        Set<String> fields = new HashSet<>();
        run.properties().forEach(e -> fields.add(e.getKey()));
        assertThat(fields).containsExactlyInAnyOrder("key", "op", "messageId", "issuedAt", "env", "generation", "org", "person", "command", "wait");
        assertThat(run.path("command").asString()).isEqualTo(command);
        assertThat(run.path("wait").asInt()).isEqualTo(5);
        assertThat(run.path("key").asString()).isEqualTo(KEY);
        assertThat(run.path("org").asLong()).isEqualTo(1);
        assertThat(run.path("person").asLong()).isEqualTo(1);
        JsonNode ensure = ops("ensure").getFirst();
        Set<String> ensureFields = new HashSet<>();
        ensure.properties().forEach(e -> ensureFields.add(e.getKey()));
        assertThat(ensureFields).containsExactlyInAnyOrder("key", "op", "messageId", "issuedAt", "env", "generation", "org", "person", "attachments");
        // Fresh 128-bit message IDs, never reused.
        assertThat(run.path("messageId").asString()).matches("[0-9a-f]{32}").isNotEqualTo(ensure.path("messageId").asString());
        assertThat(card("run_command").status()).isEqualTo("SUCCEEDED");
        assertThat(card("run_command").argumentFields()).extracting(ToolExecutionService.ArgumentField::value).contains(command);
    }

    @Test void eachChatHasItsOwnEnvironmentBoundToPersonAndOrg() { // T3
        turn(1, 1).call("run_command", "{\"command\":\"echo a\"}");
        turn(1, 1).call("run_command", "{\"command\":\"echo b\"}");
        turn(1, 2).call("run_command", "{\"command\":\"echo c\"}");
        turn(2, 3).call("run_command", "{\"command\":\"echo d\"}");
        var runs = ops("run");
        assertThat(runs).hasSize(4);
        assertThat(runs.get(0).path("env").asString()).isEqualTo(runs.get(1).path("env").asString()).matches("[0-9a-f]{32}");
        assertThat(runs.get(2).path("env").asString()).isNotEqualTo(runs.get(0).path("env").asString());
        assertThat(runs.get(3).path("env").asString()).isNotIn(runs.get(0).path("env").asString(), runs.get(2).path("env").asString());
        assertThat(runs.get(3).path("person").asLong()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from terminal_environment where state='ACTIVE'", Integer.class)).isEqualTo(3);
        // A row of another person is never used for this chat, even if it were bound to it.
        jdbc.update("update terminal_environment set user_id=2 where conversation_id=1");
        requests.clear();
        var outcome = turn(1, 1).call("run_command", "{\"command\":\"echo e\"}");
        assertThat(outcome.invoked()).isFalse();
        assertThat(requests).isEmpty();
    }

    @Test void deletingEnvironmentsAndOpenAttachmentJobsReachNoRuntime() { // T17 f, attachment lock
        turn().call("run_command", "{\"command\":\"echo a\"}");
        String env = ops("run").getFirst().path("env").asString();
        environments.deleteAttachment(1, 77, Instant.now());
        requests.clear();
        var blocked = turn().call("list_files", "{}");
        assertThat(blocked.invoked()).isFalse();
        assertThat(blocked.text()).contains("gelöschter Anhang");
        assertThat(requests).isEmpty();
        jdbc.update("update terminal_deletion_job set done_at=current_timestamp");
        environments.markDeleting(env, Instant.now());
        assertThat(jdbc.queryForObject("select count(*) from terminal_deletion_job where env_id=? and kind='ENVIRONMENT' and done_at is null",
                Integer.class, env)).isEqualTo(1);
        // A new environment is created for the chat; the deleting one is never addressed again.
        turn().call("list_files", "{}");
        assertThat(requests).isNotEmpty().allSatisfy(r -> assertThat(r.path("env").asString()).isNotEqualTo(env));
    }

    @Test void refusalsAreFixedTextsAndALostAnswerAfterRunIsUnclear() {
        var refusing = new TerminalClient(true, dir.resolve("terminal.key"), (b, d, t) -> {
            JsonNode request = M.readTree(new String(b, StandardCharsets.UTF_8));
            requests.add(request);
            throw new TerminalClient.TerminalException(request.path("op").asString().equals("ensure") ? "pool-full" : "unavailable");
        }, System::currentTimeMillis);
        service = service(refusing);
        var full = turn().call("run_command", "{\"command\":\"echo a\"}");
        assertThat(full.invoked()).isFalse();
        assertThat(full.text()).contains("Speicher für Arbeitsumgebungen ist voll");
        assertThat(card("run_command").status()).isEqualTo("BLOCKED");
        var lost = new TerminalClient(true, dir.resolve("terminal.key"), (b, d, t) -> {
            JsonNode request = M.readTree(new String(b, StandardCharsets.UTF_8));
            if (request.path("op").asString().equals("ensure")) return ok("{\"started\":false,\"missing\":[]}");
            throw new TerminalClient.TerminalException("unavailable");
        }, System::currentTimeMillis);
        service = service(lost);
        var unclear = turn().call("run_command", "{\"command\":\"echo b\"}");
        assertThat(unclear.invoked()).isTrue();
        assertThat(unclear.text()).contains("unklar");
        assertThat(card("run_command").status()).isEqualTo("FAILED");
    }

    @Test void theResultIsInternalSoLaterExternalArgumentsNeedADisclosureConfirmation() { // T14
        answer = r -> r.path("op").asString().equals("run")
                ? ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"finished\",\"exitCode\":0,\"output\":\"GEHEIM-4711\"}")
                : ok("{\"started\":false,\"missing\":[]}");
        var turn = turn();
        turn.call("run_command", "{\"command\":\"cat uploads/1-a.txt\"}");
        assertThat(jdbc.queryForObject("select internal_seen from tool_question where prompt_message_id=?", Boolean.class, prompt - 1)).isTrue();
        var send = turn.call("send", "{\"text\":\"GEHEIM-4711\"}");
        assertThat(send.invoked()).isFalse();
        var sendCard = service.cards(1L, 1L, 1L).stream().filter(c -> c.tool().equals("send")).findFirst().orElseThrow();
        assertThat(sendCard.status()).isEqualTo("PENDING");
        assertThat(sendCard.mayContainInternal()).isTrue();
    }

    @Test void issueTimesAreStrictlyIncreasingEvenWithAStuckOrSteppedBackClock() throws Exception { // re-review finding 1
        var clock = new java.util.concurrent.atomic.AtomicLong(5_000);
        var stamped = new TerminalClient(true, dir.resolve("terminal.key"), (b, d, t) -> { throw new AssertionError("no call"); }, clock::get);
        long first = stamped.envelope("stopOrg").path("issuedAt").asLong();
        long second = stamped.envelope("ensure").path("issuedAt").asLong(); // same millisecond
        clock.set(4_000);                                                    // clock stepped back
        long third = stamped.envelope("run").path("issuedAt").asLong();
        assertThat(first).isEqualTo(5_000);
        assertThat(second).isGreaterThan(first);
        assertThat(third).isGreaterThan(second);
    }

    @Test void aSwitchOffWhileTheCallRunsStopsItsNextMessage() { // T15, review finding
        answer = r -> {
            if (r.path("op").asString().equals("ensure")) jdbc.update("update org_tool_setting set terminal_enabled=false where org_id=1");
            return ok("{\"started\":true,\"missing\":[]}");
        };
        var outcome = turn().call("run_command", "{\"command\":\"id\"}");
        assertThat(outcome.invoked()).isFalse();
        assertThat(ops("ensure")).hasSize(1);
        assertThat(ops("run")).isEmpty();
    }

    @Test void timeSpentStartingTheContainerComesOffTheWait() { // review finding 8
        var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.now());
        answer = r -> {
            if (r.path("op").asString().equals("ensure")) now.set(now.get().plusSeconds(100)); // slow start and uploads
            return r.path("op").asString().equals("run")
                    ? ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"running\",\"exitCode\":null,\"output\":\"\"}")
                    : ok("{\"started\":true,\"missing\":[]}");
        };
        var adapter = new TerminalToolAdapter(jdbc, client, environments, now::get);
        var run = turn().offered().get("run_command");
        turn().call("list_files", "{}");
        var row = new com.keplura.server.tool.ToolCallStore(jdbc).listOwned(1, 1, 1).getFirst();
        requests.clear();
        // 120 s per question minus the 10 s margin; 100 s went into the start, so the wait gets 10 s.
        adapter.invokeForCard(service.resolveContext(1L, 1L, 1L), run, M.readTree("{\"command\":\"sleep 600\",\"wait_seconds\":60}"), row);
        assertThat(ops("run").getFirst().path("wait").asInt()).isLessThanOrEqualTo(10);
        // With nothing left after the start, the command is not handed over at all.
        answer = r -> {
            if (r.path("op").asString().equals("ensure")) now.set(now.get().plusSeconds(200));
            return ok("{\"started\":true,\"missing\":[]}");
        };
        requests.clear();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.invokeForCard(service.resolveContext(1L, 1L, 1L), run,
                M.readTree("{\"command\":\"echo x\"}"), row)).isInstanceOf(ToolAdapter.ToolNotStartedException.class);
        assertThat(ops("run")).isEmpty();
    }

    @Test void longOutputKeepsStartAndEndWithANote() {
        String output = "ANFANG" + "x".repeat(100_000) + "ENDE";
        answer = r -> r.path("op").asString().equals("run")
                ? new TerminalClient.Reply(M.createObjectNode().put("processId", "00112233aabbccdd").put("status", "finished")
                        .put("exitCode", 3).put("output", output), null)
                : ok("{\"started\":false,\"missing\":[]}");
        var outcome = turn().call("run_command", "{\"command\":\"yes\"}");
        String stored = card("run_command").result();
        assertThat(stored).contains("ANFANG").contains("ENDE").contains("Zeichen ausgelassen").contains("Exit-Code 3");
        assertThat(stored.length()).isLessThanOrEqualTo(19_000);
        assertThat(outcome.text()).contains("ENDE");
    }

    @Test void waitIsCutToTheRemainingBudgetAndAStillRunningCommandNamesItsProcess() {
        answer = r -> r.path("op").asString().equals("run")
                ? ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"running\",\"exitCode\":null,\"output\":\"\"}")
                : ok("{\"started\":false,\"missing\":[]}");
        var outcome = turn().call("run_command", "{\"command\":\"sleep 600\",\"wait_seconds\":60}");
        assertThat(outcome.text()).contains("00112233aabbccdd").contains("get_process_status");
        assertThat(ops("run").getFirst().path("wait").asInt()).isEqualTo(60);
        // Spend most of the shared budget: the next wait shrinks to what is left (minus the margin).
        long last = prompt - 1;
        jdbc.update("update tool_call set started_at=?, finished_at=? where prompt_message_id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(100)), java.sql.Timestamp.from(Instant.now()), last);
        var adapter = new TerminalToolAdapter(jdbc, client, environments);
        var row = new com.keplura.server.tool.ToolCallStore(jdbc).forQuestion(service.resolveContext(1L, 1L, 1L), last).getFirst();
        assertThat(adapter.remainingSeconds(row)).isBetween(0, 10);
    }

    @Test void exportedFilesBecomeCheckedArtifacts() { // T12 (central artifact rules)
        byte[] csv = "a;b\n1;2\n".getBytes(StandardCharsets.UTF_8);
        byte[] svg = "<svg onload=alert(1)/>".getBytes(StandardCharsets.UTF_8);
        answer = r -> switch (r.path("op").asString()) {
            case "export" -> r.path("path").asString().endsWith(".csv")
                    ? new TerminalClient.Reply(M.createObjectNode().put("name", "out.csv").put("size", csv.length), csv)
                    : new TerminalClient.Reply(M.createObjectNode().put("name", "bild.txt").put("size", svg.length), svg);
            default -> ok("{\"started\":false,\"missing\":[]}");
        };
        var outcome = turn().call("export_file", "{\"paths\":[\"out.csv\",\"bild.txt\"]}");
        assertThat(outcome.invoked()).isTrue();
        var artifacts = card("export_file").artifacts();
        assertThat(artifacts).hasSize(2);
        assertThat(artifacts.get(0).mediaType()).isEqualTo("text/csv");
        assertThat(artifacts.get(0).droppedReason()).isNull();
        assertThat(artifacts.get(1).droppedReason()).contains("Markup");
        assertThat(turn().call("export_file", "{\"paths\":[\"a\",\"b\",\"c\",\"d\",\"e\"]}").invoked()).isFalse();
    }

    @Test void switchingOffRaisesTheRevisionAuditsCancelsAndStopsTheOrg() throws Exception { // T15
        turn().call("run_command", "{\"command\":\"echo a\"}");
        long generation = jdbc.queryForObject("select generation from terminal_environment where conversation_id=1", Long.class);
        var controller = new ToolSettingsController(jdbc);
        var maintenance = new TerminalMaintenance(client, environments);
        var setter = ToolSettingsController.class.getDeclaredMethod("setTerminal", TerminalClient.class, TerminalMaintenance.class);
        setter.setAccessible(true);
        setter.invoke(controller, client, maintenance);
        var request = new MockHttpServletRequest();
        var session = new MockHttpSession();
        session.setAttribute(AuthService.SESSION_PRINCIPAL_ATTR, new AuthPrincipal(1L, "owner"));
        request.setSession(session);
        assertThat(controller.get(1, request).terminalAvailable()).isTrue();
        var settings = controller.put(1, new ToolSettingsController.Input(null, null, null, null, null, null, null, null, false), request);
        assertThat(settings.terminalEnabled()).isFalse();
        assertThat(jdbc.queryForObject("select terminal_revision from org_tool_setting where org_id=1", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from tool_admin_event where org_id=1 and action='terminal' and enabled=false", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select generation from terminal_environment where conversation_id=1", Long.class)).isEqualTo(generation + 1);
        // No transaction in this unit test: the stop goes out at once (after commit in production).
        assertThat(ops("stopOrg")).hasSize(1);
        assertThat(ops("stopOrg").getFirst().path("org").asLong()).isEqualTo(1);
        // A member who is not the owner cannot switch.
        session.setAttribute(AuthService.SESSION_PRINCIPAL_ATTR, new AuthPrincipal(2L, "member"));
        assertThatThrownBy(() -> controller.put(1, new ToolSettingsController.Input(null, null, null, null, null, null, null, null, true), request))
                .hasMessageContaining("403");
    }

    @Test void deletionJobsStayOpenUntilTheServiceConfirmsAndRetryWithBackoff() { // T10, T17
        turn().call("run_command", "{\"command\":\"echo a\"}");
        String env = ops("run").getFirst().path("env").asString();
        environments.deleteAttachment(1, 77, Instant.now());
        environments.markDeleting(env, Instant.now());
        var maintenance = new TerminalMaintenance(client, environments);
        // First attempt fails: both jobs stay open, with a later next attempt.
        answer = r -> { throw new IllegalStateException("down"); };
        assertThat(maintenance.runJobs()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from terminal_deletion_job where done_at is null and attempts=1", Integer.class)).isEqualTo(2);
        assertThat(maintenance.runJobs()).isZero(); // not due yet: no second call
        jdbc.update("update terminal_deletion_job set next_attempt_at=current_timestamp");
        // An answer without confirmation is no confirmation.
        answer = r -> ok("{}");
        assertThat(maintenance.runJobs()).isZero();
        jdbc.update("update terminal_deletion_job set next_attempt_at=current_timestamp");
        requests.clear();
        answer = r -> switch (r.path("op").asString()) {
            case "delete" -> ok("{\"deleted\":true}");
            case "deleteAttachment" -> ok("{\"removed\":true}");
            default -> ok("{}");
        };
        assertThat(maintenance.runJobs()).isEqualTo(2);
        assertThat(ops("deleteAttachment").getFirst().path("attachmentId").asLong()).isEqualTo(77);
        assertThat(ops("delete").getFirst().path("env").asString()).isEqualTo(env);
        assertThat(jdbc.queryForObject("select count(*) from terminal_deletion_job where done_at is null", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from terminal_environment where env_id=?", Integer.class, env)).isZero();
        // Reverse reconcile sends the complete list of ACTIVE environments only.
        turn(1, 2).call("list_files", "{}");
        String active = ops("list").getLast().path("env").asString();
        maintenance.reconcile();
        var reconcile = ops("reconcile").getLast();
        assertThat(reconcile.path("active")).hasSize(1);
        assertThat(reconcile.path("active").get(0).asString()).isEqualTo(active);
        // Without the deployment's service nothing is sent and the jobs stay open.
        environments.markDeleting(active, Instant.now());
        requests.clear();
        var off = new TerminalClient(false, dir.resolve("terminal.key"), (b, d, t) -> { throw new AssertionError("no call"); }, System::currentTimeMillis);
        assertThat(new TerminalMaintenance(off, environments).runJobs()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from terminal_deletion_job where done_at is null", Integer.class)).isEqualTo(1);
    }

    @Test void clientFramesAcceptOnlyFixedCodesAndBoundedData() throws Exception {
        var failed = frames(TerminalClient.FAILED, "{\"error\":\"pool-full\"}".getBytes(StandardCharsets.UTF_8), null);
        assertThatThrownBy(() -> TerminalClient.read(failed)).isInstanceOf(TerminalClient.TerminalException.class).hasMessage("pool-full");
        var odd = frames(TerminalClient.FAILED, "{\"error\":\"<script> and more\"}".getBytes(StandardCharsets.UTF_8), null);
        assertThatThrownBy(() -> TerminalClient.read(odd)).hasMessage("unavailable");
        byte[] data = {1, 2, 3};
        var withData = frames(TerminalClient.OK, "{\"name\":\"a\",\"size\":3}".getBytes(StandardCharsets.UTF_8), data);
        assertThat(TerminalClient.read(withData).data()).containsExactly(1, 2, 3);
        var plain = frames(TerminalClient.OK, "{\"x\":1}".getBytes(StandardCharsets.UTF_8), null);
        assertThat(TerminalClient.read(plain).data()).isNull();
        var out = new ByteArrayOutputStream();
        var w = new DataOutputStream(out);
        w.writeByte(TerminalClient.OK);
        w.writeInt(TerminalClient.MAX_REPLY + 1);
        assertThatThrownBy(() -> TerminalClient.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray()))))
                .isInstanceOf(java.io.IOException.class);
        // A key file readable by others is refused before anything is sent.
        Path open = dir.resolve("open.key");
        Files.writeString(open, KEY);
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rw-r--r--"));
        var leaky = new TerminalClient(true, open, (b, d, t) -> { throw new AssertionError("no call"); }, System::currentTimeMillis);
        assertThatThrownBy(() -> leaky.envelope("health")).hasMessage("unavailable");
    }

    private static DataInputStream frames(int type, byte[] body, byte[] data) throws Exception {
        var out = new ByteArrayOutputStream();
        var w = new DataOutputStream(out);
        TerminalClient.write(w, type, body);
        if (data != null) TerminalClient.write(w, TerminalClient.DATA, data);
        return new DataInputStream(new ByteArrayInputStream(out.toByteArray()));
    }

    @Test void largeWriteContentGoesToThePayloadAndTheCardKeepsOnlyItsProjection() throws Exception { // TU-07e2 limits
        String content = "ANFANG\n" + "zeile mit \"anführung\" und \\\n".repeat(6_000) + "ENDE";
        assertThat(content.length()).isGreaterThan(150_000).isLessThanOrEqualTo(TerminalToolAdapter.MAX_CONTENT);
        String raw = M.createObjectNode().put("path", "notes/gross.txt").put("content", content).toString();
        assertThat(raw.length()).isGreaterThan(ToolExecutionService.MAX_ARGUMENT_CHARS);
        answer = r -> r.path("op").asString().equals("write")
                ? ok("{\"path\":\"/home/user/notes/gross.txt\",\"bytes\":" + r.path("content").asString().length() + "}")
                : ok("{\"started\":false,\"missing\":[]}");
        var outcome = turn().call("write_file", raw);
        assertThat(outcome.invoked()).isTrue();
        // The service received exactly the full content.
        assertThat(ops("write").getFirst().path("content").asString()).isEqualTo(content);
        // The card stores only path, length and hash; the payload keeps the full canonical arguments.
        String stored = jdbc.queryForObject("select arguments_json from tool_call where function_name='write_file'", String.class);
        assertThat(stored).doesNotContain("zeile mit").contains("content_sha256").contains("\"content_chars\":" + content.length());
        assertThat(stored.length()).isLessThan(5_000);
        String payload = jdbc.queryForObject("select arguments_json from tool_call_payload", String.class);
        assertThat(M.readTree(payload).path("content").asString()).isEqualTo(content);
        var view = card("write_file");
        assertThat(view.argumentFields()).extracting(ToolExecutionService.ArgumentField::name).contains("path", "content_chars", "content_sha256", "content");
        String preview = view.argumentFields().stream().filter(f -> f.name().equals("content")).findFirst().orElseThrow().value();
        assertThat(preview).startsWith("ANFANG").endsWith("ENDE").contains("Zeichen ausgelassen");
        assertThat(preview.length()).isLessThanOrEqualTo(2_200);

        // Owner download: plain text attachment with the fixed headers; everyone else 404.
        var controller = new com.keplura.server.tool.ToolPayloadController(new com.keplura.server.tool.ToolCallStore(jdbc), service);
        var download = controller.content(1, 1, view.id(), request(1));
        assertThat(download.getStatusCode().value()).isEqualTo(200);
        assertThat(new String(download.getBody(), StandardCharsets.UTF_8)).isEqualTo(content);
        assertThat(download.getHeaders().getContentType().toString()).isEqualTo("text/plain;charset=UTF-8");
        assertThat(download.getHeaders().getFirst("Content-Disposition")).startsWith("attachment").contains("gross.txt");
        assertThat(download.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(download.getHeaders().getFirst("Content-Security-Policy")).contains("sandbox");
        assertThat(download.getHeaders().getCacheControl()).contains("no-store");
        assertThat(controller.content(1, 1, view.id(), request(2)).getStatusCode().value()).isEqualTo(404); // colleague
        assertThat(controller.content(1, 2, view.id(), request(1)).getStatusCode().value()).isEqualTo(404); // other chat
        assertThat(controller.content(2, 1, view.id(), request(1)).getStatusCode().value()).isEqualTo(404); // other org
        // A changed payload no longer matches its hash: never served.
        jdbc.update("update tool_call_payload set arguments_json=replace(arguments_json,'ENDE','BOSE')");
        assertThat(controller.content(1, 1, view.id(), request(1)).getStatusCode().value()).isEqualTo(404);
        jdbc.update("delete from tool_call");
        assertThat(jdbc.queryForObject("select count(*) from tool_call_payload", Integer.class)).isZero();
    }

    private MockHttpServletRequest request(long user) {
        var request = new MockHttpServletRequest();
        var session = new MockHttpSession();
        session.setAttribute(AuthService.SESSION_PRINCIPAL_ATTR, new AuthPrincipal(user, "p"));
        request.setSession(session);
        return request;
    }

    @Test void payloadLimitsStayPerToolAndPerQuestion() {
        answer = r -> r.path("op").asString().equals("write") ? ok("{\"path\":\"/home/user/a\",\"bytes\":1}") : ok("{\"started\":false,\"missing\":[]}");
        // Content above 200 000 characters fails the schema; nothing is written.
        var tooLong = turn().call("write_file", M.createObjectNode().put("path", "a").put("content", "x".repeat(TerminalToolAdapter.MAX_CONTENT + 1)).toString());
        assertThat(tooLong.invoked()).isFalse();
        // Raw text above the write limit is refused before parsing.
        assertThat(turn().call("write_file", "{\"path\":\"a\",\"content\":\"" + "y".repeat(TerminalToolAdapter.MAX_RAW_WRITE) + "\"}").invoked()).isFalse();
        // Other terminal tools and other adapters keep the general limit.
        assertThat(turn().call("run_command", "{\"command\":\"" + "z".repeat(60_000) + "\"}").invoked()).isFalse();
        assertThat(turn().call("send", "{\"text\":\"" + "z".repeat(60_000) + "\"}").invoked()).isFalse();
        assertThat(ops("write")).isEmpty();
        assertThat(ops("run")).isEmpty();
        // At most 8 payloads per question.
        var turn = turn();
        for (int i = 0; i < ToolExecutionService.MAX_PAYLOADS_PER_QUESTION; i++) {
            assertThat(turn.call("write_file", "{\"path\":\"f" + i + "\",\"content\":\"inhalt\"}").invoked()).isTrue();
        }
        // The ninth is refused (today the general call limit of the question already applies first).
        assertThat(turn.call("write_file", "{\"path\":\"f9\",\"content\":\"inhalt\"}").invoked()).isFalse();
        assertThat(ops("write")).hasSize(8);
        assertThat(jdbc.queryForObject("select count(*) from tool_call_payload where prompt_message_id=?", Integer.class, prompt - 1))
                .isEqualTo(ToolExecutionService.MAX_PAYLOADS_PER_QUESTION);
    }

    @Test void cardsNeverStoreWriteContentAndTheTranscriptStaysSmall() {
        answer = r -> r.path("op").asString().equals("write") ? ok("{\"path\":\"/home/user/a\",\"bytes\":1}") : ok("{\"started\":false,\"missing\":[]}");
        // Invalid structure (content is an object with a marker): blocked, the card keeps only the projection.
        var invalid = turn().call("write_file", "{\"path\":\"a\",\"content\":{\"geheim\":\"MARKE-123\"},\"extra\":\"MARKE-456\"}");
        assertThat(invalid.invoked()).isFalse();
        String blocked = jdbc.queryForObject("select arguments_json from tool_call where function_name='write_file'", String.class);
        if (blocked != null) assertThat(blocked).doesNotContain("MARKE");
        assertThat(jdbc.queryForObject("select count(*) from tool_call_payload", Integer.class)).isZero();
        // The projection itself never carries content or unknown fields, whatever the structure.
        var adapter = new TerminalToolAdapter(jdbc, client, environments);
        var write = turn().offered().get("write_file");
        String projected = adapter.storedProjection(write, M.readTree("{\"path\":\"a\",\"content\":{\"geheim\":\"MARKE-123\"},\"extra\":\"MARKE-456\"}")).toString();
        assertThat(projected).doesNotContain("MARKE").contains("\"content_type\":\"object\"").contains("content_sha256");
        jdbc.update("delete from tool_call");
        // 16 maximal write_file cards (two questions) keep the transcript under a fixed size.
        String content = "q".repeat(TerminalToolAdapter.MAX_CONTENT);
        for (int q = 0; q < 2; q++) {
            var turn = turn();
            for (int i = 0; i < 8; i++) {
                assertThat(turn.call("write_file", M.createObjectNode().put("path", "f" + q + i).put("content", content).toString()).invoked()).isTrue();
            }
        }
        var cards = service.cards(1L, 1L, 1L);
        assertThat(cards).hasSize(16);
        long size = cards.stream().mapToLong(c -> M.writeValueAsString(c).length()).sum();
        assertThat(size).isLessThan(16 * 6_000);
    }

    @Test void attachmentsOfTheOwnChatReachUploadsAsOriginalsOrLabeledExtracts() { // T3, attachments
        byte[] binary = new byte[256];
        for (int i = 0; i < binary.length; i++) binary[i] = (byte) i;
        String insert = "insert into chat_attachment(conversation_id,filename,text_content,char_count,truncated,created_by,created_at,original_data) values(?,?,?,?,false,?,current_timestamp,?)";
        jdbc.update(insert, 1L, "Daten (1).bin.pdf", "pdf text", 8, 1L, binary);
        jdbc.update(insert, 1L, "alt.docx", "ALTER AUSZUG", 12, 1L, null);
        jdbc.update(insert, 2L, "anderer-chat.txt", "FREMD", 5, 1L, null);
        jdbc.update(insert, 3L, "kollege.txt", "KOLLEGE", 7, 2L, null);
        long own = jdbc.queryForObject("select id from chat_attachment where filename='Daten (1).bin.pdf'", Long.class);
        long legacy = jdbc.queryForObject("select id from chat_attachment where filename='alt.docx'", Long.class);
        long foreign = jdbc.queryForObject("select id from chat_attachment where filename='kollege.txt'", Long.class);
        // The service reports every listed id (and a foreign one) as missing.
        answer = r -> switch (r.path("op").asString()) {
            case "ensure" -> {
                var reply = M.createObjectNode().put("started", true);
                var missing = reply.putArray("missing");
                r.path("attachments").forEach(missing::add);
                missing.add(foreign);
                yield new TerminalClient.Reply(reply, null);
            }
            default -> ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"finished\",\"exitCode\":0,\"output\":\"\"}");
        };
        assertThat(turn().call("run_command", "{\"command\":\"ls uploads\"}").invoked()).isTrue();
        assertThat(ops("ensure").getFirst().path("attachments")).extracting(JsonNode::asLong).containsExactly(own, legacy);
        assertThat(ops("upload")).extracting(r -> r.path("attachmentId").asLong()).containsExactly(own, legacy);
        assertThat(uploads.get("Daten__1_.bin.pdf")).isEqualTo(binary); // byte-identical original
        String extract = new String(uploads.get("alt.docx.auszug.txt"), StandardCharsets.UTF_8);
        assertThat(extract).startsWith("[Textauszug aus „alt.docx“").contains("ALTER AUSZUG");
        assertThat(uploads.keySet()).noneMatch(n -> n.contains("kollege") || n.contains("anderer"));
        assertThat(TerminalToolAdapter.uploadName("..../" + "x".repeat(300), true)).hasSizeLessThanOrEqualTo(120)
                .matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}");
        assertThat(TerminalToolAdapter.uploadName("äöü", false)).matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}");
    }

    @Test void retentionRunsOnTheServerAndADeletedEnvironmentIsNeverReused() { // review finding 1
        turn().call("run_command", "{\"command\":\"echo a\"}");
        turn(1, 2).call("run_command", "{\"command\":\"echo b\"}");
        String old = jdbc.queryForObject("select env_id from terminal_environment where conversation_id=1", String.class);
        jdbc.update("update terminal_environment set last_used_at=? where conversation_id=1",
                java.sql.Timestamp.from(Instant.now().minus(java.time.Duration.ofDays(8))));
        requests.clear();
        new TerminalMaintenance(client, environments, Instant::now, 7).reconcile();
        // The expired environment's delete job goes out before the reverse reconcile (re-review nit 3).
        var order = requests.stream().map(r -> r.path("op").asString()).filter(o -> o.equals("delete") || o.equals("reconcile")).toList();
        assertThat(order).containsExactly("delete", "reconcile");
        assertThat(jdbc.queryForObject("select state from terminal_environment where env_id=?", String.class, old)).isEqualTo("DELETING");
        assertThat(jdbc.queryForObject("select count(*) from terminal_deletion_job where env_id=? and kind='ENVIRONMENT'", Integer.class, old)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select state from terminal_environment where conversation_id=2", String.class)).isEqualTo("ACTIVE");
        // The next call gets a fresh ID.
        requests.clear();
        assertThat(turn().call("run_command", "{\"command\":\"echo c\"}").invoked()).isTrue();
        String fresh = environments.active(1L).orElseThrow().envId();
        assertThat(fresh).isNotEqualTo(old);
        assertThat(ops("run").getFirst().path("env").asString()).isEqualTo(fresh);

        // The service reports an ACTIVE row as deleted (its own retention): retired with a job, a new ID runs.
        String reported = fresh;
        answer = r -> switch (r.path("op").asString()) {
            case "ensure" -> {
                if (r.path("env").asString().equals(reported)) throw new RuntimeException(new TerminalClient.TerminalException("deleted"));
                yield ok("{\"started\":true,\"missing\":[]}");
            }
            default -> ok("{\"processId\":\"00112233aabbccdd\",\"status\":\"finished\",\"exitCode\":0,\"output\":\"\"}");
        };
        requests.clear();
        assertThat(turn().call("run_command", "{\"command\":\"echo d\"}").invoked()).isTrue();
        assertThat(jdbc.queryForObject("select state from terminal_environment where env_id=?", String.class, reported)).isEqualTo("DELETING");
        String third = environments.active(1L).orElseThrow().envId();
        assertThat(third).isNotIn(old, reported);
        assertThat(ops("run")).extracting(r -> r.path("env").asString()).containsExactly(third);
    }

    @Test void terminalExportsMayBeLargerThanOtherToolArtifacts() {
        byte[] big = new byte[7 * 1024 * 1024];
        java.util.Arrays.fill(big, (byte) 'a');
        answer = r -> switch (r.path("op").asString()) {
            case "export" -> new TerminalClient.Reply(M.createObjectNode().put("name", "gross.txt").put("size", big.length), big);
            default -> ok("{\"started\":false,\"missing\":[]}");
        };
        turn().call("export_file", "{\"paths\":[\"gross.txt\"]}");
        assertThat(card("export_file").artifacts().getFirst().droppedReason()).isNull();
        // The default stays 5 MiB per file for every other tool.
        var store = new com.keplura.server.tool.ToolArtifactStore(jdbc);
        var row = new com.keplura.server.tool.ToolCallStore(jdbc).listOwned(1, 1, 1).getFirst();
        String notes = store.store(row, List.of(new ToolAdapter.Artifact("x.txt", "text/plain", big)), true);
        assertThat(notes).contains("größer als 5 MB");
        // The global export budget refuses a transfer when it is used up.
        TerminalToolAdapter.EXPORT_BUDGET.acquireUninterruptibly(TerminalToolAdapter.EXPORT_BUDGET.availablePermits());
        try {
            requests.clear();
            var busy = turn().call("export_file", "{\"paths\":[\"gross.txt\"]}");
            assertThat(busy.text()).contains("zu viele Exporte");
            assertThat(ops("export")).isEmpty();
        } finally {
            TerminalToolAdapter.EXPORT_BUDGET.release(64 * 1024 * 1024);
        }
        // The reservation lasts until the artifacts are stored, and is released exactly once (review finding 5).
        int free = TerminalToolAdapter.EXPORT_BUDGET.availablePermits();
        var adapter = new TerminalToolAdapter(jdbc, client, environments);
        var result = adapter.invokeForCard(service.resolveContext(1L, 1L, 1L), turn().offered().get("export_file"),
                M.readTree("{\"paths\":[\"gross.txt\"]}"), row);
        assertThat(result.artifacts()).hasSize(1);
        assertThat(TerminalToolAdapter.EXPORT_BUDGET.availablePermits()).isEqualTo(free - (int) TerminalToolAdapter.MAX_EXPORT_BYTES);
        result.afterStore().run();
        result.afterStore().run();
        assertThat(TerminalToolAdapter.EXPORT_BUDGET.availablePermits()).isEqualTo(free);
    }

    @Test void headTailKeepsBothEnds() {
        String text = "A".repeat(10) + "B".repeat(100) + "C".repeat(10);
        String cut = TerminalToolAdapter.headTail(text, 80);
        assertThat(cut).startsWith("A").endsWith("C").contains("ausgelassen");
        assertThat(cut.length()).isLessThanOrEqualTo(80);
        assertThat(TerminalToolAdapter.headTail("kurz", 80)).isEqualTo("kurz");
        assertThat(TerminalToolAdapter.clean("a\u0000b‮c\td", 100)).isEqualTo("abc\td");
    }
}
