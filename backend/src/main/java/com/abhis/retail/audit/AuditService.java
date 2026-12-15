package com.abhis.retail.audit;

import com.abhis.retail.common.CorrelationIdFilter;
import com.abhis.retail.core.util.Json;
import com.abhis.retail.identity.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Map;
import java.util.UUID;

/** Append-only audit rows. Call INSIDE the transaction that makes the change. Never put secrets in {@code detail}. */
@Service
public class AuditService {
    private final JdbcClient jdbc;
    public AuditService(JdbcClient jdbc) { this.jdbc = jdbc; }

    public void record(String action, String entityType, String entityId, UUID locationId, Map<String, ?> detail) {
        UUID actorId = null; String actorName = null;
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof UserPrincipal p) { actorId = p.id(); actorName = p.getUsername(); }
        recordAs(actorId, actorName, action, entityType, entityId, locationId, detail);
    }

    public void recordAs(UUID actorId, String actorName, String action, String entityType, String entityId, UUID locationId, Map<String, ?> detail) {
        String ip = null;
        RequestAttributes ra = RequestContextHolder.getRequestAttributes();
        if (ra instanceof ServletRequestAttributes sra) {
            HttpServletRequest req = sra.getRequest();
            ip = req.getRemoteAddr(); // X-Forwarded-For is NOT trusted unless a reverse proxy is configured explicitly
        }
        jdbc.sql("""
                INSERT INTO audit_log(actor_user_id, actor_username, action, entity_type, entity_id, location_id, detail, correlation_id, client_ip)
                VALUES (:aid, :an, :act, :et, :eid, :loc, CAST(:detail AS jsonb), :cid, CAST(:ip AS inet))""")
                .param("aid", actorId).param("an", actorName).param("act", action).param("et", entityType)
                .param("eid", entityId).param("loc", locationId).param("detail", Json.write(detail == null ? Map.of() : detail))
                .param("cid", MDC.get(CorrelationIdFilter.MDC_KEY)).param("ip", ip)
                .update();
    }
}
