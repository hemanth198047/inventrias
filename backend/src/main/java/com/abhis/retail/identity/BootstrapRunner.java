package com.abhis.retail.identity;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.core.security.PasswordPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * First-start setup. There are NO default credentials anywhere. If there are no users, the owner is created from
 * BOOTSTRAP_OWNER_PASSWORD (read once, hashed, forced to change at first sign-in). If empty, the app starts with no user and logs how to create one.
 */
@Component
public class BootstrapRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BootstrapRunner.class);
    private final UserRepository users; private final JdbcClient jdbc; private final PasswordEncoder encoder; private final AuditService audit;
    private final String entityName, ownerUsername, ownerPassword; private final boolean ownerMustChange;

    public BootstrapRunner(UserRepository users, JdbcClient jdbc, PasswordEncoder encoder, AuditService audit,
                           @Value("${retail.bootstrap.entity-name}") String entityName,
                           @Value("${retail.bootstrap.owner-username}") String ownerUsername,
                           @Value("${retail.bootstrap.owner-password:}") String ownerPassword,
                           @Value("${retail.bootstrap.owner-must-change:true}") boolean ownerMustChange) {
        this.users = users; this.jdbc = jdbc; this.encoder = encoder; this.audit = audit;
        this.entityName = entityName; this.ownerUsername = ownerUsername; this.ownerPassword = ownerPassword; this.ownerMustChange = ownerMustChange;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        boolean anyEntity = jdbc.sql("SELECT EXISTS (SELECT 1 FROM org_entity)").query(Boolean.class).single();
        if (!anyEntity) {
            jdbc.sql("INSERT INTO org_entity(name) VALUES (:n)").param("n", entityName).update();
            log.info("Created business record '{}'. Complete GSTIN/PAN/address under Settings.", entityName);
        }
        jdbc.sql("SELECT seed_chart_of_accounts(id) FROM org_entity").query().listOfRows();
        if (users.anyUsers()) return;
        if (ownerPassword == null || ownerPassword.isBlank()) {
            log.warn("No users exist and BOOTSTRAP_OWNER_PASSWORD is not set. Set it and restart to create the owner account.");
            return;
        }
        var problems = PasswordPolicy.problems(ownerPassword, ownerUsername);
        if (!problems.isEmpty()) { log.error("BOOTSTRAP_OWNER_PASSWORD rejected: {} Owner NOT created.", String.join(" ", problems)); return; }
        UUID id = users.create(ownerUsername, "Owner", encoder.encode(ownerPassword), ownerMustChange);
        users.assignRole(id, "OWNER", null, null);
        audit.recordAs(null, "system", "BOOTSTRAP_OWNER_CREATED", "user", id.toString(), null, Map.of("username", ownerUsername));
        log.info("Owner account '{}' created. A password change is required at first sign-in.", ownerUsername);
    }
}
