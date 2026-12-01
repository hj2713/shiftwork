import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
	id("org.springframework.boot")
}

dependencies {
	implementation(project(":common"))
	implementation(project(":domain"))
	implementation(project(":database"))
	implementation(project(":agent-adapter"))
	implementation(project(":tool-adapter"))
	implementation(project(":document-engine"))
	implementation(project(":execution-workspace"))

	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework:spring-tx")
}

tasks.named<BootRun>("bootTestRun") {
	classpath = rootProject.extensions.getByType<SourceSetContainer>()["test"].runtimeClasspath
	mainClass.set("com.shiftwork.integration.TestShiftworkApplication")
}
