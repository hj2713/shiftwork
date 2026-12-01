ALTER TABLE shiftwork_work.tasks ADD COLUMN goal_snapshot VARCHAR(4000);

UPDATE shiftwork_work.tasks t SET goal_snapshot = c.goal
FROM shiftwork_company.companies c WHERE c.id = t.company_id;

ALTER TABLE shiftwork_work.tasks ADD CONSTRAINT tasks_company_id_id_key UNIQUE (company_id, id);
ALTER TABLE shiftwork_work.company_documents ADD CONSTRAINT company_documents_company_id_id_key UNIQUE (company_id, id);

CREATE TABLE shiftwork_work.task_documents (
    company_id UUID NOT NULL,
    task_id UUID NOT NULL,
    document_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position BETWEEN 1 AND 20),
    PRIMARY KEY (company_id, task_id, document_id),
    UNIQUE (company_id, task_id, position),
    FOREIGN KEY (company_id, task_id) REFERENCES shiftwork_work.tasks (company_id, id) ON DELETE CASCADE,
    FOREIGN KEY (company_id, document_id) REFERENCES shiftwork_work.company_documents (company_id, id) ON DELETE CASCADE
);

CREATE INDEX task_documents_by_document ON shiftwork_work.task_documents (company_id, document_id);
