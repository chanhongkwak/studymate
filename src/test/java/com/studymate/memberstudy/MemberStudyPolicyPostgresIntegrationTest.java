package com.studymate.memberstudy;

import com.jayway.jsonpath.JsonPath;
import com.studymate.study.domain.StudyMember;
import jakarta.persistence.EntityManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real API/JWT/commits, disposable PostgreSQL only. No outer rollback around test methods. */
@EnabledIfEnvironmentVariable(named = "MEMBER_STUDY_PG_TEST", matches = "true")
@SpringBootTest
class MemberStudyPolicyPostgresIntegrationTest {
    static final String URL = "jdbc:postgresql://127.0.0.1:15443/member_study_test?ApplicationName=member-study-policy-test";
    static final String PASSWORD = "Member-study-test-password!";
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> URL);
        p.add("spring.datasource.username", () -> "postgres");
        p.add("spring.datasource.password", () -> "");
        p.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        p.add("spring.datasource.hikari.connection-init-sql", () -> "SET statement_timeout = '15s'");
        p.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        p.add("studymate.meeting.deadlines.enabled", () -> "false");
        p.add("jwt.secret", () -> "member-study-test-only-secret-012345678901234567890123456789");
        p.add("jwt.access-token-expiration-seconds", () -> "3600");
    }
    @Autowired WebApplicationContext context;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired TransactionTemplate tx;
    final JsonMapper json = JsonMapper.builder().build();
    MockMvc mvc;
    Account leader, candidate;
    record Account(UUID id, String email, String token) {}
    record Response(int status, String body) {
        UUID id() { return UUID.fromString(JsonPath.read(body, "$.id")); }
    }
    @BeforeEach void setup() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertEquals(URL, connection.getMetaData().getURL());
            assertEquals("member_study_test", connection.getCatalog());
        }
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        leader = signup(); candidate = signup();
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "\t", "\n"})
    void invalidSignupPasswordCreatesNeitherMemberNorWallet(String password) {
        String email = UUID.randomUUID() + "@example.com";
        long wallets = count("select count(*) from wallet");
        Map<String, Object> body = new HashMap<>(Map.of("email", email, "nickname", "invalid", "activityRegion", "SEOUL_GANGNAM"));
        body.put("password", password);
        assertEquals(400, request(post("/api/members"), null, body).status());
        assertEquals(0L, count("select count(*) from members where email=?", email));
        assertEquals(wallets, count("select count(*) from wallet"));
    }

    @ParameterizedTest @EmptySource @ValueSource(strings = {" ", "\t", "\n"})
    void invalidPasswordUpdatePreservesWholeMemberRow(String password) {
        var before = member(leader);
        assertEquals(400, request(patch("/api/members/me"), leader, Map.of("password", password, "nickname", "must rollback")).status());
        assertEquals(before, member(leader));
        assertEquals(200, login(leader.email(), PASSWORD).status());
    }

    @Test void nullPasswordUpdateKeepsHashAndExistingLogin() {
        Object hash = member(leader).get("password");
        Map<String, Object> body = new HashMap<>(); body.put("password", null); body.put("nickname", "new nickname");
        assertEquals(200, request(patch("/api/members/me"), leader, body).status());
        assertEquals(hash, member(leader).get("password"));
        assertEquals("new nickname", member(leader).get("nickname"));
        assertEquals(200, login(leader.email(), PASSWORD).status());
    }

    @Test void changedPasswordAllowsNewLoginAndRejectsOldPassword() {
        String replacement = "New-member-study-password!";
        Object previous = member(leader).get("password");
        assertEquals(200, request(patch("/api/members/me"), leader, Map.of("password", replacement)).status());
        assertNotEquals(previous, member(leader).get("password"));
        assertNotEquals(replacement, member(leader).get("password"));
        assertEquals(200, login(leader.email(), replacement).status());
        assertEquals(401, login(leader.email(), PASSWORD).status());
    }

    @ParameterizedTest @ValueSource(strings = {"transfer", "end", "delete"})
    void leadershipMustBeReleasedBeforeAccountDeletion(String release) {
        UUID study = study(leader, 5); join(study, candidate);
        var before = member(leader);
        assertEquals(409, remove(leader).status()); assertEquals(before, member(leader));
        Response result = switch (release) {
            case "transfer" -> transfer(study);
            case "end" -> request(patch("/api/studies/" + study + "/status"), leader, Map.of("status", "ENDED"));
            default -> request(delete("/api/studies/" + study), leader, null);
        };
        assertTrue(result.status() == 200 || result.status() == 204, result.body());
        assertEquals(200, remove(leader).status());
        assertEquals("DELETED", member(leader).get("status"));
        assertNotNull(member(leader).get("deleted_at"));
        assertEquals(401, login(leader.email(), PASSWORD).status());
        assertNoDeletedLeader();
    }

    @Test void anyRemainingOngoingStudyBlocksDeletionIncludingClosedRecruitment() {
        UUID ended = study(leader, 5), remaining = study(leader, 5);
        assertEquals(200, request(patch("/api/studies/" + ended + "/status"), leader, Map.of("status", "ENDED")).status());
        assertEquals(200, request(patch("/api/studies/" + remaining + "/status"), leader, Map.of("status", "RECRUITMENT_CLOSED")).status());
        assertEquals(409, remove(leader).status());
        assertNull(member(leader).get("deleted_at"));
        assertEquals(200, request(patch("/api/studies/" + remaining + "/status"), leader, Map.of("status", "ENDED")).status());
        assertEquals(200, remove(leader).status());
    }

    @Test void capacityCountsOnlyActiveMembersAndAllowsExactCount() {
        UUID study = study(leader, 5); join(study, candidate);
        Account third = signup(); join(study, third);
        // Inactive historical entries must not be included in the ACTIVE count.
        tx.executeWithoutResult(status -> {
            StudyMember pending = new StudyMember(study, candidate.id(), "pending"); em.persist(pending);
            StudyMember rejected = new StudyMember(study, candidate.id(), "rejected"); rejected.reject(leader.id()); em.persist(rejected);
            StudyMember left = new StudyMember(study, candidate.id(), "left"); left.approve(leader.id()); left.leave(candidate.id()); em.persist(left);
            StudyMember complete = new StudyMember(study, candidate.id(), "complete"); complete.approve(leader.id()); complete.complete(leader.id()); em.persist(complete);
        });
        var before = studyRow(study);
        assertEquals(409, resize(study, 2).status()); assertEquals(before, studyRow(study));
        assertEquals(200, resize(study, 3).status());
        assertEquals(3, studyRow(study).get("max_members"));
        assertEquals(3L, activeCount(study));
    }

    @Test void minimumCapacityOfTwoStillAppliesWithOnlyLeader() {
        UUID study = study(leader, 5);
        var before = studyRow(study);
        assertEquals(400, resize(study, 1).status()); assertEquals(before, studyRow(study));
        assertEquals(200, resize(study, 2).status());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void accountDeletionAndStudyCreationSerializeBothWays(boolean deleteFirst) throws Exception {
        Supplier<Response> creation = () -> createStudy(candidate, 5);
        Supplier<Response> deletion = () -> remove(candidate);
        var results = orderedRace(deleteFirst ? deletion : creation, deleteFirst ? creation : deletion);
        assertEquals(deleteFirst ? 200 : 201, results.get(0).status());
        assertEquals(deleteFirst ? 404 : 409, results.get(1).status());
        assertEquals(deleteFirst ? "DELETED" : "ACTIVE", member(candidate).get("status"));
        assertEquals(deleteFirst ? 0L : 1L, count("select count(*) from studies where leader_member_id=?", candidate.id()));
        assertEquals(deleteFirst ? 0L : 1L, count("select count(*) from study_members where member_id=? and status='ACTIVE'", candidate.id()));
        assertNoDeletedLeader();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void accountDeletionAndLeadershipTransferSerializeBothWays(boolean deleteFirst) throws Exception {
        UUID study = study(leader, 5); join(study, candidate);
        var before = studyRow(study);
        var results = orderedRace(deleteFirst ? () -> remove(candidate) : () -> transfer(study),
                deleteFirst ? () -> transfer(study) : () -> remove(candidate));
        assertEquals(200, results.get(0).status());
        assertEquals(deleteFirst ? 404 : 409, results.get(1).status());
        assertEquals(deleteFirst ? leader.id() : candidate.id(), studyRow(study).get("leader_member_id"));
        assertEquals(deleteFirst ? "DELETED" : "ACTIVE", member(candidate).get("status"));
        if (deleteFirst) assertEquals(before, studyRow(study));
        assertNoDeletedLeader();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void capacityReductionAndApprovalSerializeBothWays(boolean resizeFirst) throws Exception {
        UUID study = study(leader, 5); join(study, candidate);
        Account applicant = signup(); UUID application = apply(study, applicant);
        Supplier<Response> approval = () -> approve(study, application);
        var results = orderedRace(resizeFirst ? () -> resize(study, 2) : approval,
                resizeFirst ? approval : () -> resize(study, 2));
        assertEquals(200, results.get(0).status()); assertEquals(409, results.get(1).status());
        assertEquals(resizeFirst ? 2L : 3L, activeCount(study));
        assertEquals(resizeFirst ? 2 : 5, studyRow(study).get("max_members"));
        assertEquals(resizeFirst ? "PENDING_APPROVAL" : "ACTIVE",
                jdbc.queryForObject("select status from study_members where id=?", String.class, application));
        assertTrue(activeCount(study) <= ((Number) studyRow(study).get("max_members")).longValue());
    }

    private List<Response> orderedRace(Supplier<Response> first, Supplier<Response> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        try {
            Future<Response> firstFuture = executor.submit(() -> tx.execute(status -> {
                Response response = first.get();
                assertTrue(response.status() == 200 || response.status() == 201, response.body());
                em.flush(); held.countDown();
                try { if (!release.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("release timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return response;
            }));
            assertTrue(held.await(10, TimeUnit.SECONDS), "first request did not reach commit barrier");
            Future<Response> secondFuture = executor.submit(second::get);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            boolean waiting = false;
            while (System.nanoTime() < deadline) {
                waiting = Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from pg_stat_activity "
                        + "where datname=current_database() and application_name='member-study-policy-test' and wait_event_type='Lock')", Boolean.class));
                if (waiting || secondFuture.isDone()) break;
                Thread.sleep(20);
            }
            assertTrue(waiting, "second request must wait on a real PostgreSQL lock");
            release.countDown();
            return List.of(firstFuture.get(15, TimeUnit.SECONDS), secondFuture.get(15, TimeUnit.SECONDS));
        } finally {
            release.countDown(); executor.shutdown();
            if (!executor.awaitTermination(20, TimeUnit.SECONDS)) {
                executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }
    private Account signup() {
        String email = UUID.randomUUID() + "@example.com";
        Response response = request(post("/api/members"), null, Map.of("email", email, "password", PASSWORD,
                "nickname", "policy tester", "activityRegion", "SEOUL_GANGNAM"));
        assertEquals(201, response.status(), response.body());
        Response login = login(email, PASSWORD); assertEquals(200, login.status());
        return new Account(response.id(), email, JsonPath.read(login.body(), "$.accessToken"));
    }
    private Response login(String email, String password) { return request(post("/api/auth/login"), null, Map.of("email", email, "password", password)); }
    private Response createStudy(Account account, int capacity) {
        return request(post("/api/studies"), account, Map.of("title", "policy study", "description", "test", "maxMembers", capacity, "activityRegion", "SEOUL_GANGNAM"));
    }
    private UUID study(Account account, int capacity) { Response response = createStudy(account, capacity); assertEquals(201, response.status()); return response.id(); }
    private UUID apply(UUID study, Account account) {
        Response response = request(post("/api/studies/" + study + "/members/applications"), account, Map.of("applicationMessage", "join"));
        assertEquals(201, response.status()); return response.id();
    }
    private Response approve(UUID study, UUID application) { return request(patch("/api/studies/" + study + "/members/applications/" + application + "/approve"), leader, null); }
    private void join(UUID study, Account account) { assertEquals(200, approve(study, apply(study, account)).status()); }
    private Response transfer(UUID study) { return request(patch("/api/studies/" + study + "/leader"), leader, Map.of("newLeaderMemberId", candidate.id())); }
    private Response resize(UUID study, int capacity) { return request(patch("/api/studies/" + study), leader, Map.of("maxMembers", capacity)); }
    private Response remove(Account account) { return request(delete("/api/members/me"), account, null); }
    private Map<String, Object> member(Account account) { return jdbc.queryForMap("select * from members where id=?", account.id()); }
    private Map<String, Object> studyRow(UUID study) { return jdbc.queryForMap("select * from studies where id=?", study); }
    private long count(String sql, Object... arguments) { return jdbc.queryForObject(sql, Long.class, arguments); }
    private long activeCount(UUID study) { return count("select count(*) from study_members where study_id=? and status='ACTIVE'", study); }
    private void assertNoDeletedLeader() {
        assertEquals(0L, count("select count(*) from studies s join members m on m.id=s.leader_member_id "
                + "where s.deleted_at is null and s.status <> 'ENDED' and (m.deleted_at is not null or m.status='DELETED')"));
    }
    private Response request(MockHttpServletRequestBuilder request, Account account, Object body) {
        try {
            if (account != null) request.header("Authorization", "Bearer " + account.token());
            if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
            var response = mvc.perform(request).andReturn().getResponse();
            return new Response(response.getStatus(), response.getContentAsString());
        } catch (Exception e) { throw new IllegalStateException("API request failed", e); }
    }
}
