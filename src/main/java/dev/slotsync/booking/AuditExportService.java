package dev.slotsync.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import dev.slotsync.Browse;

@Service
public class AuditExportService {
    private final JdbcTemplate jdbc;
    private final AdminService admin;
    private final ObjectMapper json;
    public AuditExportService(JdbcTemplate jdbc,AdminService admin,ObjectMapper json) {
        this.jdbc=jdbc;this.admin=admin;this.json=json;
    }
    @Transactional
    public Export export(UUID actor,int limit,String entityId) {
        admin.actor(actor,"ADMIN");
        if(limit<1 || limit>1000) throw Browse.invalid();
        String entity=Browse.text(entityId);
        var rows=jdbc.query("""
            SELECT a.*,u.username FROM (
              SELECT id,actor_id,'BOOKING' category,action,booking_id::text entity_id,
                json_build_object('from',previous_status,'to',new_status)::text details,created_at
                FROM audit_events
              UNION ALL SELECT id,actor_id,'ADMIN',action,entity_id,details_json,created_at
                FROM admin_audit_events
            ) a JOIN users u ON u.id=a.actor_id
            WHERE (?='' OR a.entity_id=?)
            ORDER BY a.created_at DESC,a.id,a.category LIMIT ?
            """,(rs,row)-> {
                JsonNode details;
                try {details=json.readTree(rs.getString("details"));}
                catch(com.fasterxml.jackson.core.JsonProcessingException failure) {throw new IllegalStateException(failure);}
                return new Entry(rs.getObject("id",UUID.class),rs.getString("category"),
                    rs.getString("username"),rs.getString("action"),rs.getString("entity_id"),
                    details,rs.getObject("created_at",OffsetDateTime.class).toInstant().toString());
            },entity,entity,limit+1);
        boolean truncated=rows.size()>limit;
        List<Entry> events=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Export(1,Instant.now().toString(),limit,events.size(),truncated,entity,events);
    }
    public record Entry(UUID id,String category,String actor,String action,String entityId,
                        JsonNode details,String createdAt) {}
    public record Export(int schemaVersion,String generatedAt,int limit,int returned,
                         boolean truncated,String entityId,List<Entry> events) {}
}
