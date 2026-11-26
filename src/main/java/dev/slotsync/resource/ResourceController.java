package dev.slotsync.resource;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.jdbc.core.JdbcTemplate;
import dev.slotsync.Browse;
import java.util.ArrayList;
import java.util.UUID;

@RestController
public class ResourceController {
    private final JdbcTemplate jdbc;

    public ResourceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/resources")
    public ResponseEntity<List<Resource.ResourceView>> list(@RequestParam(defaultValue="100") int limit,
            @RequestParam(required=false) String after, @RequestParam(required=false) String type,
            @RequestParam(required=false) String q) {
        Browse.limit(limit);
        String search = Browse.text(q), kind = Browse.text(type);
        if (!kind.isEmpty() && !List.of("ROOM", "EQUIPMENT").contains(kind)) throw Browse.invalid();
        String scope = "resources\n" + limit + "\n" + kind + "\n" + search;
        String position = Browse.position(after, scope);
        var args = new ArrayList<Object>();
        String sql = "SELECT * FROM resources WHERE active=true";
        if (!kind.isEmpty()) { sql += " AND type_code=?"; args.add(kind); }
        if (!search.isEmpty()) { sql += " AND position(lower(?) in lower(code || ' ' || display_name || ' ' || location))>0"; args.add(search); }
        if (position != null) {
            try {
                String[] parts = position.split("\n", -1);
                if (parts.length != 2 || !parts[0].matches("[A-Z0-9][A-Z0-9_-]{0,63}")) throw Browse.invalid();
                sql += " AND (code,id)>(?,?)"; args.add(parts[0]); args.add(UUID.fromString(parts[1]));
            } catch (IllegalArgumentException e) { throw Browse.invalid(); }
        }
        sql += " ORDER BY code,id LIMIT ?"; args.add(limit+1);
        var rows = jdbc.query(sql, (rs,row) -> new Resource.ResourceView(rs.getObject("id", UUID.class), rs.getString("code"),
                rs.getString("display_name"), rs.getString("type_code"), rs.getString("location"), rs.getInt("capacity")), args.toArray());
        return Browse.response(rows, limit, scope, item -> item.code()+"\n"+item.id());
    }
}
