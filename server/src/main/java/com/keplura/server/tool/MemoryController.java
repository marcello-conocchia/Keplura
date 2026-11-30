package com.keplura.server.tool;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/** TU-07b: a person reads and deletes their own memory entries in one organization. Nobody else, not even owners. */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/memories")
public class MemoryController {
    public record Entry(long id, String content, Instant updatedAt) { }

    private final JdbcTemplate jdbc;

    public MemoryController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private long member(long orgId, HttpServletRequest request) {
        var session = request.getSession(false);
        var principal = session == null ? null : session.getAttribute(AuthService.SESSION_PRINCIPAL_ATTR);
        if (!(principal instanceof AuthPrincipal p)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Integer count = jdbc.queryForObject("select count(*) from membership where org_id=? and user_id=?", Integer.class, orgId, p.userId());
        if (count == null || count != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return p.userId();
    }

    @GetMapping
    public List<Entry> list(@PathVariable("orgId") long orgId, HttpServletRequest request) {
        long user = member(orgId, request);
        return jdbc.query("select id,content,updated_at from user_memory where org_id=? and user_id=? order by id",
                (rs, n) -> new Entry(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()), orgId, user);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("orgId") long orgId, @PathVariable("id") long id, HttpServletRequest request) {
        long user = member(orgId, request);
        if (jdbc.update("delete from user_memory where id=? and org_id=? and user_id=?", id, orgId, user) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.noContent().build();
    }
}
