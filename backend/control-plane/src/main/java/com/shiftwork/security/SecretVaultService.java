package com.shiftwork.security;

import com.shiftwork.domain.ConnectionScope;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

@Service
public final class SecretVaultService {

	private final SecureRandom random = new SecureRandom();
	private final SecretKey key;

	public SecretVaultService(@Value("${shiftwork.vault-master-key-base64:}") String encoded, Environment env) {
		if (encoded.isBlank() && !env.acceptsProfiles(Profiles.of("prod", "production"))) {
			key = null;
			return;
		}
		byte[] bytes = Base64.getDecoder().decode(encoded);
		try {
			if (bytes.length != 32) {
				throw new IllegalArgumentException("SHIFTWORK_VAULT_KEY must encode a 32-byte key");
			}
			key = new SecretKeySpec(bytes, "AES");
		} finally {
			Arrays.fill(bytes, (byte) 0);
		}
	}

	public boolean configured() { return key != null; }

	public record SealedSecret(byte[] ciphertext, byte[] iv) {}

	public SealedSecret encrypt(UUID connectionId, ConnectionScope scope, UUID principalId, String secret) {
		byte[] iv = new byte[12];
		random.nextBytes(iv);
		byte[] plaintext = secret.getBytes(StandardCharsets.UTF_8);
		try {
			return new SealedSecret(crypt(Cipher.ENCRYPT_MODE, connectionId, scope, principalId, iv, plaintext), iv);
		} finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	public String decrypt(UUID connectionId, ConnectionScope scope, UUID principalId, SealedSecret sealed) {
		byte[] plaintext = crypt(Cipher.DECRYPT_MODE, connectionId, scope, principalId, sealed.iv(), sealed.ciphertext());
		try {
			return new String(plaintext, StandardCharsets.UTF_8);
		} finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	private byte[] crypt(int mode, UUID id, ConnectionScope scope, UUID principalId, byte[] iv, byte[] input) {
		if (key == null) {
			throw new IllegalStateException("Server secret storage requires SHIFTWORK_VAULT_KEY");
		}
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, key, new GCMParameterSpec(128, iv));
			String context = Objects.requireNonNull(id) + ":" + Objects.requireNonNull(scope) + ":"
				+ Objects.requireNonNull(principalId);
			cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
			return cipher.doFinal(input);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Cannot authenticate or protect connection credentials", ex);
		}
	}
}
