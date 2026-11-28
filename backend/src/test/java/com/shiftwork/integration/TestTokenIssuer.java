package com.shiftwork.integration;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.function.Consumer;

final class TestTokenIssuer implements AutoCloseable {

	private final ECKey key;
	private final HttpServer server;

	TestTokenIssuer() throws IOException, JOSEException {
		key = new ECKeyGenerator(Curve.P_256).keyID("integration-test").generate();
		var publicKeys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/auth/v1/.well-known/jwks.json", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, publicKeys.length);
				exchange.getResponseBody().write(publicKeys);
			}
		});
		server.start();
	}

	String issuer() {
		return "http://127.0.0.1:" + server.getAddress().getPort() + "/auth/v1";
	}

	String sign(Consumer<JWTClaimsSet.Builder> customize) throws JOSEException {
		Instant now = Instant.now();
		var claims = new JWTClaimsSet.Builder()
			.issuer(issuer())
			.subject(UUID.randomUUID().toString())
			.audience("authenticated")
			.issueTime(Date.from(now))
			.expirationTime(Date.from(now.plusSeconds(300)))
			.claim("email", "same-email@example.test")
			.claim("role", "authenticated")
			.claim("is_anonymous", false)
			.claim("session_id", UUID.randomUUID().toString());
		customize.accept(claims);
		var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).build(), claims.build());
		jwt.sign(new ECDSASigner(key));
		return jwt.serialize();
	}

	@Override
	public void close() {
		server.stop(0);
	}

}
