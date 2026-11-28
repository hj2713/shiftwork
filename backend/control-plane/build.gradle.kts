import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
	id("org.springframework.boot")
}

dependencies {
	implementation(project(":database"))

	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
}

tasks.named<BootRun>("bootTestRun") {
	classpath = rootProject.extensions.getByType<SourceSetContainer>()["test"].runtimeClasspath
	mainClass.set("com.shiftwork.integration.TestShiftworkApplication")
}
