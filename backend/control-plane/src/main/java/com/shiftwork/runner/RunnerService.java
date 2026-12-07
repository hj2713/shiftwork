package com.shiftwork.runner;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.auth.runner.RunnerAuthenticator;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.RunnerRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.RunnerProtocol.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class RunnerService implements RunnerAuthenticator {
	private final RunnerRepository runners;
	private final CurrentUserService users;
	private final CompanyService companies;
	private final RunnerTokenService tokens;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.shiftwork.run.Phase4HarnessService phase4Harness;

	RunnerService(RunnerRepository runners, CurrentUserService users, CompanyService companies, RunnerTokenService tokens) {
		this.runners = runners;
		this.users = users;
		this.companies = companies;
		this.tokens = tokens;
	}

	record PairingCode(UUID pairingCodeId, String pairingCode, String cliCommand, Instant expiresAt) {
		@Override public String toString() { return "PairingCode[id=" + pairingCodeId + "]"; }
	}
	record Paired(UUID runnerId, String runnerToken, Instant expiresAt) {
		@Override public String toString() { return "Paired[runnerId=" + runnerId + "]"; }
	}
	record Heartbeat(String status, Instant serverTime, List<UUID> cancelRunIds,
		List<com.shiftwork.domain.Phase4HarnessModels.SteeringCommand> steeringCommands) {
		Heartbeat(String status, Instant serverTime, List<UUID> cancelRunIds) {
			this(status, serverTime, cancelRunIds, List.of());
		}
	}

	PairingCode issue(AuthenticatedUser user, String label, UUID companyId) {
		UUID owner = companyId == null ? users.resolveOrCreateUserId(user) : companies.requireOwner(user, companyId);
		UUID id = UUID.randomUUID();
		String code = tokens.generate("swp_");
		Instant expires = Instant.now().plus(Duration.ofMinutes(10));
		runners.saveCode(id, owner, companyId, label.strip(), tokens.hash(code), expires);
		return new PairingCode(id, code, "node runner/src/cli.mjs pair", expires);
	}

	record Status(UUID pairingCodeId, String status, UUID runnerId, Runner runner, Instant expiresAt) {}

	Status status(AuthenticatedUser user, UUID id) {
		UUID owner = users.findUserId(user).orElseThrow(ApiException::notFound);
		var attempt = runners.status(id, owner).orElseThrow(ApiException::notFound);
		Runner device = attempt.runnerId() == null ? null : runners.pairedDevice(owner, attempt.runnerId()).orElseThrow(ApiException::notFound);
		return new Status(id, attempt.status(), attempt.runnerId(), device, attempt.expiresAt());
	}

	Paired pair(String code, Device device) {
		if (!code.matches("swp_[A-Za-z0-9_-]{43}")) throw unauthorized();
		String token = tokens.generate("swr_");
		Instant expires = Instant.now().plus(Duration.ofDays(30));
		Principal runner = runners.pair(tokens.hash(code), tokens.hash(token), token.substring(0, 10), expires, device)
			.orElseThrow(RunnerService::unauthorized);
		return new Paired(runner.runnerId(), token, expires);
	}

	@Override
	public Optional<Principal> authenticate(String token) {
		return token != null && token.matches("swr_[A-Za-z0-9_-]{43}")
			? runners.authenticate(tokens.hash(token))
			: Optional.empty();
	}

	List<Runner> list(AuthenticatedUser user, UUID companyId) {
		if (companyId != null) return runners.list(companies.requireOwner(user, companyId), companyId);
		return users.findUserId(user).map(owner -> runners.list(owner, null)).orElseGet(List::of);
	}

	Heartbeat heartbeat(Principal runner, String version, List<ProviderKind> providers, List<ConnectionAuthKind> kinds) {
		return heartbeat(runner, version, providers, kinds, List.of());
	}

	Heartbeat heartbeat(Principal runner, String version, List<ProviderKind> providers, List<ConnectionAuthKind> kinds,
		List<UUID> activeRunIds) {
		var cancels = runners.heartbeat(runner.runnerId(), version, providers, kinds).orElseThrow(RunnerService::unauthorized);
		List<com.shiftwork.domain.Phase4HarnessModels.SteeringCommand> steering =
			phase4Harness == null || activeRunIds == null || activeRunIds.isEmpty()
				? List.of()
				: phase4Harness.listPendingSteeringForRuns(activeRunIds);
		return new Heartbeat("ONLINE", Instant.now(), cancels, steering);
	}

	void revoke(AuthenticatedUser user, UUID id) {
		if (!users.findUserId(user).map(owner -> runners.revoke(id, owner)).orElse(false)) throw ApiException.notFound();
	}

	@Scheduled(fixedDelayString = "${shiftwork.runner.reap-interval-ms:15000}")
	void reapStale() { runners.reapStale(); }

	private static ApiException unauthorized() {
		return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_RUNNER_CREDENTIAL", "Runner authentication failed");
	}
}
