plugins {
	`java-library`
}

dependencies {
	implementation(project(":common"))
	implementation(project(":domain"))
	implementation("tools.jackson.core:jackson-databind")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-jooq")
	implementation("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
}
