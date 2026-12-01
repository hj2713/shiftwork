package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record6;
import org.jooq.SelectConditionStep;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresCompanyRepository implements CompanyRepository {

	private static final String SCHEMA = "shiftwork_company";
	private static final String COMPANIES_NAME = "companies";
	private static final String MEMBERSHIPS_NAME = "company_memberships";
	private static final String OWNER = "OWNER";
	private static final Table<?> COMPANIES = DSL.table(DSL.name(SCHEMA, COMPANIES_NAME));
	private static final Table<?> MEMBERSHIPS = DSL.table(DSL.name(SCHEMA, MEMBERSHIPS_NAME));
	private static final Field<UUID> ID = DSL.field(DSL.name(COMPANIES_NAME, "id"), UUID.class);
	private static final Field<String> NAME = DSL.field(DSL.name(COMPANIES_NAME, "name"), String.class);
	private static final Field<String> GOAL = DSL.field(DSL.name(COMPANIES_NAME, "goal"), String.class);
	private static final Field<OffsetDateTime> CREATED_AT =
		DSL.field(DSL.name(COMPANIES_NAME, "created_at"), OffsetDateTime.class);
	private static final Field<OffsetDateTime> EMERGENCY_PAUSED_AT =
		DSL.field(DSL.name(COMPANIES_NAME, "emergency_paused_at"), OffsetDateTime.class);
	private static final Field<String> EMERGENCY_PAUSED_REASON =
		DSL.field(DSL.name(COMPANIES_NAME, "emergency_paused_reason"), String.class);
	private static final Field<UUID> COMPANY_ID = DSL.field(DSL.name(MEMBERSHIPS_NAME, "company_id"), UUID.class);
	private static final Field<UUID> USER_ID = DSL.field(DSL.name(MEMBERSHIPS_NAME, "user_id"), UUID.class);
	private static final Field<String> ROLE = DSL.field(DSL.name(MEMBERSHIPS_NAME, "role"), String.class);

	private final DSLContext db;

	PostgresCompanyRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	@Transactional
	public Company createOwnedCompany(UUID ownerUserId, String name, String goal) {
		var company = db.insertInto(COMPANIES, NAME, GOAL)
			.values(name, goal)
			.returningResult(ID, NAME, GOAL, CREATED_AT, EMERGENCY_PAUSED_AT, EMERGENCY_PAUSED_REASON)
			.fetchSingle(PostgresCompanyRepository::toCompany);

		db.insertInto(MEMBERSHIPS, COMPANY_ID, USER_ID, ROLE)
			.values(company.id(), ownerUserId, OWNER)
			.execute();
		db.execute("""
			insert into shiftwork_company.company_workspaces (company_id, storage_key)
			values (?, ?)
			on conflict (company_id) do nothing
			""", company.id(), "workspaces/" + company.id() + "/repo");
		return company;
	}

	@Override
	public List<Company> listOwnedBy(UUID ownerUserId) {
		return selectOwnedBy(ownerUserId).orderBy(CREATED_AT.desc(), ID)
			.fetch(PostgresCompanyRepository::toCompany);
	}

	@Override
	public Optional<Company> findOwnedBy(UUID companyId, UUID ownerUserId) {
		return selectOwnedBy(ownerUserId).and(ID.eq(companyId)).fetchOptional(PostgresCompanyRepository::toCompany);
	}

	@Override
	public Optional<Workspace> openOwnedBy(UUID companyId, UUID ownerUserId) {
		return db.fetchOptional("""
			select c.id, c.name, c.goal, c.created_at, c.emergency_paused_at, c.emergency_paused_reason,
			       (select count(*) from shiftwork_agent.agents where company_id = c.id) as agent_count,
			       (select count(*) from shiftwork_work.tasks where company_id = c.id) as task_count,
			       (select count(*) from shiftwork_work.company_documents where company_id = c.id) as document_count
			  from shiftwork_company.companies c
			  join shiftwork_company.company_memberships m on m.company_id = c.id
			 where c.id = ? and m.user_id = ? and m.role = 'OWNER'
			""", companyId, ownerUserId).map(row -> new Workspace(
			new Company(row.get("id", UUID.class), row.get("name", String.class), row.get("goal", String.class),
				row.get("created_at", OffsetDateTime.class).toInstant(),
				row.get("emergency_paused_at", OffsetDateTime.class) == null ? null : row.get("emergency_paused_at", OffsetDateTime.class).toInstant(),
				row.get("emergency_paused_reason", String.class)),
			row.get("agent_count", int.class), row.get("task_count", int.class), row.get("document_count", int.class)));
	}

	@Override
	@Transactional
	public Optional<Company> updateOwnedBy(UUID companyId, UUID ownerUserId, String name, String goal) {
		Condition isOwner = DSL.exists(
			DSL.selectOne()
				.from(MEMBERSHIPS)
				.where(COMPANY_ID.eq(ID).and(USER_ID.eq(ownerUserId)).and(ROLE.eq(OWNER)))
		);
		return db.update(COMPANIES)
			.set(NAME, name)
			.set(GOAL, goal)
			.where(ID.eq(companyId).and(isOwner))
			.returningResult(ID, NAME, GOAL, CREATED_AT, EMERGENCY_PAUSED_AT, EMERGENCY_PAUSED_REASON)
			.fetchOptional(PostgresCompanyRepository::toCompany);
	}

	@Override
	public boolean isEmergencyPaused(UUID companyId) {
		return Boolean.TRUE.equals(db.fetchOptional(
			"select emergency_paused_at is not null from shiftwork_company.companies where id = ?", companyId)
			.map(row -> row.get(0, Boolean.class)).orElse(false));
	}

	@Override
	public Optional<EmergencyPauseState> findEmergencyPause(UUID companyId, UUID ownerUserId) {
		return db.fetchOptional("""
			select c.id, c.emergency_paused_at, c.emergency_paused_reason
			  from shiftwork_company.companies c
			  join shiftwork_company.company_memberships m on m.company_id = c.id
			 where c.id = ? and m.user_id = ? and m.role = 'OWNER'
			""", companyId, ownerUserId).map(row -> {
			Instant pausedAt = row.get(1, Instant.class);
			return new EmergencyPauseState(row.get(0, UUID.class), pausedAt != null, row.get(2, String.class), pausedAt, 0);
		});
	}

	@Override
	@Transactional
	public Optional<EmergencyPauseState> setEmergencyPause(UUID companyId, UUID ownerUserId, boolean paused, String reason) {
		var locked = db.fetchOptional("""
			select c.id
			  from shiftwork_company.companies c
			  join shiftwork_company.company_memberships m on m.company_id = c.id
			 where c.id = ? and m.user_id = ? and m.role = 'OWNER'
			 for update of c
			""", companyId, ownerUserId);
		if (locked.isEmpty()) return Optional.empty();
		var updated = db.fetchSingle("""
			update shiftwork_company.companies
			   set emergency_paused_at = case when ? then clock_timestamp() else null end,
			       emergency_paused_reason = case when ? then ? else null end,
			       emergency_paused_by_user_id = case when ? then ? else null end
			 where id = ?
			 returning emergency_paused_at, emergency_paused_reason
			""", paused, paused, reason, paused, ownerUserId, companyId);
		Instant pausedAt = updated.get(0, Instant.class);
		return Optional.of(new EmergencyPauseState(companyId, pausedAt != null, updated.get(1, String.class), pausedAt, 0));
	}

	@Override
	public List<CompanyMember> listMembers(UUID companyId) {
		return db.fetch("""
			select u.id, coalesce(nullif(btrim(u.display_name), ''), u.email) as display_name, u.email, m.role
			  from shiftwork_company.company_memberships m
			  join shiftwork_auth.users u on u.id = m.user_id
			 where m.company_id = ?
			 order by case when m.role = 'OWNER' then 0 else 1 end, display_name, u.id
			""", companyId).map(r -> new CompanyMember(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, String.class), r.get(3, String.class)));
	}

	@Override
	public boolean isMember(UUID companyId, UUID userId) {
		if (companyId == null || userId == null) return false;
		return Boolean.TRUE.equals(db.fetchOptional("""
			select exists(
			  select 1 from shiftwork_company.company_memberships
			   where company_id = ? and user_id = ?
			)
			""", companyId, userId).map(r -> r.get(0, Boolean.class)).orElse(false));
	}

	private SelectConditionStep<Record6<UUID, String, String, OffsetDateTime, OffsetDateTime, String>> selectOwnedBy(UUID userId) {
		Condition owner = USER_ID.eq(userId).and(ROLE.eq(OWNER));
		return db.select(ID, NAME, GOAL, CREATED_AT, EMERGENCY_PAUSED_AT, EMERGENCY_PAUSED_REASON).from(COMPANIES)
			.join(MEMBERSHIPS).on(COMPANY_ID.eq(ID)).where(owner);
	}

	private static Company toCompany(Record6<UUID, String, String, OffsetDateTime, OffsetDateTime, String> row) {
		return new Company(row.value1(), row.value2(), row.value3(), row.value4().toInstant(),
			row.value5() == null ? null : row.value5().toInstant(), row.value6());
	}

}
