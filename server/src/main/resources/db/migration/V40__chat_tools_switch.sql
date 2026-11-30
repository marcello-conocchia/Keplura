-- TU-07a: org switch for the built-in chat search and time tools (off by default).
ALTER TABLE org_tool_setting ADD COLUMN chat_tools_enabled boolean NOT NULL DEFAULT false;
ALTER TABLE org_tool_setting ADD COLUMN chat_tools_revision bigint NOT NULL DEFAULT 0;
