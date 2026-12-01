package com.shiftwork.connection;

import com.shiftwork.domain.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ProviderConnectionResolverService implements ProviderConnectionResolver {
	private final ConnectionService connections;
	public ProviderConnectionResolverService(ConnectionService connections) { this.connections = connections; }

	@Override
	public EffectiveConnectionResolution inspect(ResolutionContext context) {
		return inspect(context,true,null,null);
	}

	public EffectiveConnectionResolution inspect(AgentProfile agent, UUID override, boolean manual) {
		var s = agent.settings();
		return inspect(new ResolutionContext(agent.companyId(),agent.id(),agent.responsibleUserId(),null,
			s.connectionOverrideId(),override,s.provider(),manual),s.useResponsibleUserDefault(),s.preferredAuthKind(),s.runnerId());
	}

	private EffectiveConnectionResolution inspect(ResolutionContext ctx, boolean useDefault, ConnectionAuthKind preference, UUID pinnedRunner) {
		var trace = new ArrayList<ConnectionResolutionStep>();
		String blocked = "NO_CONNECTION";
		for (ResolutionTier tier : ResolutionTier.values()) {
			if (tier==ResolutionTier.MANUAL_FALLBACK) {
				trace.add(new ConnectionResolutionStep(tier,ctx.allowManualFallback(),null,null,ctx.allowManualFallback()?"MATCHED":"DISABLED"));
				return new EffectiveConnectionResolution(null,ctx.allowManualFallback()?tier:null,null,BillingModel.MANUAL_UNKNOWN,
					ctx.allowManualFallback()?null:blocked,List.copyOf(trace));
			}
			UUID override = switch (tier) {
				case TASK_OVERRIDE -> ctx.runOverrideConnectionId();
				case AGENT_OVERRIDE -> ctx.agentOverrideConnectionId();
				default -> null;
			};
			Optional<ConnectionSummary> candidate = switch (tier) {
				case TASK_OVERRIDE, AGENT_OVERRIDE -> override == null ? Optional.empty() :
					connections.eligible(ctx.responsibleUserId(),ctx.companyId(),override);
				case RESPONSIBLE_USER_DEFAULT -> useDefault ? connections.defaultFor(ctx.responsibleUserId(),null) : Optional.empty();
				case COMPANY_SHARED_POOL -> connections.defaultFor(ctx.responsibleUserId(),ctx.companyId());
				default -> Optional.empty();
			};
			if (candidate.isEmpty()) {
				trace.add(new ConnectionResolutionStep(tier,false,null,null,override == null ? "NOT_SET":"USER_BOUNDARY_BLOCKED"));
				continue;
			}
			var c = candidate.get();
			String reason = unavailable(ctx,c,preference,pinnedRunner);
			trace.add(new ConnectionResolutionStep(tier,reason==null,c.id(),c.label(),reason==null?"MATCHED":reason));
			if (reason==null) return new EffectiveConnectionResolution(c,tier,c.ownerDisplayName(),
				c.authKind()==ConnectionAuthKind.MANUAL_HANDOFF ? BillingModel.MANUAL_UNKNOWN :
				c.authKind()==ConnectionAuthKind.CLOUD_SIWC_OAUTH ? BillingModel.SUBSCRIPTION_ALLOWANCE :
				c.authKind()==ConnectionAuthKind.SERVER_API_KEY ? BillingModel.API_METERED : BillingModel.LOCAL_BYO,
				null,List.copyOf(trace));
			if (blocked.equals("NO_CONNECTION")) blocked=reason;
		}
		throw new IllegalStateException("Missing fallback tier");
	}

	private String unavailable(ResolutionContext ctx, ConnectionSummary c, ConnectionAuthKind preference, UUID pin) {
		if (c.health()==ConnectionHealth.DISABLED || c.health()==ConnectionHealth.NEEDS_REAUTH) return c.health().name();
		if (c.health()==ConnectionHealth.RATE_LIMITED && (c.rateLimitResetAt()==null || c.rateLimitResetAt().isAfter(Instant.now()))) return "RATE_LIMITED";
		if (c.authKind()==ConnectionAuthKind.MANUAL_HANDOFF) return ctx.allowManualFallback()?null:"MANUAL_DISABLED";
		if (ctx.preferredProvider()!=null && c.provider()!=ctx.preferredProvider() || preference!=null && c.authKind()!=preference) return "MODE_MISMATCH";
		if (c.authKind()==ConnectionAuthKind.CLOUD_SIWC_OAUTH) {
			return connections.isCloudSiwcAvailable() ? null : "CLOUD_EXECUTION_UNAVAILABLE";
		}
		if (c.authKind()==ConnectionAuthKind.SERVER_API_KEY) {
			return connections.isServerApiKeyAvailable() ? null : "CLOUD_EXECUTION_UNAVAILABLE";
		}
		if (!c.capabilities().requiresLocalRunner()) return "CLOUD_EXECUTION_UNAVAILABLE";
		if (pin!=null && c.runnerId()!=null && !pin.equals(c.runnerId())) return "RUNNER_MISMATCH";
		return connections.runnerAvailable(c,ctx.companyId(),pin) ? null : "RUNNER_OFFLINE";
	}

	@Override
	public Optional<ResolvedCredential> resolveForExecution(ResolutionContext ctx) {
		var resolution = inspect(ctx);
		var c = resolution.resolvedConnection();
		if (c != null) return Optional.of(new ResolvedCredential(c.id(),resolution.winningTier(),c.provider(),c.authKind(),
			c.scope(),resolution.billingModel(),c.ownerUserId(),c.runnerId(),null,null,null,c.capabilities()));
		if (resolution.winningTier()!=ResolutionTier.MANUAL_FALLBACK) return Optional.empty();
		return Optional.of(new ResolvedCredential(null,ResolutionTier.MANUAL_FALLBACK,ProviderKind.MANUAL,
			ConnectionAuthKind.MANUAL_HANDOFF,ConnectionScope.USER_PERSONAL,BillingModel.MANUAL_UNKNOWN,ctx.responsibleUserId(),
			null,null,null,null,RuntimeCapabilities.forMode(ProviderKind.MANUAL,ConnectionAuthKind.MANUAL_HANDOFF)));
	}
}
