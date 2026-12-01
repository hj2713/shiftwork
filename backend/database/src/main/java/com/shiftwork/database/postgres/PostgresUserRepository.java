package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Records;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresUserRepository implements UserRepository {

	private static final String SCHEMA = "shiftwork_auth";
	private static final String USERS_NAME = "users";
	private static final String ACTIVITY_NAME = "user_activity_days";
	private static final Table<?> USERS = DSL.table(DSL.name(SCHEMA, USERS_NAME));
	private static final Table<?> ACTIVITY = DSL.table(DSL.name(SCHEMA, ACTIVITY_NAME));
	private static final Field<UUID> ID = userField("id", UUID.class);
	private static final Field<String> ISSUER = userField("auth_issuer", String.class);
	private static final Field<UUID> SUBJECT = userField("auth_subject", UUID.class);
	private static final Field<String> EMAIL = userField("email", String.class);
	private static final Field<String> DISPLAY_NAME = userField("display_name", String.class);
	private static final Field<OffsetDateTime> JOINED_AT = userField("joined_at", OffsetDateTime.class);
	private static final Field<OffsetDateTime> PROFILE_TOKEN_ISSUED_AT =
		userField("profile_token_issued_at", OffsetDateTime.class);
	private static final Field<String> PROJECT_TYPE = userField("project_type", String.class);
	private static final Field<String> WORK_STYLE = userField("work_style", String.class);
	private static final Field<OffsetDateTime> ONBOARDING_COMPLETED_AT =
		userField("onboarding_completed_at", OffsetDateTime.class);
	private static final Field<UUID> ACTIVITY_USER_ID = DSL.field(DSL.name(ACTIVITY_NAME, "user_id"), UUID.class);
	private static final Field<LocalDate> ACTIVITY_DAY = DSL.field(DSL.name(ACTIVITY_NAME, "activity_day"), LocalDate.class);

	private final DSLContext db;

	PostgresUserRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public Optional<UUID> findUserId(String issuer, UUID subject) {
		return db.select(ID).from(USERS).where(ISSUER.eq(issuer).and(SUBJECT.eq(subject))).fetchOptional(ID);
	}

	@Override
	@Transactional
	public UUID ensureUser(Identity identity) {
		upsertProfile(identity);
		return db.select(ID).from(USERS).where(identityMatches(identity)).fetchSingle(ID);
	}

	@Override
	@Transactional
	public Profile loadAndRecordActivity(Identity identity, LocalDate today) {
		upsertProfile(identity);
		var user = db.select(ID, EMAIL, DISPLAY_NAME, JOINED_AT, PROJECT_TYPE, WORK_STYLE, ONBOARDING_COMPLETED_AT)
			.from(USERS)
			.where(identityMatches(identity))
			.fetchSingle();
		UUID userId = user.get(ID);

		db.insertInto(ACTIVITY, ACTIVITY_USER_ID, ACTIVITY_DAY)
			.values(userId, today)
			.onConflict(ACTIVITY_USER_ID, ACTIVITY_DAY)
			.doNothing()
			.execute();

		return toProfile(userId, user.get(EMAIL), user.get(DISPLAY_NAME), user.get(JOINED_AT),
			user.get(PROJECT_TYPE), user.get(WORK_STYLE), user.get(ONBOARDING_COMPLETED_AT), readActivity(userId, today));
	}

	@Override
	@Transactional
	public Profile saveOnboarding(UUID userId, String displayName, ProjectType projectType, WorkStyle workStyle) {
		var row = db.update(USERS)
			.set(DISPLAY_NAME, displayName)
			.set(PROJECT_TYPE, projectType.name())
			.set(WORK_STYLE, workStyle.name())
			.set(ONBOARDING_COMPLETED_AT, DSL.currentOffsetDateTime())
			.where(ID.eq(userId))
			.returning(ID, EMAIL, DISPLAY_NAME, JOINED_AT, PROJECT_TYPE, WORK_STYLE, ONBOARDING_COMPLETED_AT)
			.fetchOptional();
		return row.map(user -> toProfile(user.get(ID), user.get(EMAIL), user.get(DISPLAY_NAME), user.get(JOINED_AT),
			user.get(PROJECT_TYPE), user.get(WORK_STYLE), user.get(ONBOARDING_COMPLETED_AT),
			readActivity(userId, LocalDate.now(ZoneOffset.UTC)))).orElse(null);
	}

	private static Profile toProfile(UUID id, String email, String displayName, OffsetDateTime joinedAt,
		String projectType, String workStyle, OffsetDateTime completedAt, Activity activity) {
		return new Profile(id, email, displayName, joinedAt.toInstant(),
			projectType == null ? null : ProjectType.valueOf(projectType),
			workStyle == null ? null : WorkStyle.valueOf(workStyle),
			completedAt == null ? null : completedAt.toInstant(), activity);
	}

	private void upsertProfile(Identity identity) {
		OffsetDateTime issuedAt = identity.issuedAt().atOffset(ZoneOffset.UTC);

		db.insertInto(USERS, ISSUER, SUBJECT, EMAIL, DISPLAY_NAME, PROFILE_TOKEN_ISSUED_AT)
			.values(identity.issuer(), identity.subject(), identity.email(), identity.displayName(), issuedAt)
			.onConflict(ISSUER, SUBJECT)
			.doUpdate()
			.set(EMAIL, identity.email())
			.set(DISPLAY_NAME, identity.displayName())
			.set(PROFILE_TOKEN_ISSUED_AT, issuedAt)
			.where(PROFILE_TOKEN_ISSUED_AT.lt(issuedAt))
			.execute();
	}

	private Activity readActivity(UUID userId, LocalDate today) {
		return db.select(
				DSL.count().filterWhere(ACTIVITY_DAY.ge(today.minusDays(6))),
				DSL.count().filterWhere(ACTIVITY_DAY.ge(today.minusDays(13))),
				DSL.count(),
				DSL.max(ACTIVITY_DAY))
			.from(ACTIVITY)
			.where(ACTIVITY_USER_ID.eq(userId).and(ACTIVITY_DAY.between(today.minusDays(89), today)))
			.fetchSingle(Records.mapping(Activity::new));
	}

	private static Condition identityMatches(Identity identity) {
		return ISSUER.eq(identity.issuer()).and(SUBJECT.eq(identity.subject()));
	}

	private static <T> Field<T> userField(String column, Class<T> type) {
		return DSL.field(DSL.name(USERS_NAME, column), type);
	}

}
