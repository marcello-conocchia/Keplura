package com.keplura.server.tool;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Task list of the CURRENT chat (TU-07d). Reading is READ; creating and updating are WRITE and only ever touch the
 * list of the asking person's own current chat. Same org switch as the chat search and time tools.
 */
@Component
public class ChatTaskToolAdapter implements ToolAdapter {
    public static final String KIND = "tasks";
    static final int MAX_TASKS = 20;
    static final int MAX_TITLE = 200;
    static final Set<String> STATUS = Set.of("open", "in_progress", "done");
    private static final String DENIED = "Die Aufgabe gehört nicht zu diesem Chat.";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ChatTaskToolAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
    }

    @Override public String kind() { return KIND; }
    @Override public List<ToolDefinition> definitions(Long spaceId) { return List.of(); }

    @Override public List<ToolDefinition> definitionsFor(ToolContext ctx) {
        Long revision = ChatHistoryToolAdapter.revision(jdbc, ctx.orgId());
        if (revision == null) return List.of();
        String fingerprint = "org:" + ctx.orgId() + ":chat-tools:" + revision;
        String prefix = KIND + ":" + ctx.orgId() + ":";

        ObjectNode list = object();
        list.putObject("properties");
        ObjectNode create = object();
        create.putArray("required").add("titles");
        var titles = create.putObject("properties").putObject("titles").put("type", "array").put("minItems", 1).put("maxItems", MAX_TASKS);
        titles.putObject("items").put("type", "string").put("minLength", 1).put("maxLength", MAX_TITLE);
        ObjectNode update = object();
        update.putArray("required").add("taskId").add("status");
        var properties = update.putObject("properties");
        properties.putObject("taskId").put("type", "integer").put("minimum", 1).put("maximum", Long.MAX_VALUE);
        var status = properties.putObject("status").put("type", "string").putArray("enum");
        STATUS.stream().sorted().forEach(status::add);

        return List.of(
                def(ctx, prefix, "task_list", "Zeige die Aufgabenliste dieses Chats mit ID, Status und Titel.", list, ToolRisk.READ, fingerprint),
                def(ctx, prefix, "task_create", "Lege Aufgaben in der Liste dieses Chats an (höchstens 20 insgesamt, Titel bis 200 Zeichen).",
                        create, ToolRisk.WRITE, fingerprint),
                def(ctx, prefix, "task_update", "Setze den Status einer Aufgabe dieses Chats auf open, in_progress oder done.",
                        update, ToolRisk.WRITE, fingerprint));
    }

    private ToolDefinition def(ToolContext ctx, String prefix, String name, String description, ObjectNode schema, ToolRisk risk, String fingerprint) {
        return new ToolDefinition(prefix + name, KIND, name, name, ctx.orgId(), "Aufgaben", description, schema, risk, true, fingerprint, true);
    }

    private ObjectNode object() {
        return mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
    }

    /** The current chat, owned by the asking person in this org with an existing membership. */
    private boolean ownChat(ToolContext ctx) {
        Integer count = jdbc.queryForObject("""
                select count(*) from chat_conversation c where c.id=? and c.org_id=? and c.created_by=?
                  and exists(select 1 from membership m where m.org_id=c.org_id and m.user_id=c.created_by)""",
                Integer.class, ctx.conversationId(), ctx.orgId(), ctx.userId());
        return count != null && count == 1;
    }

    @Override public String invoke(ToolDefinition tool, JsonNode args) {
        throw new ToolNotStartedException("Der Chatkontext fehlt.");
    }

    @Override public String invoke(ToolContext ctx, ToolDefinition tool, JsonNode args) {
        if (definitionsFor(ctx).isEmpty()) throw new ToolNotStartedException("Die Aufgaben-Werkzeuge sind nicht freigegeben.");
        if (!ownChat(ctx)) throw new ToolNotStartedException(DENIED);
        Timestamp now = Timestamp.from(Instant.now());
        switch (tool.toolName()) {
            case "task_list" -> { }
            case "task_create" -> {
                List<String> titles = new ArrayList<>();
                for (JsonNode node : args.path("titles")) {
                    String title = node.isString() ? Normalizer.normalize(node.asString(), Normalizer.Form.NFC).strip() : "";
                    if (title.isEmpty() || title.length() > MAX_TITLE || title.indexOf(0) >= 0) throw new ToolNotStartedException("Ein Aufgabentitel ist leer oder zu lang.");
                    titles.add(title);
                }
                if (titles.isEmpty()) throw new ToolNotStartedException("Es fehlen Aufgaben.");
                create(ctx, titles, now);
            }
            case "task_update" -> {
                String status = args.path("status").asString("");
                if (!STATUS.contains(status)) throw new ToolNotStartedException("Der Status ist ungültig.");
                if (jdbc.update("update chat_task set status=?,updated_at=? where id=? and conversation_id=?",
                        status, now, args.path("taskId").asLong(-1), ctx.conversationId()) != 1) throw new ToolNotStartedException(DENIED);
            }
            default -> throw new ToolNotStartedException("Unbekanntes Aufgaben-Werkzeug.");
        }
        return render(ctx);
    }

    /**
     * All titles or none, in one transaction. The chat row is locked first, so concurrent creates in the same chat
     * run one after another and the count always sees the previous inserts: the cap holds under READ COMMITTED too.
     */
    private void create(ToolContext ctx, List<String> titles, Timestamp now) {
        tx.executeWithoutResult(status -> {
            var chat = jdbc.queryForList("select c.id from chat_conversation c where c.id=? and c.org_id=? and c.created_by=? for update",
                    Long.class, ctx.conversationId(), ctx.orgId(), ctx.userId());
            if (chat.isEmpty() || !ownChat(ctx)) throw new ToolNotStartedException(DENIED);
            Integer existing = jdbc.queryForObject("select count(*) from chat_task where conversation_id=?", Integer.class, ctx.conversationId());
            if (existing == null || existing + titles.size() > MAX_TASKS)
                throw new ToolNotStartedException("Ein Chat hat höchstens " + MAX_TASKS + " Aufgaben.");
            int position = existing;
            for (String title : titles) {
                jdbc.update("insert into chat_task(conversation_id,position,title,status,created_at,updated_at) values(?,?,?,'open',?,?)",
                        ctx.conversationId(), position++, title, now, now);
            }
        });
    }

    private String render(ToolContext ctx) {
        StringBuilder text = new StringBuilder("Aufgaben dieses Chats:");
        jdbc.query("select id,status,title from chat_task where conversation_id=? order by position,id", rs -> {
            String mark = switch (rs.getString(2)) {
                case "done" -> "[x]";
                case "in_progress" -> "[~]";
                default -> "[ ]";
            };
            text.append("\n").append(mark).append(" ").append(rs.getLong(1)).append(": ").append(MemoryToolAdapter.oneLine(rs.getString(3)));
        }, ctx.conversationId());
        if (text.indexOf("\n") < 0) text.append("\nKeine Aufgaben.");
        return text.toString();
    }
}
