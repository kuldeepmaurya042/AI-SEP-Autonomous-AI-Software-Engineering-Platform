Recorded Messages API streams for the Claude adapter's contract tests (FR-AI-019). Event names, field
names and order follow the streaming reference (https://platform.claude.com/docs/en/api/messages-streaming,
checked 2026-11-02): message_start, content_block_start/delta/stop, ping, message_delta (cumulative
usage), message_stop, and mid-stream `error` events.
