package com.keplura.server.tool;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * Adaptervertrag (TU-01). Ein Adapter kennt nur seinen Transport und seine Admin-Konfiguration.
 * Er entscheidet NICHT über Ausführung: Kontext, Freigabe, Risikoklasse, Schema, Limits und Audit
 * prüft ausschließlich {@link ToolExecutionService}. Adapter werden nie direkt vom Chat aufgerufen.
 */
public interface ToolAdapter {

    /** Adapterkennung, z. B. {@code mcp}. */
    String kind();

    /**
     * Alle Werkzeuge, die im Arbeitsbereich grundsätzlich angebunden sind — inklusive gesperrter,
     * unklassifizierter oder nicht freigegebener. Der zentrale Dienst filtert. Liest jedes Mal frisch.
     */
    List<ToolDefinition> definitions(Long spaceId);

    default List<ToolDefinition> definitionsFor(ToolContext context) { return definitions(context.spaceId()); }

    /**
     * Führt den bereits zentral geprüften Aufruf genau einmal aus. Keine automatische Wiederholung.
     * Muss selbst zeit- und größenbegrenzt sein und darf keine Zugangsdaten im Ergebnis liefern.
     *
     * @throws ToolInvocationException mit generischer, für Nutzer geeigneter Meldung
     */
    String invoke(ToolDefinition tool, JsonNode arguments);

    default String invoke(ToolContext context, ToolDefinition tool, JsonNode arguments) { return invoke(tool, arguments); }

    /** The owning prompt comes only from the server-created card, never from model arguments. */
    default String invoke(ToolContext context, ToolDefinition tool, JsonNode arguments, Long promptMessageId) {
        return invoke(context, tool, arguments);
    }

    /** TU-06b: a server whose tools need the person's own connection, which is missing (shown in the tool menu). */
    record ConnectionHint(String kind, long serverId, String name) { }

    /** Servers of this context with approved tools that are not offered because the person's connection is missing. */
    default List<ConnectionHint> missingConnections(ToolContext context) { return List.of(); }

    /**
     * TU-06d: one file or image from a tool result. {@code invalidReason}: the adapter already knows it is unusable
     * (e.g. invalid encoding, too large to decode); the central store then only notes it on the card.
     */
    record Artifact(String name, String declaredType, byte[] data, String invalidReason) {
        public Artifact(String name, String declaredType, byte[] data) { this(name, declaredType, data, null); }
        @Override public String toString() { return "Artifact[" + declaredType + ", " + (data == null ? 0 : data.length) + " bytes]"; }
    }

    /**
     * Text for the model plus artifacts for the card (TU-06d). {@code afterStore} (TU-07e2) runs exactly once after
     * the artifacts were stored or dropped, e.g. to release a memory reservation held for their bytes.
     */
    record Result(String text, List<Artifact> artifacts, Runnable afterStore) {
        public Result(String text) { this(text, List.of(), null); }
        public Result(String text, List<Artifact> artifacts) { this(text, artifacts, null); }
    }

    /**
     * Like {@link #invoke(ToolContext, ToolDefinition, JsonNode, Long)}, additionally with image/file artifacts.
     * The central service verifies, stores and limits them; the model only gets a placeholder.
     */
    default Result invokeWithArtifacts(ToolContext context, ToolDefinition tool, JsonNode arguments, Long promptMessageId) {
        return new Result(invoke(context, tool, arguments, promptMessageId), List.of());
    }

    /** Longest canonical argument JSON this adapter accepts (TU-07e1: code needs more than the default). */
    default int maxArgumentChars() { return ToolExecutionService.MAX_ARGUMENT_CHARS; }

    /** Longest result text for the model and the card, including file notes. */
    default int maxResultChars() { return ToolExecutionService.MAX_RESULT_CHARS; }

    /**
     * TU-07e2: longest raw argument string the model may send for this tool, checked before parsing. Defaults to the
     * stored limit. Only an adapter with a {@link #storedProjection} may allow more than it can store.
     */
    default int maxRawArgumentChars(ToolDefinition tool) { return maxArgumentChars(); }

    /**
     * TU-07e2: when the full arguments are too large for the card, the adapter names a small projection (e.g. path,
     * length and SHA-256) that {@code arguments_json} stores instead; the full canonical arguments then go to
     * {@code tool_call_payload} and are executed only from there. {@code null} = store the arguments as they are.
     */
    default JsonNode storedProjection(ToolDefinition tool, JsonNode arguments) { return null; }

    /** Whether this adapter ever stores a {@link #storedProjection} (then cards look up their payload preview). */
    default boolean usesPayload() { return false; }

    /** Short preview of the projected content for the card (e.g. first and last characters); {@code null} = none. */
    default String payloadPreview(ToolDefinition tool, JsonNode arguments) { return null; }

    /** Longest full canonical arguments when a {@link #storedProjection} is used. */
    default int maxPayloadChars(ToolDefinition tool) { return maxArgumentChars(); }

    /** Bounds an over-long result to {@code room} characters. Default: keep the start (TU-07e2: the terminal keeps both ends). */
    default String bound(String text, int room) { return text.substring(0, room) + "\n[gekürzt]"; }

    /** TU-07e2: largest single artifact of this adapter; the default is the TU-06d limit. */
    default long maxArtifactBytes() { return ToolArtifactStore.MAX_BYTES; }

    /** Upper bound of all artifacts of one question (of every tool) that this adapter's artifacts may still fill. */
    default long maxArtifactBytesPerQuestion() { return ToolArtifactStore.MAX_PER_QUESTION; }

    /**
     * Like {@link #invokeWithArtifacts}, with the card that was created for this call (TU-07e1: a client job is bound
     * to it). The card comes from the central service, never from model arguments.
     */
    default Result invokeForCard(ToolContext context, ToolDefinition tool, JsonNode arguments, ToolCallStore.Row card) {
        return invokeWithArtifacts(context, tool, arguments, card.promptMessageId());
    }

    /** Reference-only adapters never persist private excerpts in cards or loop checkpoints. */
    default boolean referencesOnly() { return false; }

    record Resolved(String text, String citationsJson, boolean complete) { }

    default Resolved resolve(ToolContext context, ToolDefinition tool, String stored) {
        return new Resolved(stored, "[]", true);
    }

    /** Fehler beim externen Aufruf; die Meldung darf an Modell und Audit gehen (keine Geheimnisse). */
    class ToolInvocationException extends RuntimeException {
        public ToolInvocationException(String safeMessage) {
            super(safeMessage);
        }
    }

    /** Der externe Aufruf wurde nachweislich NICHT begonnen (z. B. Ziel geändert, Zugang nicht lesbar). */
    class ToolNotStartedException extends ToolInvocationException {
        public ToolNotStartedException(String safeMessage) {
            super(safeMessage);
        }
    }
}
