package com.shiftwork.integration;

import java.time.Duration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(
			DockerImageName.parse("supabase/postgres:17.12.0.005").asCompatibleSubstituteFor("postgres")
		)
			.withDatabaseName("shiftwork")
			.withUsername("supabase_admin")
			.withPassword("postgres")
			.withCommand("postgres", "-D", "/etc/postgresql", "-c", "fsync=off")
			.waitingFor(
				new WaitAllStrategy(WaitAllStrategy.Mode.WITH_OUTER_TIMEOUT)
					.withStrategy(Wait.forLogMessage(".*PostgreSQL init process complete; ready for start up.*\\s", 1))
					.withStrategy(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
					.withStrategy(Wait.forListeningPort())
					.withStartupTimeout(Duration.ofSeconds(90))
			);
	}

}
