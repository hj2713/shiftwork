package com.shiftwork.database;

import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.auth.company.OwnerOnlyCompanyAuthorizer;
import com.shiftwork.database.repository.*;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class DatabaseBoundaryTest {

	private static final String DATABASE = "com.shiftwork.database..";
	private static final String POSTGRES_IMPL = "com.shiftwork.database.postgres..";
	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
		.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
		.importPackages("com.shiftwork");

	@Test
	void databaseTechnologyAndPostgresImplsStayInsidePostgresPackage() {
		noClasses().that().resideOutsideOfPackage(POSTGRES_IMPL)
			.should().dependOnClassesThat().resideInAnyPackage(
				"java.sql..", "javax.sql..", "org.jooq..", "org.postgresql..", "org.flywaydb..",
				"org.springframework.jdbc..", POSTGRES_IMPL, "com.shiftwork.database.generated..")
			.check(PRODUCTION_CLASSES);
	}

	@Test
	void onlyOwningServicesDependOnRepositoryInterfaces() {
		assertOnlyClassesUseRepository(RunnerRepository.class, "com.shiftwork.runner.RunnerService");
		assertOnlyClassesUseRepository(ConnectionRepository.class, "com.shiftwork.connection.ConnectionService");
		assertOnlyClassesUseRepository(AgentRepository.class, "com.shiftwork.agent.AgentService");
		assertOnlyClassesUseRepository(AuditRepository.class, "com.shiftwork.audit.core.AuditService");
		assertOnlyClassesUseRepository(DocumentRepository.class, "com.shiftwork.doc.DocumentService");
		assertOnlyClassesUseRepository(TaskRepository.class, "com.shiftwork.task.TaskService");
		assertOnlyClassesUseRepository(TaskTypeRepository.class, "com.shiftwork.task.TaskTypeService");
		assertOnlyClassesUseRepository(TaskWorkProductRepository.class, "com.shiftwork.task.TaskWorkProductService");
		assertOnlyClassesUseRepository(TaskReviewRepository.class, "com.shiftwork.task.TaskReviewService");
		assertOnlyClassesUseRepository(TaskClarificationRepository.class, "com.shiftwork.task.TaskClarificationService");
		assertOnlyClassesUseRepository(TaskWakeupRepository.class, "com.shiftwork.task.TaskWakeupService");
		assertOnlyClassesUseRepository(TaskRunRepository.class, "com.shiftwork.run.RunService");
		assertOnlyClassesUseRepository(RunSpillRepository.class, "com.shiftwork.run.RunSpillService");
		assertOnlyClassesUseRepository(VerificationRepository.class, "com.shiftwork.run.RunVerificationService");
		assertOnlyClassesUseRepository(Phase4HarnessRepository.class, "com.shiftwork.run.Phase4HarnessService");
		assertOnlyClassesUseRepository(ChatRepository.class, "com.shiftwork.chat.ChatService");
		assertOnlyClassesUseRepository(ToolGrantRepository.class, "com.shiftwork.tools.ToolGrantService");
		assertOnlyClassesUseRepository(CostBudgetRepository.class, "com.shiftwork.governance.CostBudgetService");
		assertOnlyClassesUseRepository(ApprovalRepository.class, "com.shiftwork.governance.ApprovalService");
		assertOnlyClassesUseRepository(AgentMemoryRepository.class, "com.shiftwork.governance.AgentMemoryService");
		assertOnlyClassesUseRepository(AgentSecretRepository.class, "com.shiftwork.governance.AgentSecretService");
		assertOnlyClassesUseRepository(UserRepository.class, CurrentUserService.class.getName());
		assertOnlyClassesUseRepository(CompanyRepository.class,
			"com.shiftwork.company.CompanyService", OwnerOnlyCompanyAuthorizer.class.getName());
		assertOnlyClassesUseRepository(CompanyWorkspaceRepository.class,
			"com.shiftwork.company.CompanyWorkspaceService");
		assertOnlyClassesUseRepository(Phase5MemoryRepository.class,
			"com.shiftwork.governance.TieredMemoryService");
		assertOnlyClassesUseRepository(RunCheckpointRepository.class,
			"com.shiftwork.run.RunCheckpointService");
		assertOnlyClassesUseRepository(WatchdogInterventionRepository.class,
			"com.shiftwork.run.RunWatchdogService");
		assertOnlyClassesUseRepository(CloudSandboxRepository.class,
			"com.shiftwork.run.CloudSandboxService");
		assertOnlyClassesUseRepository(GitHubInstallationRepository.class,
			"com.shiftwork.company.GitHubAppService");
	}

	@Test
	void commonAndDomainStayFrameworkAndDatabaseFree() {
		noClasses().that().resideInAnyPackage("com.shiftwork.common..", "com.shiftwork.domain..")
			.should().dependOnClassesThat().resideInAnyPackage(
				"org.springframework..", "jakarta..", "org.jooq..", "java.sql..", "javax.sql..", DATABASE)
			.check(PRODUCTION_CLASSES);
	}

	@Test
	void adaptersToolsAndDocumentEngineStayDecoupledFromWebAndDatabase() {
		noClasses().that().resideInAnyPackage("com.shiftwork.adapter..", "com.shiftwork.tool..", "com.shiftwork.document..")
			.should().dependOnClassesThat().resideInAnyPackage(
				DATABASE, "org.jooq..", "java.sql..", "javax.sql..", "org.springframework.web..")
			.check(PRODUCTION_CLASSES);
	}

	private static void assertOnlyClassesUseRepository(Class<?> repository, String... allowedClasses) {
		var rule = noClasses().that().resideOutsideOfPackage(DATABASE);
		for (String allowed : allowedClasses) {
			rule = rule.and().doNotHaveFullyQualifiedName(allowed);
		}
		rule.should().dependOnClassesThat().haveFullyQualifiedName(repository.getName())
			.check(PRODUCTION_CLASSES);
	}
}
