CREATE UNIQUE INDEX chat_threads_unique_agent_dm
    ON shiftwork_work.chat_threads (company_id, owner_user_id, primary_agent_id)
    WHERE thread_kind = 'AGENT_DM' AND primary_agent_id IS NOT NULL;
