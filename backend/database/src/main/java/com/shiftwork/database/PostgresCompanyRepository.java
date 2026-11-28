package com.shiftwork.database;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record4;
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
			.returningResult(ID, NAME, GOAL, CREATED_AT)
			.fetchSingle(PostgresCompanyRepository::toCompany);

		db.insertInto(MEMBERSHIPS, COMPANY_ID, USER_ID, ROLE)
			.values(company.id(), ownerUserId, OWNER)
			.execute();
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
			.returningResult(ID, NAME, GOAL, CREATED_AT)
			.fetchOptional(PostgresCompanyRepository::toCompany);
	}

	private SelectConditionStep<Record4<UUID, String, String, OffsetDateTime>> selectOwnedBy(UUID userId) {
		Condition owner = USER_ID.eq(userId).and(ROLE.eq(OWNER));
		return db.select(ID, NAME, GOAL, CREATED_AT).from(COMPANIES)
			.join(MEMBERSHIPS).on(COMPANY_ID.eq(ID)).where(owner);
	}

	private static Company toCompany(Record4<UUID, String, String, OffsetDateTime> row) {
		return new Company(row.value1(), row.value2(), row.value3(), row.value4().toInstant());
	}

}
