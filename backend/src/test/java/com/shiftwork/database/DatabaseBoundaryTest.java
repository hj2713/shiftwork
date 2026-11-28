package com.shiftwork.database;

import com.shiftwork.auth.CurrentUserService;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class DatabaseBoundaryTest {

	private static final String DATABASE = "com.shiftwork.database..";
	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
		.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
		.importPackages("com.shiftwork");

	@Test
	void databaseTechnologyStaysInsideTheDatabasePackage() {
		noClasses().that().resideOutsideOfPackage(DATABASE)
			.should().dependOnClassesThat().resideInAnyPackage(
				"java.sql..", "javax.sql..", "org.jooq..", "org.postgresql..", "org.flywaydb..",
				"org.springframework.jdbc..", "com.shiftwork.database.generated..")
			.check(PRODUCTION_CLASSES);
	}

	@Test
	void onlyOwningServicesDependOnRepositoryInterfaces() {
		assertOnlyServiceUsesRepository(CurrentUserService.class.getName(), UserRepository.class);
		assertOnlyServiceUsesRepository("com.shiftwork.company.CompanyService", CompanyRepository.class);
	}

	private static void assertOnlyServiceUsesRepository(String service, Class<?> repository) {
		noClasses().that().resideOutsideOfPackage(DATABASE).and().doNotHaveFullyQualifiedName(service)
			.should().dependOnClassesThat().haveFullyQualifiedName(repository.getName())
			.check(PRODUCTION_CLASSES);
	}

}
