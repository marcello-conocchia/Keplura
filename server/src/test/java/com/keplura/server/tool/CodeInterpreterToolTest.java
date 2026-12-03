package com.keplura.server.tool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TU-07e1 threat table, server side: P4 (bound, single result), P5 (limits, content check), P7 (internal), P8
 * (switch, selection, model kinds, cancellation), P9 (no answer). Each assertion would fail without its defence.
 */
class CodeInterpreterToolTest {
    private static final JsonMapper M = JsonMapper.builder().build();
    private static final String SESSION = CodeExecutionStore.sha256("session-1");
    private JdbcTemplate jdbc;
    private ToolExecutionService service;
    private CodeInterpreterToolAdapter adapter;
    private long prompt = 1;

    /** Records the jobs that went to the "app"; optionally answers them. */
    static final class FakeChannel implements ClientChannel {
        final List<JsonNode> jobs = new CopyOnWriteArrayList<>();
        boolean reachable = true;
        @Override public boolean send(String event, String dataJson) {
            if (!reachable) return false;
            assertThat(event).isEqualTo(CodeInterpreterToolAdapter.EVENT);
            jobs.add(M.readTree(dataJson));
            return true;
        }
        @Override public String sessionHash() { return SESSION; }
    }

    @BeforeEach void setup() {
        var ds = new org.h2.jdbcx.JdbcDataSource();
        ds.setURL("jdbc:h2:mem:code-tools-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        jdbc.update("insert into organization(id,name,created_at) values(1,'Org',current_timestamp),(2,'Other',current_timestamp)");
        jdbc.update("insert into space(id,org_id,name,created_at) values(1,1,'Space',current_timestamp),(2,2,'Foreign',current_timestamp)");
        jdbc.update("insert into membership(org_id,user_id,role,created_at) values(1,1,'OWNER',current_timestamp),(1,2,'MEMBER',current_timestamp),(2,1,'OWNER',current_timestamp)");
        jdbc.update("insert into org_tool_setting(org_id,code_interpreter_enabled,code_interpreter_revision) values(1,true,1)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(1,1,1,1,'Chat',current_timestamp,current_timestamp)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(2,1,1,1,'Other chat',current_timestamp,current_timestamp)");
        adapter = new CodeInterpreterToolAdapter(jdbc, Instant::now, Duration.ofMillis(1500), Duration.ofMillis(10));
        service = new ToolExecutionService(jdbc, List.of(adapter, new Public()), new ToolAuditLog(jdbc));
    }

    @AfterEach void unbind() { ClientChannel.CURRENT.remove(); }

    /** A non-internal READ tool, to see the TU-04c private marking of later arguments (P7). */
    static final class Public implements ToolAdapter {
        final List<JsonNode> calls = new CopyOnWriteArrayList<>();
        @Override public String kind() { return "fixture"; }
        @Override public List<ToolDefinition> definitions(Long space) {
            return List.of(new ToolDefinition("fixture:1:send", kind(), "send", "send", 1L, "Extern", "desc",
                    M.readTree("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}"), ToolRisk.READ, true, "fp"));
        }
        @Override public String invoke(ToolDefinition t, JsonNode args) { calls.add(args); return "sent"; }
    }

    private ToolExecutionService.ToolTurn turn() {
        long id = prompt++;
        jdbc.update("insert into chat_message(id,conversation_id,role,content,model,citations_json,status,created_at) values(?,1,'user','rechne','','[]','complete',current_timestamp)", id);
        var turn = service.openTurn(service.resolveContext(1L, 1L, 1L), id);
        turn.startQuestion("rechne", "");
        return turn;
    }

    private ToolExecutionService.ToolCallView card() {
        return service.cards(1L, 1L, 1L).stream().filter(c -> c.tool().equals("execute_code")).reduce((a, b) -> b).orElseThrow();
    }

    private static String code(String python) { return M.createObjectNode().put("code", python).toString(); }

    /** Starts the call on another thread (it waits for the app) and returns once the job was sent. */
    private CompletableFuture<ToolExecutionService.Outcome> start(ToolExecutionService.ToolTurn turn, FakeChannel channel, String args) throws Exception {
        var future = CompletableFuture.supplyAsync(() -> ClientChannel.with(channel, () -> turn.call("execute_code", args)));
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (channel.jobs.isEmpty() && !future.isDone() && System.nanoTime() < until) Thread.sleep(5);
        assertThat(channel.jobs).hasSize(1);
        return future;
    }

    private static CodeExecutionStore.Submitted output(String stdout, CodeExecutionStore.Image... images) {
        return CodeInterpreterToolAdapter.bounded(stdout, "", "", "", List.of(images));
    }

    private CodeExecutionStore.Accepted accept(JsonNode job, String executionId, String callId, long user, long org, long chat,
                                               String session, CodeExecutionStore.Submitted result) {
        return adapter.store().accept(executionId, callId, user, org, chat, session, result, Instant.now());
    }

    private static byte[] png() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    @Test void offeredAsReadInternalToolOnlyWhileTheSwitchIsOn() { // P8
        var turn = turn();
        assertThat(turn.offered()).containsKey("execute_code");
        var tool = turn.offered().get("execute_code");
        assertThat(tool.risk()).isEqualTo(ToolRisk.READ);
        assertThat(tool.internal()).isTrue();
        assertThat(tool.inputSchema().path("properties").path("code").path("maxLength").asInt()).isEqualTo(20_000);
        // It is an option of the chat tool menu like every other approved tool.
        assertThat(service.chatToolSelection(1L, 1L, 1L).tools()).extracting(ToolExecutionService.ChatToolOption::id)
                .contains("code:1:execute_code");
        jdbc.update("update org_tool_setting set code_interpreter_enabled=false,code_interpreter_revision=2 where org_id=1");
        assertThat(turn().offered()).doesNotContainKey("execute_code");
        assertThat(service.openTurn(service.resolveContext(1L, 2L, 1L), 99L)).isNotNull(); // foreign org: no context
        assertThat(service.resolveContext(1L, 2L, 1L)).isNull();
    }

    @Test void aDeselectedToolOrAModelWithoutKindCodeIsNotOffered() { // P8
        var ctx = service.resolveContext(1L, 1L, 1L);
        service.setChatToolSelection(1L, 1L, 1L, M.readTree("{\"selectedIds\":[\"fixture:1:send\"]}"));
        assertThat(turn().offered()).doesNotContainKey("execute_code");
        service.setChatToolSelection(1L, 1L, 1L, M.readTree("{\"selectedIds\":null}"));
        // H2 cannot evaluate the V10 IN-list CHECKs on the migrated schema (see ModelToolDefaultsTest).
        jdbc.update("alter table ai_provider drop constraint ai_provider_type_check");
        jdbc.update("alter table ai_model drop constraint ai_model_type_check");
        jdbc.update("insert into ai_provider(id,name,provider_type,base_url,created_at,updated_at) values(1,'P','ollama','http://127.0.0.1:1',current_timestamp,current_timestamp)");
        jdbc.update("insert into ai_model(id,provider_id,name,technical_model_id,model_type,created_at,updated_at) values(1,1,'M','m','CHAT',current_timestamp,current_timestamp)");
        jdbc.update("update ai_model set is_default=true,default_slot=id,tool_use='AUTO',tool_defaults_json='[\"fixture\"]' where id=1");
        assertThat(service.openTurn(ctx, null).offered()).doesNotContainKey("execute_code").containsKey("send");
        jdbc.update("update ai_model set tool_defaults_json='[\"code\"]' where id=1");
        assertThat(service.openTurn(ctx, null).offered()).containsKey("execute_code").doesNotContainKey("send");
    }

    @Test void theResultOfTheBoundSessionIsAcceptedOnceAndEverythingElseChangesNothing() throws Exception { // P4
        var channel = new FakeChannel();
        var future = start(turn(), channel, code("print(6*7)"));
        JsonNode job = channel.jobs.getFirst();
        String exec = job.path("executionId").asString();
        String callId = job.path("callId").asString();
        assertThat(job.path("code").asString()).isEqualTo("print(6*7)");
        assertThat(java.util.Base64.getUrlDecoder().decode(exec)).hasSizeGreaterThanOrEqualTo(16); // >= 128 bit
        assertThat(jdbc.queryForObject("select count(*) from code_execution where execution_hash=?", Integer.class, exec)).isZero();
        var forged = output("FORGED");
        // other person, other org, other chat, other card, other session, no job at all
        assertThat(accept(job, exec, callId, 2, 1, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(accept(job, exec, callId, 1, 2, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(accept(job, exec, callId, 1, 1, 2, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(accept(job, exec, java.util.UUID.randomUUID().toString(), 1, 1, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(accept(job, exec, callId, 1, 1, 1, CodeExecutionStore.sha256("session-2"), forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(accept(job, CodeExecutionStore.newExecutionId(), callId, 1, 1, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.NOT_FOUND);
        assertThat(card().status()).isEqualTo("RUNNING");
        assertThat(card().kind()).isEqualTo(ToolExecutionService.KIND_CODE);

        assertThat(accept(job, exec, callId, 1, 1, 1, SESSION, output("42\n"))).isEqualTo(CodeExecutionStore.Accepted.OK);
        assertThat(accept(job, exec, callId, 1, 1, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.CONFLICT); // replay
        var outcome = future.get(5, TimeUnit.SECONDS);
        assertThat(outcome.invoked()).isTrue();
        assertThat(outcome.text()).contains("[Ausgabe]\n42").doesNotContain("FORGED");
        assertThat(card().status()).isEqualTo("SUCCEEDED");
        assertThat(card().result()).contains("42").doesNotContain("FORGED");
        assertThat(accept(job, exec, callId, 1, 1, 1, SESSION, forged)).isEqualTo(CodeExecutionStore.Accepted.CONFLICT);
        assertThat(card().result()).doesNotContain("FORGED");
        assertThat(jdbc.queryForObject("select count(*) from code_execution_image", Integer.class)).isZero();
    }

    @Test void withoutAnAnswerTheCallEndsWithAFixedMessageAndLateResultsAreRefused() throws Exception { // P9
        var channel = new FakeChannel();
        var turn = turn();
        var future = start(turn, channel, code("while True: pass"));
        JsonNode job = channel.jobs.getFirst();
        var outcome = future.get(10, TimeUnit.SECONDS);
        assertThat(outcome.text()).contains(CodeInterpreterToolAdapter.NOT_COMPLETED);
        assertThat(card().status()).isEqualTo("FAILED");
        assertThat(card().error()).isEqualTo(CodeInterpreterToolAdapter.NOT_COMPLETED);
        assertThat(accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, output("late")))
                .isEqualTo(CodeExecutionStore.Accepted.CONFLICT);
        assertThat(card().result()).isNull();
        // The question ends cleanly: no further tool runs after the failed call.
        assertThat(turn.mustFinish()).isTrue();
    }

    @Test void withoutAReachableAppNothingStarts() { // P9
        var outcome = turn().call("execute_code", code("print(1)"));
        assertThat(outcome.invoked()).isFalse();
        assertThat(outcome.text()).isEqualTo(CodeInterpreterToolAdapter.NO_CLIENT);
        var channel = new FakeChannel();
        channel.reachable = false;
        var turn = turn();
        var second = ClientChannel.with(channel, () -> turn.call("execute_code", code("print(1)")));
        assertThat(second.invoked()).isFalse();
        assertThat(jdbc.queryForList("select status from code_execution", String.class)).containsExactly("CANCELLED");
    }

    @Test void stopAndSwitchOffCancelAWaitingJobAndRefuseItsResult() throws Exception { // P8
        var channel = new FakeChannel();
        var future = start(turn(), channel, code("print(1)"));
        JsonNode job = channel.jobs.getFirst();
        assertThat(service.stop(1L, 1L, 1L)).isTrue();
        assertThat(future.get(5, TimeUnit.SECONDS).text()).contains(CodeInterpreterToolAdapter.CANCELLED);
        assertThat(accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, output("x")))
                .isEqualTo(CodeExecutionStore.Accepted.CONFLICT);

        var second = new FakeChannel();
        var next = start(turn(), second, code("print(2)"));
        JsonNode job2 = second.jobs.getFirst();
        jdbc.update("update org_tool_setting set code_interpreter_enabled=false,code_interpreter_revision=2 where org_id=1");
        assertThat(next.get(5, TimeUnit.SECONDS).text()).contains(CodeInterpreterToolAdapter.CANCELLED);
        assertThat(accept(job2, job2.path("executionId").asString(), job2.path("callId").asString(), 1, 1, 1, SESSION, output("x")))
                .isEqualTo(CodeExecutionStore.Accepted.CONFLICT);
    }

    @Test void imagesAreCheckedByContentAndTextIsBounded() throws Exception { // P5
        var channel = new FakeChannel();
        var future = start(turn(), channel, code("plot()"));
        JsonNode job = channel.jobs.getFirst();
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8);
        var result = CodeInterpreterToolAdapter.bounded("x".repeat(20_000), "y".repeat(5_000), "r".repeat(5_000), "e\u0007rr", List.of(
                new CodeExecutionStore.Image("image/png", png()), new CodeExecutionStore.Image("image/png", svg)));
        assertThat(result.stdout().length() + result.stderr().length()).isLessThanOrEqualTo(CodeInterpreterToolAdapter.MAX_OUTPUT + 20);
        assertThat(result.result()).hasSizeLessThanOrEqualTo(CodeInterpreterToolAdapter.MAX_RESULT + 20);
        assertThat(result.error()).isEqualTo("err");
        assertThat(accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, result))
                .isEqualTo(CodeExecutionStore.Accepted.OK);
        future.get(5, TimeUnit.SECONDS);
        var artifacts = card().artifacts();
        assertThat(artifacts).hasSize(2);
        assertThat(artifacts.get(0).mediaType()).isEqualTo("image/png");
        assertThat(artifacts.get(0).droppedReason()).isNull();
        assertThat(artifacts.get(1).mediaType()).isNull();
        assertThat(artifacts.get(1).droppedReason()).isNotNull();
        assertThat(jdbc.queryForObject("select count(*) from tool_artifact where data is not null", Integer.class)).isEqualTo(1);
        assertThat(card().result().length()).isLessThanOrEqualTo(20_000);
        assertThat(jdbc.queryForObject("select count(*) from code_execution_image", Integer.class)).isZero();
        // Non-image types never reach the card as a file.
        var other = CodeInterpreterToolAdapter.result(new CodeExecutionStore.Submitted("", "", "", "",
                List.of(new CodeExecutionStore.Image("application/pdf", "%PDF-1.4".getBytes(StandardCharsets.UTF_8)))));
        assertThat(other.artifacts().getFirst().data()).isNull();
        assertThat(other.artifacts().getFirst().invalidReason()).isNotNull();
    }

    @Test void aLongErrorKeepsItsFinalExceptionLine() {
        String error = "Traceback (most recent call last):\n" + "  File \"<exec>\", line 1\n".repeat(200)
                + "ZeroDivisionError: division by zero";
        var result = CodeInterpreterToolAdapter.bounded("", "", "", error, List.of());
        assertThat(result.error()).startsWith("[gekürzt]\n").endsWith("ZeroDivisionError: division by zero");
        assertThat(result.error()).hasSizeLessThanOrEqualTo(CodeInterpreterToolAdapter.MAX_ERROR + 20);
        // Short errors stay as they are.
        assertThat(CodeInterpreterToolAdapter.bounded("", "", "", "ValueError: x", List.of()).error()).isEqualTo("ValueError: x");
    }

    @Test void maximallyEscapedOutputIsStoredAndReachesTheCard() throws Exception { // P5: no overflow after JSON escaping
        var channel = new FakeChannel();
        var future = start(turn(), channel, code("print('\"' * 16000)"));
        JsonNode job = channel.jobs.getFirst();
        var result = CodeInterpreterToolAdapter.bounded("\"".repeat(20_000), "\\".repeat(5_000), "\"".repeat(5_000),
                "\\".repeat(5_000), List.of());
        assertThat(accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, result))
                .isEqualTo(CodeExecutionStore.Accepted.OK);
        assertThat(future.get(5, TimeUnit.SECONDS).text()).contains("\"".repeat(1_000));
        assertThat(card().status()).isEqualTo("SUCCEEDED");
    }

    @Test void theResultIsInternalSoLaterExternalArgumentsNeedADisclosureConfirmation() throws Exception { // P7
        var channel = new FakeChannel();
        var turn = turn();
        var future = start(turn, channel, code("print(open('/mnt/uploads/a.txt').read())"));
        JsonNode job = channel.jobs.getFirst();
        accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, output("GEHEIM-4711"));
        future.get(5, TimeUnit.SECONDS);
        assertThat(jdbc.queryForObject("select internal_seen from tool_question where prompt_message_id=?", Boolean.class, prompt - 1)).isTrue();
        var send = turn.call("send", "{\"text\":\"GEHEIM-4711\"}");
        assertThat(send.invoked()).isFalse();
        var sendCard = service.cards(1L, 1L, 1L).stream().filter(c -> c.tool().equals("send")).findFirst().orElseThrow();
        assertThat(sendCard.status()).isEqualTo("PENDING");
        assertThat(sendCard.mayContainInternal()).isTrue();
    }

    @Test void codeUpToTwentyThousandCharactersFitsOnTheCard() throws Exception {
        var channel = new FakeChannel();
        String big = "x = 1\n".repeat(3_333) + "y";
        assertThat(big.length()).isLessThanOrEqualTo(20_000);
        var future = start(turn(), channel, code(big));
        JsonNode job = channel.jobs.getFirst();
        assertThat(job.path("code").asString()).isEqualTo(big);
        accept(job, job.path("executionId").asString(), job.path("callId").asString(), 1, 1, 1, SESSION, output("ok"));
        future.get(5, TimeUnit.SECONDS);
        assertThat(card().argumentFields().getFirst().value()).isEqualTo(big);
        var tooBig = turn().call("execute_code", code("x".repeat(20_001)));
        assertThat(tooBig.invoked()).isFalse();
    }
}
