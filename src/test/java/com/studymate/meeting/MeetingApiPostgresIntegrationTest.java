package com.studymate.meeting;

import com.jayway.jsonpath.JsonPath;
import com.studymate.global.domain.ActivityRegion;
import com.studymate.member.domain.Member;
import com.studymate.reservation.domain.branch.Branch;
import com.studymate.study.domain.Study;
import com.studymate.study.domain.StudyMember;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** #42: isolated PostgreSQL, real JWT filters, forced lock waits and committed-state checks. */
@EnabledIfEnvironmentVariable(named = "MEETING_PG_TEST", matches = "true")
@SpringBootTest
class MeetingApiPostgresIntegrationTest {
    static final String URL = "jdbc:postgresql://127.0.0.1:15442/meeting_api_test?ApplicationName=issue42-meeting-test";
    static final String SECRET = "meeting-api-test-only-secret-012345678901234567890123456789";
    static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 7, 10, 0);
    static final LocalDateTime START = LocalDateTime.of(2030, 1, 10, 13, 0);
    static final String PASSWORD = "Meeting-test-password-42!";

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> URL);
        p.add("spring.datasource.username", () -> "postgres");
        p.add("spring.datasource.password", () -> "");
        p.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        p.add("spring.datasource.hikari.connection-init-sql", () -> "SET statement_timeout = '15s'");
        p.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        p.add("studymate.meeting.deadlines.enabled", () -> "false");
        p.add("jwt.secret", () -> SECRET);
        p.add("jwt.access-token-expiration-seconds", () -> "3600");
    }

    @Autowired WebApplicationContext context;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired TransactionTemplate tx;
    @Autowired PasswordEncoder encoder;
    final JsonMapper json = JsonMapper.builder().build();
    MockMvc mvc;
    MockedStatic<LocalDateTime> clock;
    UUID leader, successor, rejected, study, branch;
    String leaderToken, successorToken, rejectedToken;
    Map<UUID, String> emails = new HashMap<>();

    record Response(int status, String body) {
        UUID id() { return UUID.fromString(JsonPath.read(body, "$.id")); }
    }

    @BeforeEach
    void fixture() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertEquals(URL, connection.getMetaData().getURL());
            assertEquals("meeting_api_test", connection.getCatalog());
        }
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        clock = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS);
        now(NOW);
        String passwordHash = encoder.encode(PASSWORD);
        tx.executeWithoutResult(status -> {
            leader = member(passwordHash); successor = member(passwordHash); rejected = member(passwordHash);
            Study group = new Study("Issue42 study", "test", leader, 5, ActivityRegion.SEOUL_GANGNAM);
            em.persist(group); study = group.getId();
            em.persist(StudyMember.createLeader(study, leader));
            StudyMember active = new StudyMember(study, successor, "join"); active.approve(leader); em.persist(active);
            StudyMember denied = new StudyMember(study, rejected, "join"); denied.reject(leader); em.persist(denied);
            Branch facility = new Branch("Issue42 branch", "test address", leader); em.persist(facility); branch = facility.getId();
        });
        leaderToken = login(leader); successorToken = login(successor); rejectedToken = login(rejected);
    }

    @AfterEach void restoreClock() { if (clock != null) clock.close(); }

    @RepeatedTest(5)
    void simultaneousCreateAndUpdateCannotPersistOverlap(RepetitionInfo repetition) throws Exception {
        UUID moving = create(START);
        LocalDateTime target = START.plusHours(3);
        boolean createFirst = repetition.getCurrentRepetition() % 2 == 1;
        Supplier<Response> creation = () -> createRequest(target, leaderToken);
        Supplier<Response> update = () -> updateTime(moving, target, leaderToken);
        List<Response> results = orderedRace(createFirst ? creation : update, createFirst ? update : creation);
        assertEquals(createFirst ? 201 : 200, results.get(0).status());
        assertEquals(409, results.get(1).status());
        assertEquals(createFirst ? START : target, time(row(moving), "start_at"));
        assertEquals(createFirst ? 2L : 1L, meetingCount());
        assertNoOverlap();
    }

    @RepeatedTest(5)
    void simultaneousUpdatesCannotPersistOverlap(RepetitionInfo repetition) throws Exception {
        UUID first = create(START), second = create(START.plusHours(2));
        UUID winner = repetition.getCurrentRepetition() % 2 == 1 ? first : second;
        UUID loser = winner.equals(first) ? second : first;
        Map<String, Object> beforeLoser = row(loser);
        LocalDateTime target = START.plusHours(4);
        var results = orderedRace(() -> updateTime(winner, target, leaderToken), () -> updateTime(loser, target, leaderToken));
        assertEquals(200, results.get(0).status()); assertEquals(409, results.get(1).status());
        assertEquals(target, time(row(winner), "start_at"));
        assertEquals(beforeLoser, row(loser));
        assertEquals(2L, meetingCount()); assertNoOverlap();
    }

    @ParameterizedTest
    @CsvSource({"create,true", "create,false", "update,true", "update,false"})
    void endingStudySerializesWithMeetingWrites(String operation, boolean endFirst) throws Exception {
        UUID existing = create(START);
        Supplier<Response> write = operation.equals("create")
                ? () -> createRequest(START.plusHours(3), leaderToken)
                : () -> request(patch(base() + "/" + existing), leaderToken, Map.of("title", "changed"));
        var results = orderedRace(endFirst ? this::endStudy : write, endFirst ? write : this::endStudy);
        assertEquals(endFirst || operation.equals("update") ? 200 : 201, results.get(0).status());
        assertEquals(endFirst ? 409 : 200, results.get(1).status());
        assertEquals("ENDED", jdbc.queryForObject("select status from studies where id=?", String.class, study));
        assertEquals(0L, jdbc.queryForObject("select count(*) from meeting where study_id=? and status <> 'CANCELED'", Long.class, study));
        assertEquals(!endFirst && operation.equals("create") ? 2L : 1L, meetingCount());
        assertEquals(!endFirst && operation.equals("update") ? "changed" : "Issue42 meeting", row(existing).get("title"));
        assertEquals(2L, jdbc.queryForObject("select count(*) from study_members where study_id=? and status='COMPLETE'", Long.class, study));
        assertNoOverlap();
    }

    @ParameterizedTest
    @CsvSource({"update,true", "update,false", "cancel,true", "cancel,false"})
    void transferSerializesWithOldLeaderMutation(String operation, boolean transferFirst) throws Exception {
        UUID id = create(START);
        Map<String, Object> before = row(id);
        Supplier<Response> mutation = operation.equals("update")
                ? () -> request(patch(base() + "/" + id), leaderToken, Map.of("title", "old leader update"))
                : () -> request(patch(base() + "/" + id + "/cancel"), leaderToken, null);
        var results = orderedRace(transferFirst ? this::transfer : mutation, transferFirst ? mutation : this::transfer);
        assertEquals(200, results.get(0).status()); assertEquals(transferFirst ? 403 : 200, results.get(1).status());
        assertEquals(successor, jdbc.queryForObject("select leader_member_id from studies where id=?", UUID.class, study));
        if (transferFirst) assertEquals(before, row(id));
        else {
            assertEquals(leader, row(id).get("updated_by"));
            assertEquals(operation.equals("cancel") ? "CANCELED" : "PROPOSED", row(id).get("status"));
            assertEquals(operation.equals("update") ? "old leader update" : "Issue42 meeting", row(id).get("title"));
        }
        assertEquals(403, mutation.get().status());
        assertEquals(201, createRequest(START.plusHours(3), successorToken).status());
        assertNoOverlap();
    }

    @Test
    void suspendedAccountCannotCreateReadUpdateOrCancelMeetings() {
        UUID id = create(START);
        Map<String, Object> before = row(id);
        jdbc.update("update members set status='SUSPENDED' where id=?", leader);
        assertAllMeetingEndpoints(id, leaderToken, 403);
        assertEquals(before, row(id)); assertEquals(1L, meetingCount());
    }

    @Test
    void rejectedMembershipCannotReadDetailOrList() {
        UUID id = create(START);
        assertEquals(403, request(get(base() + "/" + id), rejectedToken, null).status());
        assertEquals(403, request(get(base()), rejectedToken, null).status());
        assertEquals(200, request(get(base() + "/" + id), successorToken, null).status());
    }

    @Test
    void expiredJwtCannotAccessMeetingEndpoints() {
        UUID id = create(START);
        Map<String, Object> before = row(id);
        String expired = Jwts.builder().subject(leader.toString()).claim("email", emails.get(leader)).claim("role", "USER")
                .issuedAt(new Date(System.currentTimeMillis() - 120000)).expiration(new Date(System.currentTimeMillis() - 60000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        assertAllMeetingEndpoints(id, expired, 401);
        assertEquals(before, row(id)); assertEquals(1L, meetingCount());
    }

    @Test
    void creationAtExactlyStartIsRejectedWithoutRows() {
        now(START);
        assertEquals(400, createRequest(START, leaderToken).status());
        assertEquals(0L, meetingCount());
    }

    @Test
    void updateAndCancelAtExactlyExistingStartAreRejectedWithoutChanges() {
        UUID id = create(START);
        Map<String, Object> before = row(id);
        now(START);
        assertEquals(409, request(patch(base() + "/" + id), leaderToken, Map.of("title", "too late")).status());
        assertEquals(409, request(patch(base() + "/" + id + "/cancel"), leaderToken, null).status());
        assertEquals(before, row(id));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 1})
    void completedMemberReadBoundaryUsesInclusiveEndTime(long microseconds) {
        UUID id = create(START);
        LocalDateTime end = START.plusHours(1);
        now(end.minusNanos(1000));
        assertEquals(200, endStudy().status());
        assertEquals("COMPLETE", jdbc.queryForObject("select status from study_members where study_id=? and member_id=?", String.class, study, successor));
        now(end.plusNanos(microseconds * 1000));
        assertEquals(microseconds < 0 ? 403 : 200, request(get(base() + "/" + id), successorToken, null).status());
        Response list = request(get(base()), successorToken, null);
        assertEquals(200, list.status());
        assertEquals(microseconds < 0 ? 0 : 1, ((Number) JsonPath.read(list.body(), "$.totalElements")).intValue());
        if (microseconds >= 0) assertEquals(id.toString(), JsonPath.read(list.body(), "$.content[0].id"));
    }

    @Test
    void successfulUpdateAndCancelPreserveCreationAuditAndPersistActorAndTime() {
        UUID id = create(START);
        Map<String, Object> original = row(id);
        assertEquals(200, transfer().status());
        now(NOW.plusHours(1));
        assertEquals(200, request(patch(base() + "/" + id), successorToken, Map.of("title", "new leader title")).status());
        Map<String, Object> updated = row(id);
        assertEquals("new leader title", updated.get("title"));
        assertAudit(original, updated, NOW.plusHours(1), successor);
        now(NOW.plusHours(2));
        assertEquals(200, request(patch(base() + "/" + id + "/cancel"), successorToken, null).status());
        Map<String, Object> canceled = row(id);
        assertEquals("CANCELED", canceled.get("status"));
        assertAudit(original, canceled, NOW.plusHours(2), successor);
    }

    @Test
    void overlapFailureRollsBackFieldsAuditAndResponsesAfterAutoFlush() {
        UUID id = create(START); create(START.plusHours(2));
        Map<String, Object> original = row(id);
        var originalRsvp = jdbc.queryForList("select * from meeting_rsvp where meeting_id=? order by id", id);
        var originalRoster = jdbc.queryForList("select * from meeting_participant where meeting_id=? order by id", id);
        now(NOW.plusHours(1));
        assertEquals(409, request(patch(base() + "/" + id), leaderToken, Map.of("title", "must roll back",
                "description", "must roll back", "maxCostPerPerson", 200,
                "startAt", START.plusHours(2).toString(), "endAt", START.plusHours(3).toString())).status());
        assertEquals(original, row(id));
        assertEquals(originalRsvp, jdbc.queryForList("select * from meeting_rsvp where meeting_id=? order by id", id));
        assertEquals(originalRoster, jdbc.queryForList("select * from meeting_participant where meeting_id=? order by id", id));
        assertNoOverlap();
    }

    // Hold the first request's real transaction BEFORE COMMIT. The second request must reach
    // PostgreSQL and wait for a lock, then observe the committed state after release.
    private List<Response> orderedRace(Supplier<Response> first, Supplier<Response> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        Future<Response> winner = null, waiter = null;
        try {
            winner = executor.submit(() -> {
                try (var threadClock = fixedClock()) {
                    return tx.execute(status -> {
                        Response response = first.get();
                        assertTrue(response.status() == 200 || response.status() == 201, response.body());
                        em.flush(); held.countDown();
                        try { if (!release.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("release timeout"); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                        return response;
                    });
                }
            });
            assertTrue(held.await(10, TimeUnit.SECONDS), "first request failed before holding its transaction");
            waiter = executor.submit(() -> { try (var threadClock = fixedClock()) { return second.get(); } });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            boolean blocked = false;
            while (System.nanoTime() < deadline) {
                blocked = Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from pg_stat_activity "
                        + "where datname=current_database() and application_name='issue42-meeting-test' and wait_event_type='Lock')", Boolean.class));
                if (blocked || waiter.isDone()) break;
                Thread.sleep(20);
            }
            assertTrue(blocked, "second request did not wait on a real PostgreSQL lock");
            release.countDown();
            return List.of(winner.get(15, TimeUnit.SECONDS), waiter.get(15, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdown();
            if (!executor.awaitTermination(20, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "workers still running");
            }
        }
    }

    private MockedStatic<LocalDateTime> fixedClock() {
        var result = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS);
        result.when(() -> LocalDateTime.now(KOREA)).thenReturn(NOW.plusMinutes(1));
        return result;
    }
    private void assertNoOverlap() {
        assertEquals(0L, jdbc.queryForObject("select count(*) from meeting a join meeting b on a.id < b.id and a.study_id=b.study_id "
                + "where a.study_id=? and a.status <> 'CANCELED' and b.status <> 'CANCELED' "
                + "and a.start_at < b.end_at and a.end_at > b.start_at", Long.class, study));
    }
    private void assertAudit(Map<String, Object> original, Map<String, Object> current, LocalDateTime time, UUID actor) {
        assertEquals(original.get("created_at"), current.get("created_at"));
        assertEquals(original.get("created_by"), current.get("created_by"));
        assertEquals(time, time(current, "updated_at")); assertEquals(actor, current.get("updated_by"));
    }
    private void assertAllMeetingEndpoints(UUID id, String token, int expected) {
        assertEquals(expected, createRequest(START.plusHours(3), token).status());
        assertEquals(expected, request(get(base() + "/" + id), token, null).status());
        assertEquals(expected, request(get(base()), token, null).status());
        assertEquals(expected, request(patch(base() + "/" + id), token, Map.of("title", "denied")).status());
        assertEquals(expected, request(patch(base() + "/" + id + "/cancel"), token, null).status());
    }
    private UUID member(String hash) {
        String email = UUID.randomUUID() + "@example.com";
        Member member = new Member(email, hash, "Issue42", ActivityRegion.SEOUL_GANGNAM);
        em.persist(member); emails.put(member.getId(), email); return member.getId();
    }
    private String login(UUID id) {
        Response result = request(post("/api/auth/login"), null, Map.of("email", emails.get(id), "password", PASSWORD));
        assertEquals(200, result.status()); return JsonPath.read(result.body(), "$.accessToken");
    }
    private UUID create(LocalDateTime start) {
        Response response = createRequest(start, leaderToken);
        assertEquals(201, response.status(), response.body()); return response.id();
    }
    private Response createRequest(LocalDateTime start, String token) {
        return request(post(base()), token, Map.of("title", "Issue42 meeting", "description", "test", "branchId", branch,
                "startAt", start.toString(), "endAt", start.plusHours(1).toString(), "maxCostPerPerson", 100));
    }
    private Response updateTime(UUID id, LocalDateTime start, String token) {
        return request(patch(base() + "/" + id), token, Map.of("startAt", start.toString(), "endAt", start.plusHours(1).toString()));
    }
    private Response endStudy() { return request(patch("/api/studies/" + study + "/status"), leaderToken, Map.of("status", "ENDED")); }
    private Response transfer() { return request(patch("/api/studies/" + study + "/leader"), leaderToken, Map.of("newLeaderMemberId", successor)); }
    private String base() { return "/api/studies/" + study + "/meetings"; }
    private void now(LocalDateTime time) { clock.when(() -> LocalDateTime.now(KOREA)).thenReturn(time); }
    private Map<String, Object> row(UUID id) { return jdbc.queryForMap("select * from meeting where id=?", id); }
    private LocalDateTime time(Map<String, Object> row, String column) { return ((java.sql.Timestamp) row.get(column)).toLocalDateTime(); }
    private long meetingCount() { return jdbc.queryForObject("select count(*) from meeting where study_id=?", Long.class, study); }
    private Response request(MockHttpServletRequestBuilder request, String token, Object body) {
        try {
            if (token != null) request.header("Authorization", "Bearer " + token);
            if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
            var response = mvc.perform(request).andReturn().getResponse();
            return new Response(response.getStatus(), response.getContentAsString());
        } catch (Exception e) { throw new IllegalStateException("API request failed", e); }
    }
}
