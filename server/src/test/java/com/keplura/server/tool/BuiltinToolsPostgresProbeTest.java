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
 * PostgreSQL probe for TU-07a, b and d: the chat search with {@code lower … like … escape}, the capped
 * insert-select statements for memory and tasks, and the cascade from a deleted chat to its task list.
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

    @Test void chatSearchMemoryAndTasksRunOnPostgres() {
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
        memory.invoke(ctx, add, tools.jackson.databind.json.JsonMapper.builder().build().readTree("{\"content\":\"PG Eintrag\"}"));
        assertThat(jdbc.queryForList("select content from user_memory where org_id=? and user_id=?", String.class, org, user)).containsExactly("PG Eintrag");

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
