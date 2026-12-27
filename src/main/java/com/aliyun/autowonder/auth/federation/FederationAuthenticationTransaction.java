package com.aliyun.autowonder.auth.federation;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** Final local authentication writes serialize with changes to the trusted configuration. */
@Service
public class FederationAuthenticationTransaction {
    private final TransactionTemplate transaction;
    private final PlatformAuthConfigService configuration;

    public FederationAuthenticationTransaction(
            PlatformTransactionManager manager, PlatformAuthConfigService configuration) {
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.configuration = configuration;
    }

    public <T> T execute(Supplier<T> action) {
        return transaction.execute(
                status -> {
                    // Must precede connection reads and directory source/user locks, matching
                    // writers.
                    configuration.lockLoginConfiguration();
                    return action.get();
                });
    }
}
