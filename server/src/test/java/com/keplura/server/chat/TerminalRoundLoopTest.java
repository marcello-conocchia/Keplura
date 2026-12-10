package com.keplura.server.chat;

import com.keplura.server.gateway.GatewayClient;
import com.keplura.server.gateway.GatewayProperties;
import com.keplura.server.terminal.TerminalRoundSettings;
import com.keplura.server.tool.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * TU-07e2: rounds that offer the terminal send the deployment's {@code max_tokens} and timeout (otherwise the
 * preset's), the model time of a question is bounded, and keep-alive comments reach the answer stream while the
 * request thread waits for the model.
 */
class TerminalRoundLoopTest {
    private static final JsonMapper M = JsonMapper.builder().build();
    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
    private final List<Long> timeouts = new CopyOnWriteArrayList<>();
    private ToolExecutionService execution;
    private GatewayClient gateway;
    private final GatewayProperties config = new GatewayProperties("http://gateway.invalid/v1", "", Set.of(), 30, 30, 120, 1 << 20, 8 << 20, 100_000, 100);
    private ChatService.TurnContext ctx;
    private volatile long delayMillis;

    /** Stands in for the terminal adapter (same kind); its calls return at once. */
    static final class Terminal implements ToolAdapter {
        @Override public String kind() { return "terminal"; }
        @Override public List<ToolDefinition> definitions(Long space) {
            return List.of(new ToolDefinition("terminal:1:run_command", kind(), "run_command", "run_command", 1L, "Terminal", "desc",
                    M.readTree("{\"type\":\"object\"}"), ToolRisk.READ, true, "fp", true));
        }
        volatile long delayMillis;
        final List<Object> channelsSeen = new CopyOnWriteArrayList<>();
        @Override public String invoke(ToolDefinition t, JsonNode args) {
            channelsSeen.add(java.util.Objects.requireNonNullElse(ClientChannel.current(), "none"));
            if (delayMillis > 0) {
                try { Thread.sleep(delayMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return "ok";
        }
    }
    private final Terminal terminal = new Terminal();

    @BeforeEach void setup() {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:terminal-round-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var jdbc = new JdbcTemplate(ds);
        jdbc.update("insert into organization(id,name,created_at) values(1,'Org',current_timestamp)");
        jdbc.update("insert into space(id,org_id,name,created_at) values(1,1,'Space',current_timestamp)");
        jdbc.update("insert into membership(org_id,user_id,role,created_at) values(1,1,'OWNER',current_timestamp)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(1,1,1,1,'Chat',current_timestamp,current_timestamp)");
        jdbc.update("insert into chat_message(id,conversation_id,role,content,model,citations_json,status,created_at) values(1,1,'user','mach','','[]','complete',current_timestamp)");
        execution = new ToolExecutionService(jdbc, List.of(terminal), new ToolAuditLog(jdbc));
        gateway = mock(GatewayClient.class);
        when(gateway.completeJson(any(), anyString(), any(GatewayProperties.class))).thenAnswer(inv -> {
            JsonNode body = M.readTree((byte[]) inv.getArgument(0));
            bodies.add(body);
            timeouts.add(((GatewayProperties) inv.getArgument(2)).timeoutSeconds());
            if (delayMillis > 0) Thread.sleep(delayMillis);
            String reply = bodies.size() == 1 ? plan() : answer();
            return new GatewayClient.BufferedUpstreamResponse(200, "application/json", reply.getBytes(StandardCharsets.UTF_8));
        });
        ctx = new ChatService.TurnContext(1L, "[]", M.writeValueAsBytes(M.readTree("""
                {"model":"test","stream":true,"max_tokens":512,"messages":[{"role":"user","content":"mach"}]}""")), false, 1L);
    }

    private static String plan() {
        var root = M.createObjectNode();
        var call = root.putArray("choices").addObject().putObject("message").putArray("tool_calls").addObject().put("id", "c1").put("type", "function");
        call.putObject("function").put("name", "run_command").put("arguments", "{}");
        return root.toString();
    }

    private static String answer() {
        var root = M.createObjectNode();
        root.putArray("choices").addObject().putObject("message").put("content", "fertig");
        return root.toString();
    }

    private ChatProperties chat() {
        var chat = mock(ChatProperties.class);
        when(chat.model()).thenReturn("test");
        return chat;
    }

    @Test void terminalRoundsUseTheDeploymentValuesAndTheFinalRoundThePreset() {
        var loop = new ChatToolLoop(execution, gateway, new TerminalRoundSettings(32_000, 120));
        assertThat(loop.run(1L, 1L, ctx, "mach", chat(), config)).isNotNull();
        assertThat(bodies.getFirst().has("tools")).isTrue();
        assertThat(bodies.getFirst().path("max_tokens").asInt()).isEqualTo(32_000);
        assertThat(timeouts.getFirst()).isEqualTo(120);
        JsonNode last = bodies.getLast();
        assertThat(last.has("tools")).isFalse();
        assertThat(last.path("max_tokens").asInt()).isEqualTo(512);
        assertThat(timeouts.getLast()).isEqualTo(30);
    }

    @Test void withoutSettingsThePresetValuesStay() {
        var loop = new ChatToolLoop(execution, gateway, new TerminalRoundSettings(0, 0));
        loop.run(1L, 1L, ctx, "mach", chat(), config);
        assertThat(bodies).allSatisfy(b -> assertThat(b.path("max_tokens").asInt()).isEqualTo(512));
        assertThat(timeouts).containsOnly(30L);
        // Bounds: never above 65 536 tokens and 300 seconds.
        var bounded = new TerminalRoundSettings(1_000_000, 10_000);
        assertThat(bounded.maxTokens()).isEqualTo(65_536);
        assertThat(bounded.timeoutSeconds()).isEqualTo(300);
    }

    @Test void keepAliveCommentsComeFromTheRequestThreadWhileTheModelIsQuiet() {
        Thread request = Thread.currentThread();
        AtomicInteger comments = new AtomicInteger();
        List<Thread> writers = new CopyOnWriteArrayList<>();
        ClientChannel channel = new ClientChannel() {
            @Override public boolean send(String event, String dataJson) { return true; }
            @Override public String sessionHash() { return "s"; }
            @Override public boolean keepAlive() { writers.add(Thread.currentThread()); comments.incrementAndGet(); return true; }
        };
        var loop = new ChatToolLoop(execution, gateway, new TerminalRoundSettings(0, 0));
        loop.keepAliveInterval = Duration.ofMillis(20);
        delayMillis = 150;
        ClientChannel.with(channel, () -> loop.run(1L, 1L, ctx, "mach", chat(), config));
        assertThat(comments.get()).isGreaterThan(0);
        assertThat(writers).containsOnly(request);
    }

    @Test void keepAliveAlsoRunsWhileATerminalCallWaits() { // review finding 8
        Thread request = Thread.currentThread();
        AtomicInteger comments = new AtomicInteger();
        List<Thread> writers = new CopyOnWriteArrayList<>();
        ClientChannel channel = new ClientChannel() {
            @Override public boolean send(String event, String dataJson) { return true; }
            @Override public String sessionHash() { return "s"; }
            @Override public boolean keepAlive() { writers.add(Thread.currentThread()); comments.incrementAndGet(); return true; }
        };
        var loop = new ChatToolLoop(execution, gateway, new TerminalRoundSettings(0, 0));
        loop.keepAliveInterval = Duration.ofMillis(20);
        terminal.delayMillis = 150;
        ClientChannel.with(channel, () -> loop.run(1L, 1L, ctx, "mach", chat(), config));
        assertThat(terminal.channelsSeen).containsExactly("none"); // the tool's thread can never write to the answer
        assertThat(comments.get()).isGreaterThan(0);
        assertThat(writers).containsOnly(request);
    }

    @Test void theModelTimeOfAQuestionIsBounded() {
        var loop = new ChatToolLoop(execution, gateway, new TerminalRoundSettings(0, 0));
        loop.maxModelTime = Duration.ofMillis(1_500);
        delayMillis = 800;
        loop.run(1L, 1L, ctx, "mach", chat(), config);
        // The first round used up more than half; the next one gets only what is left (whole seconds), then none.
        assertThat(timeouts.getFirst()).isEqualTo(1);
        assertThat(bodies).hasSizeLessThanOrEqualTo(2);
    }
}
