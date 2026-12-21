package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.setting.SystemSettingDO;
import com.aliyun.autowonder.setting.SystemSettingDao;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.function.Supplier;

/** Platform-internal, encrypted singleton; never part of workspace settings. */
@Component
public final class ManagedExecutionSigningKey {
    private static final long TENANT = 0L;
    private static final String GROUP = "RUNTIME_CONTROL";
    private static final String NAME = "execution-signing-v1";
    private static final String PREFIX = "enc:v1:";
    private final SystemSettingDao settings;
    private final SecretCrypto secretCrypto;
    private final ManagedCompatibilityGate gate;
    private final TransactionTemplate tx;

    public ManagedExecutionSigningKey(SystemSettingDao settings, SecretCrypto secretCrypto,
            ManagedCompatibilityGate gate, PlatformTransactionManager manager) {
        this.settings = settings;
        this.secretCrypto = secretCrypto;
        this.gate = gate;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public byte[] load() {
        gate.requireMode("managed");
        try {
            SystemSettingDO row = transaction(() -> settings.findByUk(TENANT, GROUP, NAME));
            if (row == null) {
                byte[] generated = new byte[32];
                new SecureRandom().nextBytes(generated);
                // SecretCrypto calls stay outside the short settings transactions/row locks.
                String encrypted = secretCrypto.encrypt(Base64.getEncoder().encodeToString(generated));
                requireEncrypted(encrypted);
                var candidate = new SystemSettingDO();
                candidate.setTenantId(TENANT);
                candidate.setSettingGroup(GROUP);
                candidate.setSettingKey(NAME);
                candidate.setIsSecret(1);
                candidate.setValueJson(null);
                candidate.setCredentialRef(encrypted);
                candidate.setCreatorId(0L);
                candidate.setModifierId(0L);
                row = transaction(() -> {
                    settings.insertIfAbsent(candidate);
                    return settings.findByUk(TENANT, GROUP, NAME);
                });
            }
            if (row == null || !Long.valueOf(TENANT).equals(row.getTenantId())
                    || !GROUP.equals(row.getSettingGroup()) || !NAME.equals(row.getSettingKey())
                    || !Integer.valueOf(0).equals(row.getIsDeleted())
                    || !Integer.valueOf(1).equals(row.getIsSecret()) || row.getValueJson() != null)
                throw unavailable();
            requireEncrypted(row.getCredentialRef());
            String encoded = secretCrypto.decrypt(row.getCredentialRef());
            if (encoded == null) throw unavailable();
            byte[] decoded = Base64.getDecoder().decode(encoded);
            if (decoded.length != 32 || !Base64.getEncoder().encodeToString(decoded).equals(encoded))
                throw unavailable();
            return decoded;
        } catch (RuntimeException failure) {
            // Upstream errors may contain credentials; do not retain their message/cause.
            throw unavailable();
        }
    }

    private <T> T transaction(Supplier<T> work) {
        return tx.execute(status -> {
            var context = AutoWonderContext.get();
            Long workspace = context.getCurrentWorkspaceId();
            context.setCurrentWorkspaceId(TENANT);
            try {
                return work.get();
            } finally {
                context.setCurrentWorkspaceId(workspace);
            }
        });
    }

    private static void requireEncrypted(String ref) {
        if (ref == null || !ref.startsWith(PREFIX) || ref.substring(PREFIX.length()).isBlank())
            throw unavailable();
    }

    private static ManagedCompatibilityGate.Unavailable unavailable() {
        return new ManagedCompatibilityGate.Unavailable("execution signing key unavailable");
    }
}
