import io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
	java
	id("org.springframework.boot") version "4.2.0" apply false
	id("io.spring.dependency-management") version "1.1.7" apply false
}

allprojects {
	apply(plugin = "java")
	apply(plugin = "io.spring.dependency-management")

	group = "com.shiftwork"
	version = "0.0.1-SNAPSHOT"

	java {
		toolchain {
			languageVersion = JavaLanguageVersion.of(25)
		}
	}

	repositories {
		mavenCentral()
	}

	configure<DependencyManagementExtension> {
		imports {
			mavenBom(SpringBootPlugin.BOM_COORDINATES)
		}
	}
}

dependencies {
	testImplementation(project(":common"))
	testImplementation(project(":domain"))
	testImplementation(project(":database"))
	testImplementation(project(":agent-adapter"))
	testImplementation(project(":tool-adapter"))
	testImplementation(project(":document-engine"))
	testImplementation(project(":execution-workspace"))
	testImplementation(project(":control-plane"))

	testImplementation("org.junit.jupiter:junit-jupiter")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation("com.tngtech.archunit:archunit:1.5.0")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
	useJUnitPlatform()
	exclude("com/shiftwork/integration/**")
}

val integrationTest by tasks.registering(Test::class) {
	description = "Runs Docker-backed PostgreSQL integration tests."
	group = "verification"
	testClassesDirs = sourceSets.test.get().output.classesDirs
	classpath = sourceSets.test.get().runtimeClasspath
	useJUnitPlatform()
	include("com/shiftwork/integration/**")
	shouldRunAfter(tasks.test)
}
