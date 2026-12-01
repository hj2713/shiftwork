plugins {
	`java-library`
}

dependencies {
	implementation(project(":common"))
	implementation(project(":domain"))
	implementation("tools.jackson.core:jackson-databind")
}
