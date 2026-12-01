package com.shiftwork.database.repository;

import com.shiftwork.domain.*;
import com.shiftwork.domain.RunnerProtocol.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunnerRepository extends ShiftworkRepository {
	void saveCode(UUID id, UUID owner, UUID company, String label, String hash, Instant expiresAt);
	Optional<PairingStatus> status(UUID id, UUID owner);
	Optional<Principal> pair(String codeHash, String tokenHash, String prefix, Instant tokenExpires, Device device);
	Optional<Principal> authenticate(String hash);
	Optional<Runner> pairedDevice(UUID owner, UUID id);
	List<Runner> list(UUID owner, UUID company);
	Optional<List<UUID>> heartbeat(UUID runnerId, String version, List<ProviderKind> providers, List<ConnectionAuthKind> kinds);
	boolean revoke(UUID id, UUID owner);
	void reapStale();
}
