package com.keplura.server.terminal;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

/**
 * TU-07e2: "Terminal-Speicher der Org freigeben" (org owner only, audited). Creates durable deletion jobs for every
 * environment of the org; volumes are never evicted automatically. The button follows in TU-07e3.
 */
@RestController
public class TerminalStorageController {
    private final JdbcTemplate jdbc;
    private final TerminalEnvironments environments;
    private final TerminalMaintenance maintenance;

    public TerminalStorageController(JdbcTemplate jdbc, TerminalEnvironments environments, TerminalMaintenance maintenance) {
        this.jdbc = jdbc;
        this.environments = environments;
        this.maintenance = maintenance;
    }

    @PostMapping("/api/v1/orgs/{orgId}/tools/terminal/release")
    @Transactional
    public Map<String, Integer> release(@PathVariable long orgId, HttpServletRequest request) {
        var session = request.getSession(false);
        var principal = session == null ? null : session.getAttribute(AuthService.SESSION_PRINCIPAL_ATTR);
        if (!(principal instanceof AuthPrincipal p)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Integer owner = jdbc.queryForObject("select count(*) from membership where org_id=? and user_id=? and role='OWNER'",
                Integer.class, orgId, p.userId());
        if (owner == null || owner != 1) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        Instant now = Instant.now();
        Integer count = jdbc.queryForObject("select count(*) from terminal_environment where org_id=? and state=?",
                Integer.class, orgId, TerminalEnvironments.ACTIVE);
        environments.deleteForOrg(orgId, now);
        jdbc.update("insert into tool_admin_event(org_id,user_id,server_id,action,enabled,created_at) values(?,?,?,?,?,?)",
                orgId, p.userId(), null, "terminal_release", false, Timestamp.from(now));
        maintenance.kickAfterCommit();
        return Map.of("scheduled", count == null ? 0 : count);
    }
}
