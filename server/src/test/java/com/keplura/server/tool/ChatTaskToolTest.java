package com.keplura.server.tool;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** TU-07d: only the current own chat (C1), limits (C6), switch (C8), list removed with the chat. */
class ChatTaskToolTest {
    private JdbcTemplate jdbc;
    private ToolExecutionService service;
    private long prompt = 1;

    @BeforeEach void setup() {
        var ds = new org.h2.jdbcx.JdbcDataSource();
        ds.setURL("jdbc:h2:mem:task-tools-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        jdbc.update("insert into organization(id,name,created_at) values(1,'Org',current_timestamp)");
        jdbc.update("insert into space(id,org_id,name,created_at) values(1,1,'Space',current_timestamp)");
        jdbc.update("insert into membership(org_id,user_id,role,created_at) values(1,1,'OWNER',current_timestamp),(1,2,'MEMBER',current_timestamp)");
        jdbc.update("insert into org_tool_setting(org_id,chat_tools_enabled,chat_tools_revision) values(1,true,1)");
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(1,1,1,1,'Mein Chat',current_timestamp,current_timestamp),(2,1,1,1,'Anderer Chat',current_timestamp,current_timestamp),(3,1,1,2,'Fremd',current_timestamp,current_timestamp)");
        jdbc.update("insert into chat_task(id,conversation_id,position,title,status,created_at,updated_at) values(50,2,0,'ANDERER_CHAT',  'open',current_timestamp,current_timestamp),(60,3,0,'FREMDE_PERSON','open',current_timestamp,current_timestamp)");
        service = new ToolExecutionService(jdbc, List.of(new ChatTaskToolAdapter(jdbc)), new ToolAuditLog(jdbc));
    }

    private ToolExecutionService.ToolTurn turn() {
        long id = prompt++;
        jdbc.update("insert into chat_message(id,conversation_id,role,content,model,citations_json,status,created_at) values(?,1,'user','plane das','','[]','complete',current_timestamp)", id);
        var turn = service.openTurn(service.resolveContext(1L, 1L, 1L), id);
        turn.startQuestion("plane das", "");
        return turn;
    }
    private List<String> tasks(long chat) {
        return jdbc.queryForList("select title||':'||status from chat_task where conversation_id=? order by position,id", String.class, chat);
    }

    @Test void createsAndUpdatesTasksOfTheCurrentChatWithoutConfirmation() {
        var turn = turn();
        var created = turn.call("task_create", "{\"titles\":[\"Angebot lesen\",\"Antwort entwerfen\"]}");
        assertThat(created.invoked()).isTrue();
        assertThat(created.text()).contains("[ ]", "Angebot lesen", "Antwort entwerfen");
        long first = jdbc.queryForObject("select min(id) from chat_task where conversation_id=1", Long.class);
        assertThat(turn.call("task_update", "{\"taskId\":" + first + ",\"status\":\"done\"}").text()).contains("[x] " + first + ": Angebot lesen");
        assertThat(tasks(1)).containsExactly("Angebot lesen:done", "Antwort entwerfen:open");
        assertThat(turn.call("task_list", "{}").text()).doesNotContain("ANDERER_CHAT", "FREMDE_PERSON");
    }

    @Test void tasksOfOtherChatsOrPeopleCannotBeChanged() { // C1
        for (long foreign : List.of(50L, 60L, 999L)) {
            var outcome = turn().call("task_update", "{\"taskId\":" + foreign + ",\"status\":\"done\"}");
            assertThat(outcome.text()).contains("gehört nicht zu diesem Chat");
        }
        assertThat(tasks(2)).containsExactly("ANDERER_CHAT:open");
        assertThat(tasks(3)).containsExactly("FREMDE_PERSON:open");
        // a former member cannot use the list of their own chat
        jdbc.update("delete from membership where org_id=1 and user_id=1");
        var adapter = new ChatTaskToolAdapter(jdbc);
        var tool = adapter.definitionsFor(new ToolContext(1L, 1L, 1L, 1L)).get(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.invoke(new ToolContext(1L, 1L, 1L, 1L), tool,
                tools.jackson.databind.json.JsonMapper.builder().build().readTree("{\"titles\":[\"x\"]}")))
                .isInstanceOf(ToolAdapter.ToolNotStartedException.class);
        assertThat(tasks(1)).isEmpty();
    }

    @Test void capsTasksAndTitles() { // C6
        var turn = turn();
        StringBuilder titles = new StringBuilder();
        for (int i = 0; i < ChatTaskToolAdapter.MAX_TASKS; i++) titles.append(i == 0 ? "" : ",").append("\"t").append(i).append('"');
        assertThat(turn.call("task_create", "{\"titles\":[" + titles + "]}").invoked()).isTrue();
        assertThat(turn().call("task_create", "{\"titles\":[\"eine zu viel\"]}").text()).contains("höchstens 20");
        assertThat(tasks(1)).hasSize(ChatTaskToolAdapter.MAX_TASKS);
        assertThat(turn().call("task_create", "{\"titles\":[\"" + "x".repeat(201) + "\"]}").invoked()).isFalse();
        assertThat(turn().call("task_update", "{\"taskId\":1,\"status\":\"erledigt\"}").invoked()).isFalse();
    }

    @Test void createIsAllOrNothingAndConcurrentCreatesKeepTheCap() throws Exception { // C6
        var adapter = new ChatTaskToolAdapter(jdbc);
        var ctx = new ToolContext(1L, 1L, 1L, 1L);
        var create = adapter.definitionsFor(ctx).get(1);
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        for (int i = 0; i < ChatTaskToolAdapter.MAX_TASKS - 2; i++)
            jdbc.update("insert into chat_task(conversation_id,position,title,status,created_at,updated_at) values(1,?,?,'open',current_timestamp,current_timestamp)", i, "t" + i);
        // three titles where only two fit: none is stored
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.invoke(ctx, create, mapper.readTree("{\"titles\":[\"a\",\"b\",\"c\"]}")))
                .isInstanceOf(ToolAdapter.ToolNotStartedException.class);
        assertThat(tasks(1)).hasSize(ChatTaskToolAdapter.MAX_TASKS - 2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        var start = new java.util.concurrent.CountDownLatch(1);
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 6; i++) {
            String text = "{\"titles\":[\"p" + i + "\",\"q" + i + "\"]}";
            futures.add(pool.submit(() -> {
                start.await();
                try { adapter.invoke(ctx, create, mapper.readTree(text)); } catch (ToolAdapter.ToolNotStartedException full) { /* cap */ }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) f.get(30, java.util.concurrent.TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(tasks(1)).hasSize(ChatTaskToolAdapter.MAX_TASKS);
    }

    @Test void lineBreaksInTitlesCannotImitateFurtherTasks() {
        var outcome = turn().call("task_create", "{\"titles\":[\"echt\\n[x] 99: gefälscht\"]}");
        assertThat(outcome.text()).contains(": echt [x] 99: gefälscht").doesNotContain("\n[x] 99:");
    }

    @Test void switchOffHidesTheToolsAndDeletingTheChatRemovesItsList() { // C8
        turn().call("task_create", "{\"titles\":[\"bleibt nicht\"]}");
        jdbc.update("update org_tool_setting set chat_tools_enabled=false,chat_tools_revision=2 where org_id=1");
        assertThat(turn().offered()).doesNotContainKeys("task_list", "task_create", "task_update");
        jdbc.update("delete from chat_message where conversation_id=1");
        jdbc.update("delete from tool_call");
        jdbc.update("delete from chat_conversation where id=1");
        assertThat(tasks(1)).isEmpty();
    }
}
