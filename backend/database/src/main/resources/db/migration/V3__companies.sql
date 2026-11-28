CREATE SCHEMA shiftwork_company;
REVOKE ALL ON SCHEMA shiftwork_company FROM PUBLIC;

CREATE TABLE shiftwork_company.companies (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    goal VARCHAR(4000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE shiftwork_company.company_memberships (
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id),
    role TEXT NOT NULL CHECK (role = 'OWNER'),
    PRIMARY KEY (company_id, user_id)
);

CREATE UNIQUE INDEX company_memberships_one_owner
    ON shiftwork_company.company_memberships (company_id) WHERE role = 'OWNER';

CREATE INDEX company_memberships_by_user
    ON shiftwork_company.company_memberships (user_id, company_id);
