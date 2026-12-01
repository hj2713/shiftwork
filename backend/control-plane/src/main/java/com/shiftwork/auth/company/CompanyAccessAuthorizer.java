package com.shiftwork.auth.company;

import com.shiftwork.auth.AuthenticatedUser;
import java.util.UUID;

/**
 * Extensible company-level authorization boundary (owner-only today; team roles/invitations later).
 */
public interface CompanyAccessAuthorizer {

	/**
	 * Verifies that {@code user} is authorized to access/mutate {@code companyId} and returns their Shiftwork user ID.
	 */
	UUID requireCompanyAccess(AuthenticatedUser user, UUID companyId);
}
