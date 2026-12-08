package com.studymate.mvp;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.studymate.member.domain.Member;
import com.studymate.member.domain.MemberRole;
import com.studymate.reservation.domain.branch.Branch;
import com.studymate.reservation.domain.room.Room;
import com.studymate.wallet.domain.Wallet;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** #96: real JWT, Spring MVC/security, services and committed PostgreSQL transactions.
 * Only facilities, operator role and initial MC are fixtures. No test transaction wraps requests.
 */
@EnabledIfEnvironmentVariable(named = "MVP_PG_TEST", matches = "true")
@SpringBootTest
class MvpFlowPostgresIntegrationTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1:15441/mvp_flow_test?ApplicationName=issue96-mvp-test";
    private static final String SECRET = "mvp-test-only-secret-012345678901234567890123456789";
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 10, 13, 0);
    private static final String PASSWORD = "Mvp-test-password-96!";
    private static final long INITIAL_MC = 1000;

    // High-precedence fixed test datasource: do not inherit SPRING_DATASOURCE_* from the host.
    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> URL);
        properties.add("spring.datasource.username", () -> "postgres");
        properties.add("spring.datasource.password", () -> "");
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.hikari.connection-init-sql", () -> "SET statement_timeout = '15s'");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        properties.add("studymate.meeting.deadlines.enabled", () -> "false");
        properties.add("jwt.secret", () -> SECRET);
        properties.add("jwt.access-token-expiration-seconds", () -> "3600");
    }

    @Autowired WebApplicationContext context;
    @Autowired DataSource dataSource;
    @Autowired EntityManager em;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;
    MockedStatic<LocalDateTime> clock;
    final JsonMapper json = JsonMapper.builder().build();
    Account leader, attendee, absent, outsider;
    UUID study, branch, room, meeting;

    record Account(UUID id, String email, String token) {}

    @BeforeEach
    void setup() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertEquals(URL, connection.getMetaData().getURL());
            assertEquals("mvp_flow_test", connection.getCatalog());
        }
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        clock = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS);
        now(START.minusDays(3));
        leader = signup(); attendee = signup(); absent = signup(); outsider = signup();
        // Explicitly allowed by #96: operator/facilities/MC are test-only fixtures.
        tx.executeWithoutResult(status -> {
            ReflectionTestUtils.setField(em.find(Member.class, outsider.id()), "role", MemberRole.MASTER);
            Branch facility = new Branch("MVP branch", "test address", outsider.id());
            em.persist(facility); branch = facility.getId();
            Room facilityRoom = new Room(branch, "MVP room", 5, 101, outsider.id());
            em.persist(facilityRoom); room = facilityRoom.getId();
            for (Account account : List.of(leader, attendee, absent)) {
                Wallet wallet = em.createQuery("select w from Wallet w where w.memberId=:id", Wallet.class)
                        .setParameter("id", account.id()).getSingleResult();
                wallet.credit(INITIAL_MC, outsider.id());
            }
        });
        study = uuid(call(post("/api/studies"), leader, Map.of("title", "MVP study", "description", "issue96",
                "maxMembers", 5, "activityRegion", "SEOUL_GANGNAM"), 201), "$.id");
        join(attendee); join(absent);
        meeting = uuid(call(post(meetings()), leader, Map.of("title", "MVP meeting", "description", "issue96",
                "branchId", branch, "startAt", START.toString(), "endAt", START.plusHours(3).toString(),
                "maxCostPerPerson", 500), 201), "$.id");
    }

    @AfterEach
    void restoreClock() { if (clock != null) clock.close(); }

    @Test
    void signupLoginApprovalVoteReservationAndQrAttendance() throws Exception {
        assertEquals(leader.id(), uuid(call(get("/api/members/me"), leader, null, 200), "$.id"));
        closeWithMajority();
        DocumentContext booking = reserve(leader, 201);
        UUID reservation = uuid(booking, "$.id");
        assertAllocation(booking, "RESERVATION_DEBIT");
        assertEquals("CONFIRMED", meetingState().read("$.status"));
        assertEquals(reservation, uuid(reserve(leader, 201), "$.id"));
        assertEquals(2L, transactionCount(reservation, "RESERVATION_DEBIT"));
        call(get(detail(reservation)), attendee, null, 200);

        now(START.plusMinutes(1));
        String attendance = detail(reservation) + "/attendance";
        call(post(attendance + "/qr/open"), leader, null, 204);
        assertEquals(0L, attendanceCount(reservation));
        call(post(attendance + "/operator/check-in"), leader, null, 204);
        String shared = call(post(attendance + "/qr"), leader, null, 201).read("$.token");
        DocumentContext scanned = call(post(attendance + "/qr/scan"), attendee, Map.of("token", shared), 200);
        assertEquals("CHECK_IN", scanned.read("$.action"));
        assertEquals(1L, attendanceCount(reservation)); // Scanning alone must not check in.
        String grant = scanned.read("$.token");
        call(post(attendance + "/check-in"), attendee, Map.of("grantToken", grant), 204);
        call(post(attendance + "/check-in"), attendee, Map.of("grantToken", grant), 409);
        assertEquals(2L, attendanceCount(reservation));

        now(START.plusHours(3).minusMinutes(5));
        shared = call(post(attendance + "/qr"), leader, null, 201).read("$.token");
        scanned = call(post(attendance + "/qr/scan"), attendee, Map.of("token", shared), 200);
        assertEquals("CHECK_OUT", scanned.read("$.action"));
        call(post(attendance + "/check-out"), attendee, Map.of("grantToken", scanned.read("$.token", String.class)), 204);
        call(post(attendance + "/operator/check-out"), leader, null, 204);
        for (Account account : List.of(leader, attendee)) {
            DocumentContext result = call(get(attendance + "/me"), account, null, 200);
            assertEquals(List.of("PRESENT", "PRESENT", "PRESENT"), result.read("$.sessions[*].status"));
            var stored = jdbc.queryForMap("select a.checked_in_at, a.checked_out_at from reservation_attendance a "
                    + "join reservation_participant p on p.id=a.reservation_participant_id where p.reservation_id=? and p.member_id=?",
                    reservation, account.id());
            assertEquals(((java.sql.Timestamp) stored.get("checked_in_at")).toLocalDateTime(),
                    LocalDateTime.parse(result.read("$.checkedInAt", String.class)));
            assertEquals(((java.sql.Timestamp) stored.get("checked_out_at")).toLocalDateTime(),
                    LocalDateTime.parse(result.read("$.checkedOutAt", String.class)));
        }
    }

    @Test
    void cancellationRefundsExactStoredSharesOnlyOnce() throws Exception {
        closeWithMajority();
        DocumentContext booking = reserve(leader, 201);
        UUID reservation = uuid(booking, "$.id");
        assertAllocation(booking, "RESERVATION_DEBIT");
        for (int retry = 0; retry < 2; retry++) {
            assertEquals("CANCELED", call(patch(detail(reservation) + "/cancel"), leader, null, 200).read("$.reservationStatus"));
        }
        assertAllocation(booking, "RESERVATION_RETURN");
        assertEquals("CANCELED", meetingState().read("$.status"));
        for (Account account : List.of(leader, attendee, absent)) assertEquals(INITIAL_MC, balance(account));
        call(post(detail(reservation) + "/attendance/qr/open"), leader, null, 409);
        assertEquals(0L, attendanceCount(reservation));
    }

    @Test
    void insufficientLastPayerRollsBackEarlierDebitAndReservation() throws Exception {
        closeWithMajority();
        // Match the service's UUID ordering so a funded payer is processed BEFORE the failure.
        Account lastPayer = leader.id().compareTo(attendee.id()) > 0 ? leader : attendee;
        jdbc.update("update wallet set balance=0 where member_id=?", lastPayer.id());
        long leaderBefore = balance(leader), attendeeBefore = balance(attendee);
        long seatsBefore = jdbc.queryForObject("select count(*) from reservation_participant", Long.class);
        long qrBefore = jdbc.queryForObject("select count(*) from reservation_qr_management", Long.class);
        reserve(leader, 409);
        assertEquals(leaderBefore, balance(leader));
        assertEquals(attendeeBefore, balance(attendee));
        assertEquals(0L, jdbc.queryForObject("select count(*) from reservation where meeting_id=?", Long.class, meeting));
        assertEquals(seatsBefore, jdbc.queryForObject("select count(*) from reservation_participant", Long.class));
        assertEquals(qrBefore, jdbc.queryForObject("select count(*) from reservation_qr_management", Long.class));
        assertEquals(0L, jdbc.queryForObject("select count(*) from wallet_transaction t join wallet w on w.id=t.wallet_id "
                + "where w.member_id in (?,?)", Long.class, leader.id(), attendee.id()));
        assertEquals("PROPOSED", meetingState().read("$.status"));
        jdbc.update("update wallet set balance=? where member_id=?", INITIAL_MC, lastPayer.id());
        assertAllocation(reserve(leader, 201), "RESERVATION_DEBIT");
    }

    @Test
    void missingTamperedAndExpiredJwtAreRejectedByRealFilter() throws Exception {
        mvc.perform(get("/api/members/me")).andExpect(status().isUnauthorized());
        String[] parts = leader.token().split("\\.");
        String signature = (parts[2].charAt(0) == 'A' ? "B" : "A") + parts[2].substring(1);
        mvc.perform(get("/api/members/me").header("Authorization", "Bearer " + parts[0] + "." + parts[1] + "." + signature))
                .andExpect(status().isUnauthorized());
        // Expiry fixture uses the real signing key/parser, not a mocked JwtTokenProvider.
        String expired = Jwts.builder().subject(leader.id().toString()).claim("email", leader.email()).claim("role", "USER")
                .issuedAt(new Date(System.currentTimeMillis() - 120000))
                .expiration(new Date(System.currentTimeMillis() - 60000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        mvc.perform(get("/api/members/me").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized());
        assertEquals(leader.id(), uuid(call(get("/api/members/me"), leader, null, 200), "$.id"));
        call(post("/api/auth/login"), null, Map.of("email", leader.email(), "password", "wrong"), 401);
    }

    @Test
    void permissionsAndCrossStudyIdsDoNotMutateState() throws Exception {
        UUID application = uuid(call(post("/api/studies/" + study + "/members/applications"), outsider,
                Map.of("applicationMessage", "pending"), 201), "$.id");
        call(patch("/api/studies/" + study + "/members/applications/" + application + "/approve"), attendee, null, 403);
        assertEquals("PENDING_APPROVAL", call(get("/api/studies/" + study + "/members/applications/me"), outsider, null, 200).read("$.status"));
        vote(outsider, "ATTENDING", 403);
        closeWithMajority();
        reserve(attendee, 403); reserve(outsider, 403);
        UUID reservation = uuid(reserve(leader, 201), "$.id");
        call(get(detail(reservation)), outsider, null, 403);
        call(patch(detail(reservation) + "/cancel"), attendee, null, 403);
        UUID otherStudy = uuid(call(post("/api/studies"), outsider, Map.of("title", "Other", "description", "other",
                "maxMembers", 5, "activityRegion", "SEOUL_GANGNAM"), 201), "$.id");
        call(get("/api/studies/" + otherStudy + "/reservations/" + reservation), outsider, null, 404);
        now(START.plusMinutes(1));
        String base = detail(reservation) + "/attendance";
        call(post(base + "/qr/open"), absent, null, 403);
        call(post(base + "/qr/open"), leader, null, 204);
        String shared = call(post(base + "/qr"), leader, null, 201).read("$.token");
        call(post(base + "/qr/scan"), absent, Map.of("token", shared), 403);
        String grant = call(post(base + "/qr/scan"), attendee, Map.of("token", shared), 200).read("$.token");
        call(post(base + "/check-in"), leader, Map.of("grantToken", grant), 403);
        call(post(base + "/check-out"), attendee, Map.of("grantToken", grant), 403);
        call(post(base + "/operator/check-in"), attendee, null, 403);
        assertEquals(0L, attendanceCount(reservation));
        call(post(base + "/check-in"), attendee, Map.of("grantToken", grant), 204);
        assertEquals(1L, attendanceCount(reservation));
        assertEquals(0L, transactionCount(reservation, "RESERVATION_RETURN"));
    }

    @Test
    void reservationRequiresClosedPollAndMajority() throws Exception {
        reserve(leader, 409); // Leader's automatic ATTENDING alone does not close the poll.
        vote(attendee, "NOT_ATTENDING", 201);
        vote(absent, "NOT_ATTENDING", 201);
        DocumentContext closed = meetingState();
        assertNotNull(closed.read("$.responseClosedAt"));
        assertEquals(false, closed.read("$.majorityApproved"));
        reserve(leader, 409);
        assertEquals(0L, jdbc.queryForObject("select count(*) from reservation where meeting_id=?", Long.class, meeting));
        for (Account account : List.of(leader, attendee, absent)) assertEquals(INITIAL_MC, balance(account));
    }

    @Test
    void expiredPersonalGrantAndCheckInDeadlineLeaveNoAttendance() throws Exception {
        closeWithMajority();
        UUID reservation = uuid(reserve(leader, 201), "$.id");
        now(START.plusMinutes(1));
        String base = detail(reservation) + "/attendance";
        call(post(base + "/qr/open"), leader, null, 204);
        String shared = call(post(base + "/qr"), leader, null, 201).read("$.token");
        DocumentContext grant = call(post(base + "/qr/scan"), attendee, Map.of("token", shared), 200);
        now(LocalDateTime.parse(grant.read("$.expiresAt", String.class)));
        call(post(base + "/check-in"), attendee, Map.of("grantToken", grant.read("$.token", String.class)), 409);
        now(START.plusHours(3).minusMinutes(10).minusSeconds(1));
        shared = call(post(base + "/qr"), leader, null, 201).read("$.token");
        grant = call(post(base + "/qr/scan"), attendee, Map.of("token", shared), 200);
        now(START.plusHours(3).minusMinutes(10));
        call(post(base + "/check-in"), attendee, Map.of("grantToken", grant.read("$.token", String.class)), 409);
        assertEquals(0L, attendanceCount(reservation));
        assertEquals(0L, jdbc.queryForObject("select count(*) from reservation_attendance_grant g "
                + "join reservation_participant p on p.id=g.reservation_participant_id where p.reservation_id=? and g.used_at is not null",
                Long.class, reservation));
    }

    private Account signup() throws Exception {
        String email = "mvp-" + UUID.randomUUID() + "@example.com";
        UUID id = uuid(call(post("/api/members"), null, Map.of("email", email, "password", PASSWORD,
                "nickname", "MVP tester", "activityRegion", "SEOUL_GANGNAM"), 201), "$.id");
        String token = call(post("/api/auth/login"), null, Map.of("email", email, "password", PASSWORD), 200).read("$.accessToken");
        Account account = new Account(id, email, token);
        assertEquals(id, uuid(call(get("/api/members/me"), account, null, 200), "$.id"));
        assertEquals(0, call(get("/api/wallets/me"), account, null, 200).read("$.balance", Integer.class));
        return account;
    }

    private void join(Account account) throws Exception {
        String base = "/api/studies/" + study + "/members/applications";
        UUID application = uuid(call(post(base), account, Map.of("applicationMessage", "Join MVP"), 201), "$.id");
        assertEquals("ACTIVE", call(patch(base + "/" + application + "/approve"), leader, null, 200).read("$.status"));
    }

    private void closeWithMajority() throws Exception {
        vote(attendee, "ATTENDING", 201); vote(absent, "NOT_ATTENDING", 201);
        DocumentContext response = meetingState();
        assertNotNull(response.read("$.responseClosedAt"));
        assertEquals(true, response.read("$.majorityApproved"));
    }

    private void vote(Account account, String response, int expected) throws Exception {
        call(post(meetings() + "/" + meeting + "/rsvp/me"), account,
                Map.of("status", response, "reason", "test response"), expected);
    }

    private DocumentContext reserve(Account account, int expected) throws Exception {
        return call(post("/api/reservations"), account, Map.of("meetingId", meeting, "roomId", room), expected);
    }

    private void assertAllocation(DocumentContext booking, String type) {
        UUID reservation = uuid(booking, "$.id");
        List<Map<String, Object>> participants = booking.read("$.participants");
        assertEquals(2, participants.size());
        assertEquals(303, booking.read("$.totalAmount", Integer.class));
        assertEquals(303L, participants.stream().mapToLong(p -> ((Number) p.get("amount")).longValue()).sum());
        assertEquals(Set.of(leader.id().toString(), attendee.id().toString()),
                new HashSet<>(participants.stream().map(p -> p.get("memberId").toString()).toList()));
        for (var participant : participants) {
            UUID memberId = UUID.fromString(participant.get("memberId").toString());
            long share = ((Number) participant.get("amount")).longValue();
            assertTrue(share == 151 || share == 152);
            assertEquals(share, jdbc.queryForObject("select amount from reservation_participant where reservation_id=? and member_id=?",
                    Long.class, reservation, memberId));
            var transaction = jdbc.queryForMap("select t.amount, t.balance_after from wallet_transaction t join wallet w on w.id=t.wallet_id "
                    + "where t.reference_id=? and w.member_id=? and t.wallet_transaction_type=?", reservation, memberId, type);
            assertEquals(share, ((Number) transaction.get("amount")).longValue());
            long expectedBalance = type.equals("RESERVATION_DEBIT") ? INITIAL_MC - share : INITIAL_MC;
            assertEquals(expectedBalance, ((Number) transaction.get("balance_after")).longValue());
            assertEquals(expectedBalance, jdbc.queryForObject("select balance from wallet where member_id=?", Long.class, memberId));
        }
        assertEquals(2L, transactionCount(reservation, type));
        assertEquals(INITIAL_MC, balance(absent));
    }

    private long transactionCount(UUID reservation, String type) {
        return jdbc.queryForObject("select count(*) from wallet_transaction where reference_id=? and wallet_transaction_type=?",
                Long.class, reservation, type);
    }

    private long balance(Account account) {
        return jdbc.queryForObject("select balance from wallet where member_id=?", Long.class, account.id());
    }

    private long attendanceCount(UUID reservation) {
        return jdbc.queryForObject("select count(*) from reservation_attendance a join reservation_participant p "
                + "on p.id=a.reservation_participant_id where p.reservation_id=?", Long.class, reservation);
    }

    private DocumentContext meetingState() throws Exception { return call(get(meetings() + "/" + meeting), leader, null, 200); }
    private String meetings() { return "/api/studies/" + study + "/meetings"; }
    private String detail(UUID reservation) { return "/api/studies/" + study + "/reservations/" + reservation; }
    private void now(LocalDateTime time) { clock.when(() -> LocalDateTime.now(KOREA)).thenReturn(time); }
    private UUID uuid(DocumentContext document, String path) { return UUID.fromString(document.read(path, String.class)); }

    private DocumentContext call(MockHttpServletRequestBuilder request, Account account, Object body, int expected) throws Exception {
        if (account != null) request.header("Authorization", "Bearer " + account.token());
        if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
        var response = mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString().isEmpty() ? null : JsonPath.parse(response.getContentAsString());
    }
}
