ALTER TABLE shiftwork_work.chat_messages
    ADD COLUMN content_parts JSONB NOT NULL DEFAULT '[]'::jsonb;

CREATE INDEX chat_messages_by_reply_to
    ON shiftwork_work.chat_messages (thread_id, reply_to_message_id, seq)
    WHERE reply_to_message_id IS NOT NULL;
