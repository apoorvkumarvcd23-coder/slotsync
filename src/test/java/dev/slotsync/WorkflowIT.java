package dev.slotsync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
class WorkflowIT {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    static final String ROOM="10000000-0000-0000-0000-000000000001";
    static final String HEADER="code,name,type,location,capacity\n";
    static final String HASH=new BCryptPasswordEncoder(4).encode("synthetic-workflow-password");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {FoundationIT.database(r);}
    static UUID id(String name) {return UUID.nameUUIDFromBytes(("workflow-"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    @BeforeEach void fixtures() {
        TestData.reset(jdbc);
        for(String name:List.of("alice","bob","approver","approver2","admin","admin2")) {
            String role=name.startsWith("admin")?"ADMIN":name.startsWith("approver")?"APPROVER":"REQUESTER";
            jdbc.update("INSERT INTO users(id,username,password_hash,role) VALUES (?,?,?,?)",id(name),name,HASH,role);
        }
    }

    @Test void policyIsProspectiveAndSnapshotsAreRetained() throws Exception {
        Session admin=login("admin"),alice=login("alice");
        JsonNode old=body(create(alice,1,60));
        long original=jdbc.queryForObject("SELECT policy_version_id FROM bookings WHERE id=?::uuid",Long.class,old.get("id").asText());
        long version=body(policy(admin,1,30,false)).get("version").asLong();
        assertThat(version).isGreaterThan(original);
        MvcResult tooLong=create(alice,2,31);
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(tooLong).get("code").asText()).isEqualTo("DURATION_EXCEEDED");
        JsonNode fresh=body(create(alice,3,30));
        assertThat(fresh.get("status").asText()).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT policy_version_id FROM bookings WHERE id=?::uuid",Long.class,old.get("id").asText())).isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT policy_version_id FROM bookings WHERE id=?::uuid",Long.class,fresh.get("id").asText())).isEqualTo(version);
        assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id=?::uuid",String.class,old.get("id").asText())).isEqualTo("PENDING");
        mvc.perform(get("/api/policy")).andExpect(status().isOk()).andExpect(jsonPath("$.maxDurationMinutes").value(30));
        mvc.perform(auth(get("/api/admin/audit"),admin)).andExpect(jsonPath("$[?(@.action=='POLICY_CHANGED')]").isNotEmpty());
    }

    @Test void typedPolicyBoundsStaleEditsAndUnchangedSavesAreSafe() throws Exception {
        Session admin=login("admin");
        for(String value:List.of("null","0","1441","1.5","\"30\"","true")) {
            assertThat(post(admin,"/api/admin/policy","{\"expectedVersion\":1,\"maxDurationMinutes\":"+value+",\"approvalRequired\":true}").getResponse().getStatus()).isEqualTo(400);
        }
        assertThat(post(admin,"/api/admin/policy","{\"expectedVersion\":1,\"maxDurationMinutes\":30,\"approvalRequired\":\"false\"}").getResponse().getStatus()).isEqualTo(400);
        assertThat(policy(admin,1,1440,true).getResponse().getStatus()).isEqualTo(200);
        assertThat(count("policy_versions")).isEqualTo(1);
        assertThat(count("admin_audit_events")).isZero();
        policy(admin,1,120,true);
        assertThat(policy(admin,1,60,false).getResponse().getStatus()).isEqualTo(409);
        assertThat(count("policy_versions")).isEqualTo(2);
        assertThat(count("admin_audit_events")).isEqualTo(1);
    }

    @Test void concurrentPolicyEditorsCannotLoseAnUpdate() throws Exception {
        Session a=login("admin"),b=login("admin2");
        try(var pool=Executors.newFixedThreadPool(2)) {
            var x=pool.submit(()->policy(a,1,30,true).getResponse().getStatus());
            var y=pool.submit(()->policy(b,1,60,false).getResponse().getStatus());
            assertThat(List.of(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(count("policy_versions")).isEqualTo(2);
    }

    @Test void approvalRejectAndRepeatHaveAtomicAuditAndSlotSemantics() throws Exception {
        Session alice=login("alice"),approver=login("approver");
        String id=body(create(alice,1,60)).get("id").asText();
        mvc.perform(auth(get("/api/approvals"),approver)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].owner").value("alice")).andExpect(jsonPath("$[0].policyVersion").value(1));
        for(int i=0;i<2;i++) assertThat(decide(approver,id,"REJECTED").getResponse().getStatus()).isEqualTo(200);
        assertThat(decide(approver,id,"APPROVED").getResponse().getStatus()).isEqualTo(409);
        assertThat(count("audit_events")).isEqualTo(2);
        assertThat(create(login("bob"),1,60).getResponse().getStatus()).isEqualTo(201);
        String approved=body(create(alice,2,60)).get("id").asText();
        decide(approver,approved,"APPROVED");
        assertThat(post(alice,"/api/bookings/"+approved+"/cancel",null).getResponse().getStatus()).isEqualTo(200);
        assertThat(decide(approver,approved,"APPROVED").getResponse().getStatus()).isEqualTo(409);
    }

    @Test void competingDecisionsCommitOnlyOneTransition() throws Exception {
        String id=body(create(login("alice"),1,60)).get("id").asText();
        Session a=login("approver"),b=login("approver2");
        try(var pool=Executors.newFixedThreadPool(2)) {
            var x=pool.submit(()->decide(a,id,"APPROVED").getResponse().getStatus());
            var y=pool.submit(()->decide(b,id,"REJECTED").getResponse().getStatus());
            assertThat(List.of(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(count("audit_events")).isEqualTo(2);
    }

    @Test void ownerWhoChangesRoleStillCannotSelfApprove() throws Exception {
        String id=body(create(login("alice"),1,60)).get("id").asText();
        jdbc.update("UPDATE users SET role='APPROVER' WHERE username='alice'");
        assertThat(decide(login("alice"),id,"APPROVED").getResponse().getStatus()).isEqualTo(403);
        assertThat(count("audit_events")).isEqualTo(1);
    }

    @Test void approvalAuditFailureRollsBackStatus() throws Exception {
        String id=body(create(login("alice"),1,60)).get("id").asText();
        Session approver=login("approver");
        failAudit("audit_events");
        try {
            assertThat(decide(approver,id,"APPROVED").getResponse().getStatus()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id=?::uuid",String.class,id)).isEqualTo("PENDING");
            assertThat(count("audit_events")).isEqualTo(1);
        } finally {restoreAudit("audit_events");}
        assertThat(decide(approver,id,"APPROVED").getResponse().getStatus()).isEqualTo(200);
    }

    @Test void quotedCsvPreviewAtomicApplyAndReplayReconcile() throws Exception {
        Session admin=login("admin");
        String csv="\uFEFFcode,name,type,location,capacity\r\nROOM-CEDAR,\"Cedar, studio\",ROOM,\"East \"\"demo\"\" wing\",12\r\nKIT-CAMERA,Camera,EQUIPMENT,Desk,1\r\n";
        JsonNode preview=body(preview(admin,csv));
        assertThat(preview.get("valid").asBoolean()).isTrue();
        assertThat(preview.at("/preview/inputRows").asInt()).isEqualTo(2);
        assertThat(preview.at("/preview/rows/0/name").asText()).isEqualTo("Cedar, studio");
        assertThat(count("resources")).isEqualTo(3);
        assertThat(body(preview(admin,csv)).get("id")).isEqualTo(preview.get("id"));
        String path="/api/admin/imports/"+preview.get("id").asText()+"/apply";
        JsonNode applied=body(post(admin,path,null));
        assertThat(applied.get("inserted").asInt()).isEqualTo(2);
        assertThat(applied.get("replayed").asBoolean()).isFalse();
        assertThat(body(post(admin,path,null)).get("replayed").asBoolean()).isTrue();
        assertThat(count("resources")).isEqualTo(5);
        assertThat(count("admin_audit_events")).isEqualTo(1);
        mvc.perform(auth(get("/api/admin/imports"),admin)).andExpect(jsonPath("$[0].applied").value(true));
    }

    @Test void invalidRowsCannotPartiallyApplyAndCountsAreVisible() throws Exception {
        Session admin=login("admin");
        String csv=HEADER+"ROOM-NEW,New,ROOM,Campus,8\nROOM-NEW,Duplicate,ROOM,Campus,2\nKIT-PROJECTOR,Existing,EQUIPMENT,Desk,1\nBAD,Bad,UNKNOWN,Desk,2\nZERO,Zero,ROOM,Campus,0\n";
        JsonNode p=body(preview(admin,csv));
        assertThat(p.get("valid").asBoolean()).isFalse();
        assertThat(p.at("/preview/inputRows").asInt()).isEqualTo(5);
        assertThat(p.at("/preview/acceptedRows").asInt()).isEqualTo(1);
        assertThat(p.at("/preview/rejectedRows").asInt()).isEqualTo(4);
        assertThat(post(admin,"/api/admin/imports/"+p.get("id").asText()+"/apply",null).getResponse().getStatus()).isEqualTo(400);
        assertThat(count("resources")).isEqualTo(3);
        assertThat(count("admin_audit_events")).isZero();
    }

    @Test void headerLimitsAndMalformedCsvHaveBoundedErrors() throws Exception {
        Session admin=login("admin");
        for(String csv:List.of("wrong,header\nA,B", "\"bad\nX,Y",HEADER+"A,Name,ROOM,Place,1\n".repeat(101), HEADER+"X".repeat(65536))) {
            assertThat(preview(admin,csv).getResponse().getStatus()).isEqualTo(400);
        }
        for(String row:List.of("../ESCAPE,Name,ROOM,Place,1","X,\"unclosed,ROOM,Place,1","X,Name,ROOM,Place,1,extra","X,Na\tme,ROOM,Place,1","X,Name,ROOM,Place,9999999999999999")) {
            JsonNode p=body(preview(admin,HEADER+row));
            assertThat(p.get("valid").asBoolean()).isFalse();
            assertThat(p.at("/preview/errors/0/row").asInt()).isEqualTo(2);
        }
        assertThat(count("resources")).isEqualTo(3);
    }

    @Test void concurrentImportsWithSameCodeHaveNoPartialWrites() throws Exception {
        Session a=login("admin"),b=login("admin2");
        String x=body(preview(a,HEADER+"ROOM-UNIQUE,Unique,ROOM,Campus,2\nROOM-SHARED,Shared,ROOM,Campus,2")).get("id").asText();
        String y=body(preview(b,HEADER+"ROOM-SHARED,Shared,ROOM,Campus,2")).get("id").asText();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(()->post(a,"/api/admin/imports/"+x+"/apply",null).getResponse().getStatus());
            var two=pool.submit(()->post(b,"/api/admin/imports/"+y+"/apply",null).getResponse().getStatus());
            assertThat(List.of(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        int inserted=jdbc.queryForObject("SELECT sum(applied_count) FROM import_batches",Integer.class);
        assertThat(count("resources")).isEqualTo(3+inserted);
        assertThat(count("admin_audit_events")).isEqualTo(1);
    }

    @Test void importAndPolicyAuditFailuresRollBackAndRetrySafely() throws Exception {
        Session admin=login("admin");
        String id=body(preview(admin,HEADER+"ROOM-ROLLBACK,Rollback,ROOM,Campus,3")).get("id").asText();
        failAudit("admin_audit_events");
        try {
            assertThat(post(admin,"/api/admin/imports/"+id+"/apply",null).getResponse().getStatus()).isEqualTo(503);
            assertThat(count("resources")).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT applied_at IS NULL FROM import_batches WHERE id=?::uuid",Boolean.class,id)).isTrue();
            assertThat(policy(admin,1,60,false).getResponse().getStatus()).isEqualTo(503);
            assertThat(count("policy_versions")).isEqualTo(1);
        } finally {restoreAudit("admin_audit_events");}
        assertThat(post(admin,"/api/admin/imports/"+id+"/apply",null).getResponse().getStatus()).isEqualTo(200);
        assertThat(count("resources")).isEqualTo(4);
    }

    @Test void privilegedRoutesEnforceCsrfRoleLiveAccountAndBatchOwnership() throws Exception {
        Session admin=login("admin"),other=login("admin2"),requester=login("alice"),approver=login("approver");
        mvc.perform(get("/api/admin/policy")).andExpect(status().isUnauthorized());
        for(Session wrong:List.of(requester,approver)) {
            mvc.perform(auth(get("/api/admin/policy"),wrong)).andExpect(status().isForbidden());
            assertThat(preview(wrong,HEADER+"X,Name,ROOM,Campus,1").getResponse().getStatus()).isEqualTo(403);
        }
        mvc.perform(auth(get("/api/approvals"),requester)).andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/approvals"),admin)).andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/policy").session(admin.session).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        String id=body(preview(admin,HEADER+"X,Name,ROOM,Campus,1")).get("id").asText();
        assertThat(post(other,"/api/admin/imports/"+id+"/apply",null).getResponse().getStatus()).isEqualTo(404);
        mvc.perform(auth(get("/api/admin/imports"),other)).andExpect(jsonPath("$.length()").value(0));
        jdbc.update("UPDATE users SET enabled=false WHERE username='admin'");
        assertThat(post(admin,"/api/admin/imports/"+id+"/apply",null).getResponse().getStatus()).isEqualTo(401);
        jdbc.update("UPDATE users SET enabled=true,role='REQUESTER' WHERE username='admin'");
        mvc.perform(auth(get("/api/admin/audit"),admin)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET role='REQUESTER' WHERE username='approver'");
        mvc.perform(auth(get("/api/approvals"),approver)).andExpect(status().isForbidden());
    }


    @Test void weeklyPolicyBoundsAndTypesRejectWithoutPartialVersions() throws Exception {
        Session admin=login("admin");
        Map<String,Object> valid=Map.of("expectedVersion",1,"maxDurationMinutes",1440,"approvalRequired",true,
                "horizonDays",7,"openingDays",List.of(1,2,3,4,5),"opensAt","09:00","closesAt","17:00");
        var bad=new ArrayList<Map<String,Object>>();
        for(Object horizon:List.of(0,366,1.5,"7")) {var v=new HashMap<>(valid);v.put("horizonDays",horizon);bad.add(v);}
        for(Object days:List.of(List.of(),List.of(0),List.of(8),List.of(1,1),List.of("1"),List.of(1.5))) {
            var v=new HashMap<>(valid);v.put("openingDays",days);bad.add(v);
        }
        for(String[] times:List.of(new String[]{"24:00","24:00"},new String[]{"17:00","09:00"},
                new String[]{"09:00","09:00"},new String[]{"9:00","17:00"},new String[]{"09:00","24:01"},new String[]{"09:00","17:00:00"})) {
            var v=new HashMap<>(valid);v.put("opensAt",times[0]);v.put("closesAt",times[1]);bad.add(v);
        }
        for(var payload:bad) assertThat(post(admin,"/api/admin/policy",json.writeValueAsString(payload)).getResponse().getStatus()).isEqualTo(400);
        assertThat(count("policy_versions")).isEqualTo(1);
        assertThat(count("admin_audit_events")).isZero();
        assertThat(body(policy(admin,1,1440,true)).get("openingDays").size()).isEqualTo(7);
        assertThat(body(policy(admin,1,1440,true)).get("closesAt").asText()).isEqualTo("24:00");
    }

    @Test void horizonAndUtcWindowBoundariesAreEnforcedBeforeAnyWrites() throws Exception {
        Session admin=login("admin"),alice=login("alice");
        Instant day=Instant.now().plus(3,ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS);
        int weekday=day.atOffset(java.time.ZoneOffset.UTC).getDayOfWeek().getValue();
        long v=body(schedule(admin,1,1,List.of(weekday),"09:00","17:00")).get("version").asLong();
        MvcResult horizon=interval(alice,"horizon-boundary",day.plus(9,ChronoUnit.HOURS),day.plus(10,ChronoUnit.HOURS));
        assertThat(body(horizon).get("code").asText()).isEqualTo("HORIZON_EXCEEDED");
        schedule(admin,v,7,List.of(weekday),"09:00","17:00");
        for(Instant[] interval:List.of(
                new Instant[]{day.plus(539,ChronoUnit.MINUTES),day.plus(10,ChronoUnit.HOURS)},
                new Instant[]{day.plus(16,ChronoUnit.HOURS),day.plus(17,ChronoUnit.HOURS).plusNanos(1000)},
                new Instant[]{day.plus(1,ChronoUnit.DAYS).plus(10,ChronoUnit.HOURS),day.plus(1,ChronoUnit.DAYS).plus(11,ChronoUnit.HOURS)})) {
            MvcResult rejected=interval(alice,UUID.randomUUID().toString(),interval[0],interval[1]);
            assertThat(rejected.getResponse().getStatus()).isEqualTo(400);
            assertThat(body(rejected).get("code").asText()).isEqualTo("OUTSIDE_OPENING_HOURS");
        }
        assertThat(count("audit_events")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_requests",Integer.class)).isZero();
        assertThat(interval(alice,"opening-boundary",day.plus(9,ChronoUnit.HOURS),day.plus(10,ChronoUnit.HOURS)).getResponse().getStatus()).isEqualTo(201);
        assertThat(interval(alice,"closing-boundary",day.plus(16,ChronoUnit.HOURS),day.plus(17,ChronoUnit.HOURS)).getResponse().getStatus()).isEqualTo(201);
    }

    @Test void newScheduleKeepsHistoricalPolicyAndOriginalReplayAndLegacyEditsKeepSchedule() throws Exception {
        Session admin=login("admin"),alice=login("alice");
        Instant start=Instant.now().plus(3,ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS).plus(23,ChronoUnit.HOURS);
        Instant end=start.plus(2,ChronoUnit.HOURS);
        MvcResult original=interval(alice,"old-schedule-replay",start,end);
        assertThat(original.getResponse().getStatus()).isEqualTo(201);
        String id=body(original).get("id").asText();
        long v=body(schedule(admin,1,2,List.of(1,2,3,4,5),"09:00","17:00")).get("version").asLong();
        assertThat(interval(alice,"old-schedule-replay",start,end).getResponse().getContentAsString()).isEqualTo(original.getResponse().getContentAsString());
        assertThat(jdbc.queryForObject("SELECT policy_version_id FROM bookings WHERE id=?::uuid",Long.class,id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT horizon_days FROM policy_versions WHERE id=1",Integer.class)).isEqualTo(365);
        JsonNode legacy=body(policy(admin,v,60,false));
        assertThat(legacy.get("horizonDays").asInt()).isEqualTo(2);
        assertThat(legacy.get("openingDays").size()).isEqualTo(5);
        assertThat(legacy.get("opensAt").asText()).isEqualTo("09:00");
        assertThat(legacy.get("closesAt").asText()).isEqualTo("17:00");
        assertThat(body(interval(alice,"new-schedule-denied",start,start.plus(30,ChronoUnit.MINUTES))).get("code").asText()).isEqualTo("HORIZON_EXCEEDED");
        assertThat(count("audit_events")).isEqualTo(1);
        assertThat(count("admin_audit_events")).isEqualTo(2);
        long current=legacy.get("version").asLong();
        var unchanged=Map.of("expectedVersion",current,"maxDurationMinutes",60,"approvalRequired",false,
                "horizonDays",2,"openingDays",List.of(5,4,3,2,1),"opensAt","09:00","closesAt","17:00");
        assertThat(body(post(admin,"/api/admin/policy",json.writeValueAsString(unchanged))).get("version").asLong()).isEqualTo(current);
        assertThat(schedule(admin,v,7,List.of(1),"10:00","18:00").getResponse().getStatus()).isEqualTo(409);
    }

    @Test void exclusiveMidnightEndDoesNotRequireNextDayButCrossingDoes() throws Exception {
        Session admin=login("admin"),alice=login("alice");
        Instant day=Instant.now().plus(3,ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS);
        int weekday=day.atOffset(java.time.ZoneOffset.UTC).getDayOfWeek().getValue();
        schedule(admin,1,7,List.of(weekday),"00:00","24:00");
        assertThat(interval(alice,"midnight-exclusive",day.plus(23,ChronoUnit.HOURS),day.plus(1,ChronoUnit.DAYS)).getResponse().getStatus()).isEqualTo(201);
        MvcResult cross=interval(alice,"midnight-crossing",day.plus(22,ChronoUnit.HOURS),day.plus(1,ChronoUnit.DAYS).plus(1,ChronoUnit.HOURS));
        assertThat(cross.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(cross).get("code").asText()).isEqualTo("OUTSIDE_OPENING_HOURS");
    }

    private MvcResult schedule(Session s,long expected,int horizon,List<Integer> days,String opens,String closes) throws Exception {
        return post(s,"/api/admin/policy",json.writeValueAsString(Map.of("expectedVersion",expected,"maxDurationMinutes",1440,
                "approvalRequired",true,"horizonDays",horizon,"openingDays",days,"opensAt",opens,"closesAt",closes)));
    }
    private MvcResult interval(Session s,String key,Instant start,Instant end) throws Exception {
        return mvc.perform(auth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/bookings"),s)
                .header("Idempotency-Key",key).contentType("application/json")
                .content(json.writeValueAsString(Map.of("resourceId",ROOM,"startsAt",start.toString(),"endsAt",end.toString())))).andReturn();
    }

    private Session login(String username) throws Exception {
        MvcResult initial=mvc.perform(get("/api/session")).andReturn();
        JsonNode token=body(initial);
        MockHttpSession session=(MockHttpSession)initial.getRequest().getSession(false);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/login").session(session).header(token.get("csrfHeader").asText(),token.get("csrfToken").asText())
                .param("username",username).param("password","synthetic-workflow-password")).andExpect(status().isNoContent());
        JsonNode current=body(mvc.perform(get("/api/session").session(session)).andReturn());
        return new Session(session,current.get("csrfHeader").asText(),current.get("csrfToken").asText());
    }
    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request,Session s) {return request.session(s.session).header(s.header,s.token);}
    private MvcResult post(Session s,String path,String payload) throws Exception {
        var request=auth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path),s);
        if(payload!=null) request.contentType("application/json").content(payload);
        return mvc.perform(request).andReturn();
    }
    static final Map<String,String> MAPPING=Map.of("code","Identifier","name","Label","type","Kind","location","Place","capacity","Seats");
    static final String MAPPED_HEADER="Seats,Label,Identifier,Kind,Place,Ignored\n";
    private MvcResult mapped(Session s,String csv,Map<String,String> columns) throws Exception {
        return post(s,"/api/admin/imports/preview",json.writeValueAsString(Map.of("csv",csv,"columns",columns)));
    }
    @Test void mappedImportReconcilesQuotedValuesExtraColumnsApplyAndExactReplay() throws Exception {
        Session admin=login("admin");
        String csv=MAPPED_HEADER+"12,\"Mapped, room\",ROOM-MAPPED,ROOM,East,skip\n1,Camera,KIT-MAPPED,EQUIPMENT,Desk,skip";
        JsonNode p=body(mapped(admin,csv,MAPPING));
        assertThat(p.get("valid").asBoolean()).isTrue();
        assertThat(p.at("/preview/acceptedRows").asInt()).isEqualTo(2);
        assertThat(p.at("/preview/rows/0/name").asText()).isEqualTo("Mapped, room");
        assertThat(p.at("/preview/columns/capacity").asText()).isEqualTo("Seats");
        var reordered=new LinkedHashMap<String,String>();
        List.of("type","capacity","location","code","name").forEach(k->reordered.put(k,MAPPING.get(k)));
        assertThat(body(mapped(admin,csv,reordered)).get("id")).isEqualTo(p.get("id"));
        String path="/api/admin/imports/"+p.get("id").asText()+"/apply";
        JsonNode applied=body(post(admin,path,null)),replay=body(post(admin,path,null));
        assertThat(applied.get("inserted").asInt()).isEqualTo(2);
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("preview")).isEqualTo(p.get("preview"));
        assertThat(count("resources")).isEqualTo(5);
        assertThat(count("admin_audit_events")).isEqualTo(1);
    }
    @Test void mappingIsBoundToPreviewIdentityAndSavedApplyPayload() throws Exception {
        Session admin=login("admin");
        String csv=MAPPED_HEADER+"4,Original,ROOM-MAP-HASH,ROOM,Other value,skip";
        JsonNode first=body(mapped(admin,csv,MAPPING));
        var changed=new HashMap<>(MAPPING); changed.put("name","Place");changed.put("location","Label");
        JsonNode second=body(mapped(admin,csv,changed));
        assertThat(first.get("id")).isNotEqualTo(second.get("id"));
        assertThat(second.at("/preview/rows/0/name").asText()).isEqualTo("Other value");
        assertThat(post(admin,"/api/admin/imports/"+first.get("id").asText()+"/apply",null).getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT display_name FROM resources WHERE code='ROOM-MAP-HASH'",String.class)).isEqualTo("Original");
        assertThat(post(admin,"/api/admin/imports/"+second.get("id").asText()+"/apply",null).getResponse().getStatus()).isEqualTo(409);
        assertThat(count("resources")).isEqualTo(4);
    }
    @Test void mappedErrorsIdentifyPhysicalRowsAndSourceColumnsAndRejectAtomically() throws Exception {
        Session admin=login("admin");
        JsonNode p=body(mapped(admin,MAPPED_HEADER+"2,Good,ROOM-MAP-GOOD,ROOM,East,x\n0,Bad,ROOM-MAP-BAD,ROOM,East,x\n2,Dup,ROOM-MAP-GOOD,ROOM,East,x\n2,Kind,ROOM-MAP-KIND,WRONG,East,x",MAPPING));
        assertThat(p.at("/preview/inputRows").asInt()).isEqualTo(4);
        assertThat(p.at("/preview/acceptedRows").asInt()).isEqualTo(1);
        assertThat(p.at("/preview/rejectedRows").asInt()).isEqualTo(3);
        assertThat(p.at("/preview/errors/0/row").asInt()).isEqualTo(3);
        assertThat(p.at("/preview/errors/0/column").asText()).isEqualTo("Seats");
        assertThat(p.at("/preview/errors/1/column").asText()).isEqualTo("Identifier");
        assertThat(p.at("/preview/errors/2/column").asText()).isEqualTo("Kind");
        assertThat(post(admin,"/api/admin/imports/"+p.get("id").asText()+"/apply",null).getResponse().getStatus()).isEqualTo(400);
        assertThat(count("resources")).isEqualTo(3);
        assertThat(count("admin_audit_events")).isZero();
    }
    @Test void invalidMappingsAndAmbiguousHeadersCreateNoPreviews() throws Exception {
        Session admin=login("admin");
        var bad=new ArrayList<Map<String,String>>();
        var missing=new HashMap<>(MAPPING);missing.remove("name");bad.add(missing);
        var duplicate=new HashMap<>(MAPPING);duplicate.put("name","Identifier");bad.add(duplicate);
        var absent=new HashMap<>(MAPPING);absent.put("name","Absent");bad.add(absent);
        var unknown=new HashMap<>(MAPPING);unknown.put("unknown","Ignored");bad.add(unknown);
        var blank=new HashMap<>(MAPPING);blank.put("name","");bad.add(blank);
        var nullValue=new HashMap<>(MAPPING);nullValue.put("name",null);bad.add(nullValue);
        for(var mapping:bad) assertThat(mapped(admin,MAPPED_HEADER+"1,Room,CODE,ROOM,East,x",mapping).getResponse().getStatus()).isEqualTo(400);
        for(String header:List.of("Seats,Label,Identifier,Kind,Place,Label","Seats,Label,Identifier,Kind,Place,",
                MAPPED_HEADER.strip()+",x".repeat(15)))
            assertThat(mapped(admin,header+"\n1,Room,CODE,ROOM,East,x",MAPPING).getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM import_batches",Integer.class)).isZero();
    }
    @Test void legacyStoredPreviewStillReadsAppliesAndReplays() throws Exception {
        Session admin=login("admin");
        JsonNode p=body(preview(admin,HEADER+"ROOM-LEGACY,Legacy,ROOM,East,2"));
        var old=(com.fasterxml.jackson.databind.node.ObjectNode)p.get("preview");
        old.remove("columns");
        jdbc.update("UPDATE import_batches SET preview_json=? WHERE id=?::uuid",json.writeValueAsString(old),p.get("id").asText());
        String path="/api/admin/imports/"+p.get("id").asText()+"/apply";
        assertThat(post(admin,path,null).getResponse().getStatus()).isEqualTo(200);
        assertThat(body(post(admin,path,null)).get("replayed").asBoolean()).isTrue();
        assertThat(count("resources")).isEqualTo(4);
    }
    @Test void mappedImportAuditFailureRollsBackAndRetryPublishesOnce() throws Exception {
        Session admin=login("admin");
        JsonNode p=body(mapped(admin,MAPPED_HEADER+"2,Room,ROOM-MAP-ROLLBACK,ROOM,East,x",MAPPING));
        String path="/api/admin/imports/"+p.get("id").asText()+"/apply";
        failAudit("admin_audit_events");
        try {
            assertThat(post(admin,path,null).getResponse().getStatus()).isEqualTo(503);
            assertThat(count("resources")).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT applied_at IS NULL FROM import_batches WHERE id=?::uuid",Boolean.class,p.get("id").asText())).isTrue();
        } finally {restoreAudit("admin_audit_events");}
        assertThat(body(post(admin,path,null)).get("inserted").asInt()).isEqualTo(1);
        assertThat(body(post(admin,path,null)).get("replayed").asBoolean()).isTrue();
        assertThat(count("admin_audit_events")).isEqualTo(1);
    }

    @Test void auditExportContainsPolicyBeforeAfterAndOnlyChangedFieldsWithoutWriting() throws Exception {
        Session admin=login("admin");
        JsonNode before=body(mvc.perform(auth(get("/api/admin/policy"),admin)).andReturn());
        JsonNode saved=body(policy(admin,before.get("version").asLong(),180,true));
        MvcResult download=mvc.perform(auth(get("/api/admin/audit/export"),admin)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control","no-store"))
            .andExpect(header().string("Content-Disposition","attachment; filename=slotsync-audit.json")).andReturn();
        JsonNode report=body(download),details=report.get("events").get(0).get("details");
        assertThat(report.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(report.get("returned").asInt()).isEqualTo(1);
        assertThat(report.get("truncated").asBoolean()).isFalse();
        assertThat(details.get("before")).isEqualTo(before);
        assertThat(details.get("after")).isEqualTo(saved);
        assertThat(details.get("policy")).isEqualTo(saved);
        assertThat(details.get("previousVersion").asLong()).isEqualTo(before.get("version").asLong());
        assertThat(details.get("changes").size()).isEqualTo(1);
        assertThat(details.get("changes").get("maxDurationMinutes").get("to").asInt()).isEqualTo(180);
        policy(admin,saved.get("version").asLong(),180,true);
        assertThat(count("admin_audit_events")).isEqualTo(1);
    }
    @Test void auditExportIsBoundedFilteredStableAndExplicitlyTruncated() throws Exception {
        Session admin=login("admin");
        jdbc.update("INSERT INTO admin_audit_events(id,actor_id,action,entity_id,details_json,created_at) "
            +"SELECT md5('export-fixture-'||n)::uuid,?,'POLICY_CHANGED',(n%2)::text,'{}',TIMESTAMPTZ '2026-01-01 00:00:00+00' FROM generate_series(1,1002) n",id("admin"));
        JsonNode all=body(mvc.perform(auth(get("/api/admin/audit/export"),admin)).andReturn());
        assertThat(all.get("returned").asInt()).isEqualTo(1000);
        assertThat(all.get("truncated").asBoolean()).isTrue();
        String path="/api/admin/audit/export?entityId=1&limit=10";
        JsonNode filtered=body(mvc.perform(auth(get(path),admin)).andReturn());
        assertThat(filtered.get("returned").asInt()).isEqualTo(10);
        assertThat(filtered.get("truncated").asBoolean()).isTrue();
        for(JsonNode row:filtered.get("events")) assertThat(row.get("entityId").asText()).isEqualTo("1");
        assertThat(body(mvc.perform(auth(get(path),admin)).andReturn()).get("events")).isEqualTo(filtered.get("events"));
        assertThat(count("admin_audit_events")).isEqualTo(1002);
    }
    @Test void auditExportCombinesBookingTransitionsAndLegacyAdminDetails() throws Exception {
        Session admin=login("admin"),alice=login("alice");
        JsonNode booking=body(create(alice,2,30));
        String entity=booking.get("id").asText();
        jdbc.update("INSERT INTO admin_audit_events(id,actor_id,action,entity_id,details_json) VALUES (?,?, 'POLICY_CHANGED',?,'{\"previousVersion\":1,\"policy\":{\"version\":2}}')",UUID.randomUUID(),id("admin"),entity);
        JsonNode report=body(mvc.perform(auth(get("/api/admin/audit/export").param("entityId",entity),admin)).andReturn());
        assertThat(report.get("returned").asInt()).isEqualTo(2);
        Set<String> kinds=new HashSet<>();
        for(JsonNode event:report.get("events")) {
            kinds.add(event.get("category").asText());
            assertThat(event.get("details").isObject()).isTrue();
            assertThat(event.get("entityId").asText()).isEqualTo(entity);
        }
        assertThat(kinds).containsExactlyInAnyOrder("BOOKING","ADMIN");
    }
    @Test void auditExportRejectsWrongRolesAndRevokedAdminSessions() throws Exception {
        mvc.perform(get("/api/admin/audit/export")).andExpect(status().isUnauthorized());
        for(String name:List.of("alice","approver")) mvc.perform(auth(get("/api/admin/audit/export"),login(name))).andExpect(status().isForbidden());
        Session admin=login("admin");
        jdbc.update("UPDATE users SET role='REQUESTER' WHERE id=?",id("admin"));
        mvc.perform(auth(get("/api/admin/audit/export"),admin)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET role='ADMIN',enabled=false WHERE id=?",id("admin"));
        mvc.perform(auth(get("/api/admin/audit/export"),admin)).andExpect(status().isUnauthorized());
    }
    @Test void auditExportRejectsInvalidBoundsAndKeepsEmptyExportsExplicit() throws Exception {
        Session admin=login("admin");
        for(String value:List.of("0","1001","-1","1.5"))
            mvc.perform(auth(get("/api/admin/audit/export").param("limit",value),admin)).andExpect(status().isBadRequest());
        mvc.perform(auth(get("/api/admin/audit/export").param("entityId","x".repeat(101)),admin)).andExpect(status().isBadRequest());
        JsonNode empty=body(mvc.perform(auth(get("/api/admin/audit/export").param("entityId","missing"),admin)).andReturn());
        assertThat(empty.get("returned").asInt()).isZero();
        assertThat(empty.get("events").isEmpty()).isTrue();
        assertThat(empty.get("truncated").asBoolean()).isFalse();
    }

    private MvcResult policy(Session s,long expected,int duration,boolean approval) throws Exception {
        return post(s,"/api/admin/policy",json.writeValueAsString(Map.of("expectedVersion",expected,"maxDurationMinutes",duration,"approvalRequired",approval)));
    }
    private MvcResult preview(Session s,String csv) throws Exception {return post(s,"/api/admin/imports/preview",json.writeValueAsString(Map.of("csv",csv)));}
    private MvcResult decide(Session s,String id,String decision) throws Exception {return post(s,"/api/approvals/"+id+"/decision",json.writeValueAsString(Map.of("decision",decision)));}
    private MvcResult create(Session s,int day,int minutes) throws Exception {
        Instant start=Instant.now().truncatedTo(ChronoUnit.DAYS).plus(day+1,ChronoUnit.DAYS).plusSeconds(36000);
        return mvc.perform(auth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/bookings"),s).header("Idempotency-Key","workflow-"+UUID.randomUUID()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("resourceId",ROOM,"startsAt",start,"endsAt",start.plusSeconds(minutes*60L))))).andReturn();
    }
    private JsonNode body(MvcResult r) throws Exception {return json.readTree(r.getResponse().getContentAsString());}
    private int count(String table) {
        if(!List.of("resources","policy_versions","admin_audit_events","audit_events").contains(table)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class);
    }
    private void failAudit(String table) {
        jdbc.execute("CREATE FUNCTION workflow_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic audit failure'; END $$");
        jdbc.execute("CREATE TRIGGER workflow_fail BEFORE INSERT ON "+table+" FOR EACH ROW EXECUTE FUNCTION workflow_fail()");
    }
    private void restoreAudit(String table) {jdbc.execute("DROP TRIGGER workflow_fail ON "+table);jdbc.execute("DROP FUNCTION workflow_fail()");}
    private record Session(MockHttpSession session,String header,String token) {}
}
