package com.shiftwork.auth.runner;

import com.shiftwork.domain.RunnerProtocol.Principal;
import java.util.Optional;

/**
 * Authenticates paired local runners presenting bearer tokens.
 */
public interface RunnerAuthenticator {

	Optional<Principal> authenticate(String rawToken);
}
