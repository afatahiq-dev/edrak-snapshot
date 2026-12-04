package com.isc.edrak.ecosystem;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Keeps a foreign MCP's bearer readable only to this process: AES-256-GCM
 * under a key that lives in the environment (`EDRAK_MCP_SECRETS_KEY`,
 * base64 of 32 bytes), never in the database, never in the tree. Without
 * the key no credential can be kept, and the console says so.
 */
@Component
public class McpCredentialVault {

    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    public McpCredentialVault(@Value("${edrak.console.mcps.secrets-key:}") String base64Key) {
        this.key = base64Key == null || base64Key.isBlank() ? null : Base64.getDecoder().decode(base64Key.strip());
        if (key != null && key.length != 32) {
            throw new IllegalStateException("edrak.console.mcps.secrets-key must be base64 of exactly 32 bytes");
        }
    }

    public boolean available() {
        return key != null;
    }

    public byte[] seal(String bearer) {
        require();
        try {
            var iv = new byte[12];
            random.nextBytes(iv);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            var sealed = cipher.doFinal(bearer.getBytes(StandardCharsets.UTF_8));
            var out = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(sealed, 0, out, iv.length, sealed.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not seal the credential", e);
        }
    }

    public String open(byte[] blob) {
        require();
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, blob, 0, 12));
            return new String(cipher.doFinal(blob, 12, blob.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The kept credential cannot be opened with this key — was EDRAK_MCP_SECRETS_KEY changed?", e);
        }
    }

    private void require() {
        if (key == null) {
            throw new IllegalStateException("No key to keep credentials under: set EDRAK_MCP_SECRETS_KEY (base64 of 32 bytes) in the service's environment.");
        }
    }
}
