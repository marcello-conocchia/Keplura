package com.keplura.server.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PostgreSQL probe for TU-07a, b and d: the chat search with {@code lower … like … escape}, the locked
 * count-and-insert for memory and tasks (caps hold for concurrent calls under READ COMMITTED), the generated
 * memory id, and the cascade from a deleted chat to its task list.
 *
 * <p>Opt-in: runs only with {@code KEPLURA_TEST_POSTGRES_URL} (plus {@code _USER}/{@code _PASSWORD}).
 */
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_POSTGRES_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class BuiltinToolsPostgresProbeTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("KEPLURA_TEST_POSTGRES_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("KEPLURA_TEST_POSTGRES_USER", "keplura"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("KEPLURA_TEST_POSTGRES_PASSWORD", ""));
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/migration-{vendor}");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("keplura.search.store", () -> "memory");
        registry.add("keplura.upload.dir", () -> "target/test-uploads-pg-probe");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ToolExecutionService service;

    @Test void chatSearchMemoryAndTasksRunOnPostgres() throws Exception {
        assertThat(jdbc.queryForObject("select version()", String.class)).startsWith("PostgreSQL");
        long base = 910_000_000L + ThreadLocalRandom.current().nextLong(1_000_000L) * 10;
        long org = base, space = base + 1, user = base + 2, current = base + 3, older = base + 4, prompt = base + 5;
        jdbc.update("insert into organization(id,name,created_at) values(?,?,current_timestamp)", org, "PG probe " + base);
        jdbc.update("insert into space(id,org_id,name,created_at) values(?,?,'Probe',current_timestamp)", space, org);
        jdbc.update("insert into membership(org_id,user_id,role,created_at) values(?,?,'OWNER',current_timestamp)", org, user);
        jdbc.update("insert into org_tool_setting(org_id,chat_tools_enabled,chat_tools_revision,memory_enabled,memory_revision) values(?,true,1,false,0)", org);
        jdbc.update("insert into chat_conversation(id,org_id,space_id,created_by,title,created_at,updated_at) values(?,?,?,?,'Jetzt',current_timestamp,current_timestamp),(?,?,?,?,'Früher',current_timestamp,current_timestamp)",
                current, org, space, user, older, org, space, user);
        jdbc.update("insert into chat_message(id,conversation_id,role,content,model,citations_json,status,created_at) values(?,?,'user','Angebot Müller 100%','','[]','complete',current_timestamp),(?,?,'user','frage','','[]','complete',current_timestamp)",
                prompt + 100, older, prompt, current);

        var ctx = service.resolveContext(user, org, current);
        var turn = service.openTurn(ctx, prompt);
        turn.startQuestion("frage", "");
        var first = turn.call("chat_search", "{\"query\":\"ANGEBOT MÜLLER 100%\"}");
        assertThat(first.invoked()).as(first.text()).isTrue();
        assertThat(jdbc.queryForObject("select result_text from tool_call where tool_name='chat_search' and org_id=? order by id desc fetch first 1 rows only",
                String.class, org)).contains("\"chatId\":" + older);
        assertThat(turn.call("chat_search", "{\"query\":\"_\"}").invoked()).isTrue();
        assertThat(jdbc.queryForObject("select result_text from tool_call where tool_name='chat_search' and org_id=? order by id desc fetch first 1 rows only",
                String.class, org)).isEqualTo("[]");

        assertThat(turn.call("task_create", "{\"titles\":[\"eins\",\"zwei\"]}").invoked()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from chat_task where conversation_id=?", Integer.class, current)).isEqualTo(2);

        jdbc.update("update org_tool_setting set memory_enabled=true,memory_revision=1 where org_id=?", org);
        var memory = new MemoryToolAdapter(jdbc);
        var add = memory.definitionsFor(ctx).stream().filter(d -> d.toolName().equals("memory_add")).findFirst().orElseThrow();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        String added = memory.invoke(ctx, add, mapper.readTree("{\"content\":\"PG Eintrag\"}"));
        assertThat(jdbc.queryForList("select content from user_memory where org_id=? and user_id=?", String.class, org, user)).containsExactly("PG Eintrag");
        assertThat(mapper.readTree(added).get(0).path("memoryId").asLong())
                .isEqualTo(jdbc.queryForObject("select id from user_memory where org_id=? and user_id=?", Long.class, org, user));

        // Concurrent adds and task creates never pass the caps.
        for (int i = 1; i < MemoryToolAdapter.MAX_ENTRIES - 1; i++)
            jdbc.update("insert into user_memory(org_id,user_id,content,created_at,updated_at) values(?,?,?,current_timestamp,current_timestamp)", org, user, "fill " + i);
        var tasks = new ChatTaskToolAdapter(jdbc);
        var create = tasks.definitionsFor(ctx).stream().filter(d -> d.toolName().equals("task_create")).findFirst().orElseThrow();
        for (int i = 2; i < ChatTaskToolAdapter.MAX_TASKS - 4; i++)
            jdbc.update("insert into chat_task(conversation_id,position,title,status,created_at,updated_at) values(?,?,?,'open',current_timestamp,current_timestamp)", current, i, "t" + i);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var start = new java.util.concurrent.CountDownLatch(1);
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            String content = "{\"content\":\"parallel " + i + "\"}";
            String titles = "{\"titles\":[\"p" + i + "\",\"q" + i + "\"]}";
            futures.add(pool.submit(() -> {
                start.await();
                try { memory.invoke(ctx, add, mapper.readTree(content)); } catch (ToolAdapter.ToolNotStartedException full) { /* cap */ }
                try { tasks.invoke(ctx, create, mapper.readTree(titles)); } catch (ToolAdapter.ToolNotStartedException full) { /* cap */ }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(jdbc.queryForObject("select count(*) from user_memory where org_id=? and user_id=?", Integer.class, org, user))
                .isEqualTo(MemoryToolAdapter.MAX_ENTRIES);
        assertThat(jdbc.queryForObject("select count(*) from chat_task where conversation_id=?", Integer.class, current))
                .isEqualTo(ChatTaskToolAdapter.MAX_TASKS);

        jdbc.update("delete from tool_call where org_id=?", org);
        jdbc.update("delete from chat_message where conversation_id in (?,?)", current, older);
        jdbc.update("delete from chat_conversation where id in (?,?)", current, older);
        assertThat(jdbc.queryForObject("select count(*) from chat_task where conversation_id=?", Integer.class, current)).isZero();
        jdbc.update("delete from user_memory where org_id=?", org);
        jdbc.update("delete from org_tool_setting where org_id=?", org);
        jdbc.update("delete from membership where org_id=?", org);
        jdbc.update("delete from space where org_id=?", org);
        jdbc.update("delete from organization where id=?", org);
    }
}
