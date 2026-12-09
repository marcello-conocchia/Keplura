package com.keplura.server.terminal;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TU-07e2 (T10): every place in the server code that deletes chats, attachments, spaces, memberships, orgs or users
 * must run through the common deletion hook, i.e. publish the matching event in the same file (the deleting
 * transaction). A new deletion path without it turns this test red. Covered: SQL deletes on the tables, JPQL deletes on
 * the entities and calls of {@code delete*} methods of their repositories.
 */
class TerminalDeletionInventoryTest {
    static final Path SOURCES = Path.of("src/main/java/com/keplura/server");

    /** Deleted thing → events of which at least one must be published in the deleting file. */
    static final Map<String, Set<String>> REQUIRED = Map.of(
            "chat", Set.of("ConversationDeletingEvent", "SpaceDeletingEvent", "OrgDeletingEvent"),
            "attachment", Set.of("AttachmentDeletingEvent", "ConversationDeletingEvent", "SpaceDeletingEvent", "OrgDeletingEvent"),
            "space", Set.of("SpaceDeletingEvent", "OrgDeletingEvent"),
            "membership", Set.of("MemberRemovingEvent", "OrgDeletingEvent"),
            "org", Set.of("OrgDeletingEvent"),
            "user", Set.of()); // no user deletion exists; one added later must bring its hook (and this map entry)

    record Finding(Path file, String thing, String text) { }

    static final List<Map.Entry<Pattern, String>> PATTERNS = List.of(
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+chat_conversation\\b"), "chat"),
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+chat_attachment\\b"), "attachment"),
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+space\\b"), "space"),
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+membership\\b"), "membership"),
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+organization\\b"), "org"),
            Map.entry(Pattern.compile("(?i)delete\\s+from\\s+app_user\\b"), "user"),
            Map.entry(Pattern.compile("delete\\s+from\\s+Conversation\\b"), "chat"),
            Map.entry(Pattern.compile("delete\\s+from\\s+Space\\b"), "space"),
            Map.entry(Pattern.compile("delete\\s+from\\s+Membership\\b"), "membership"),
            Map.entry(Pattern.compile("delete\\s+from\\s+Organization\\b"), "org"),
            Map.entry(Pattern.compile("delete\\s+from\\s+User\\b"), "user"),
            Map.entry(Pattern.compile("\\b(conversationRepository|chatRepository)\\s*\\.\\s*delete\\w*\\s*\\("), "chat"),
            Map.entry(Pattern.compile("\\bspaceRepository\\s*\\.\\s*delete\\w*\\s*\\("), "space"),
            Map.entry(Pattern.compile("\\bmembershipRepository\\s*\\.\\s*delete\\w*\\s*\\("), "membership"),
            Map.entry(Pattern.compile("\\borganizationRepository\\s*\\.\\s*delete\\w*\\s*\\("), "org"),
            Map.entry(Pattern.compile("\\buserRepository\\s*\\.\\s*delete\\w*\\s*\\("), "user"));

    static List<Finding> scan(Path root) throws IOException {
        List<Finding> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                for (var p : PATTERNS) {
                    var m = p.getKey().matcher(text);
                    while (m.find()) out.add(new Finding(file, p.getValue(), m.group()));
                }
            }
        }
        return out;
    }

    /** Repository interfaces only declare deletes; their callers are checked through the repository patterns. */
    static boolean declaration(Path file) {
        return file.getFileName().toString().endsWith("Repository.java");
    }

    static List<String> violations(List<Finding> findings) throws IOException {
        List<String> out = new ArrayList<>();
        for (Finding f : findings) {
            if (declaration(f.file())) continue;
            String text = Files.readString(f.file());
            boolean hooked = REQUIRED.get(f.thing()).stream().anyMatch(event -> text.contains("new " + event + "(")
                    || text.contains("onSpaceDeleting(") && event.equals("SpaceDeletingEvent")
                    || text.contains("onOrgDeleting(") && event.equals("OrgDeletingEvent"));
            if (!hooked) out.add(f.file().getFileName() + ": " + f.text());
        }
        return out;
    }

    @Test void everyDeletionPathPublishesTheCommonHook() throws IOException {
        var findings = scan(SOURCES);
        // The scan sees the known paths (a broken scan would pass trivially).
        assertThat(findings).extracting(f -> f.file().getFileName().toString())
                .contains("ChatService.java", "ChatRepository.java", "SpaceService.java", "OrgService.java", "ChatContextService.java");
        assertThat(violations(findings)).isEmpty();
    }

    @Test void aDeletionWithoutTheHookIsFound(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("UserCleanup.java"), """
                class UserCleanup { void run() { jdbc.update("delete from app_user where id = ?", 1); } }""");
        Files.writeString(dir.resolve("ChatPurge.java"), """
                class ChatPurge { void run() { jdbc.update("DELETE FROM chat_conversation where org_id = ?", 1); } }""");
        Files.writeString(dir.resolve("Leave.java"), """
                class Leave { void run() { membershipRepository.deleteByOrgIdAndUserId(1L, 2L); } }""");
        Files.writeString(dir.resolve("Hooked.java"), """
                class Hooked { void run() { events.publishEvent(new MemberRemovingEvent(1L, 2L)); membershipRepository.delete(m); } }""");
        assertThat(violations(scan(dir))).hasSize(3).noneMatch(v -> v.startsWith("Hooked.java"));
    }
}
