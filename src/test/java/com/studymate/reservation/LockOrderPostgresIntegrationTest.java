package com.studymate.reservation;

import com.studymate.global.domain.ActivityRegion;
import com.studymate.meeting.domain.*;
import com.studymate.member.domain.Member;
import com.studymate.reservation.application.dto.request.ReservationCreateRequest;
import com.studymate.reservation.application.dto.response.ReservationResponse;
import com.studymate.reservation.application.service.ReservationService;
import com.studymate.reservation.domain.branch.Branch;
import com.studymate.reservation.domain.reservation.Reservation;
import com.studymate.reservation.domain.room.Room;
import com.studymate.study.domain.*;
import com.studymate.wallet.domain.*;
import jakarta.persistence.EntityManager;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** Disposable local cluster ONLY. Never point create-drop at a shared database. */
@EnabledIfEnvironmentVariable(named = "STUDYMATE_LOCK_LAB", matches = "true")
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55448/studymate_lock_lab?ApplicationName=lock-lab",
    "spring.datasource.username=postgres", "spring.datasource.password=${LOCK_LAB_PASSWORD}",
    "spring.datasource.hikari.connection-init-sql=SET statement_timeout = '12s'",
    "spring.jpa.hibernate.ddl-auto=create-drop", "studymate.meeting.deadlines.enabled=false",
    "jwt.secret=lock-lab-test-only-secret-012345678901234567890123456789",
    "jwt.access-token-expiration-seconds=3600"
})
class LockOrderPostgresIntegrationTest {
    @Autowired PlatformTransactionManager manager;
    @Autowired EntityManager em;
    @Autowired WalletRepository wallets;
    @Autowired ReservationService reservations;
    @Autowired JdbcTemplate jdbc;

    private <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(manager).execute(status -> work.get());
    }

    private record Person(UUID id, UUID wallet) {}
    private Person person() {
        var m = new Member(UUID.randomUUID()+"@example.com", "test-only", "tester", ActivityRegion.SEOUL_GANGNAM);
        em.persist(m);
        var w = new Wallet(m.getId(), m.getId());
        w.credit(100, m.getId());
        em.persist(w);
        return new Person(m.getId(), w.getId());
    }
    private List<Person> pair() {
        return tx(() -> {
            var people = new ArrayList<>(List.of(person(), person()));
            people.sort(Comparator.comparing(Person::id));
            return people;
        });
    }
    // Synthetic writes make commit/rollback observable. No production deposit API involved.
    private void lockAndCredit(Person p) {
        wallets.findByIdForUpdate(p.wallet()).orElseThrow().credit(1, p.id());
    }
    private void checkBalance(Person p, long expected) {
        assertEquals(expected, em.find(Wallet.class, p.wallet()).getBalance());
    }
    private static void firstLocked(CyclicBarrier barrier) {
        try { barrier.await(8, SECONDS); }
        catch (Exception e) { throw new AssertionError(e); }
    }
    private String reverseOrder(Person first, Person second, CyclicBarrier barrier) {
        try {
            return tx(() -> {
                lockAndCredit(first);
                em.flush();
                firstLocked(barrier);
                lockAndCredit(second);
                return "COMMIT";
            });
        } catch (RuntimeException failure) {
            for (Throwable t=failure; t!=null; t=t.getCause()) {
                if (t instanceof SQLException sql && "40P01".equals(sql.getSQLState())) return "40P01";
            }
            throw failure;
        }
    }

    @Test void oppositeOrderAbortsOneTransaction() throws Exception {
        var p = pair();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> reverseOrder(p.get(0), p.get(1), barrier));
            var b = pool.submit(() -> reverseOrder(p.get(1), p.get(0), barrier));
            var result = List.of(a.get(20, SECONDS), b.get(20, SECONDS));
            assertEquals(1, Collections.frequency(result, "40P01"));
            assertEquals(1, Collections.frequency(result, "COMMIT"));
            tx(() -> { p.forEach(x -> checkBalance(x, 101)); return null; });
            System.out.println("LAB reverse: "+result+" balances=101,101");
        }
    }

    private int pid() { return jdbc.queryForObject("select pg_backend_pid()", Integer.class); }

    // A holds its transaction open until a third connection proves B is waiting on A.
    private <T> List<T> observeWait(String table, Supplier<T> a, Supplier<T> b) throws Exception {
        var aPid = new CompletableFuture<Integer>();
        var bPid = new CompletableFuture<Integer>();
        var release = new CompletableFuture<Void>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<T> first = pool.submit(() -> tx(() -> {
                int id = pid();
                T value = a.get();
                aPid.complete(id);
                release.orTimeout(15, SECONDS).join();
                return value;
            }));
            Future<T> second;
            try {
                int holder = aPid.get(12, SECONDS);
                second = pool.submit(() -> tx(() -> { bPid.complete(pid()); return b.get(); }));
                int waiter = bPid.get(5, SECONDS);
                assertNotEquals(holder, waiter);
                long deadline = System.nanoTime()+SECONDS.toNanos(6);
                while (true) {
                    if (second.isDone()) fail("B finished before A released: "+second.get());
                    var blocked = jdbc.queryForList("""
                        select query from pg_stat_activity where pid=? and wait_event_type='Lock'
                          and ? = any(pg_blocking_pids(pid))
                        """, String.class, waiter, holder);
                    if (!blocked.isEmpty()) {
                        String sql = blocked.getFirst().toLowerCase(Locale.ROOT);
                        assertTrue(sql.contains("from "+table+" "), sql);
                        assertFalse(second.isDone());
                        System.out.printf("LAB wait: pid=%d blocked_by=%d sql=%s%n",waiter,holder,sql);
                        break;
                    }
                    assertTrue(System.nanoTime()<deadline, "no observed lock wait on "+table);
                    Thread.sleep(20);
                }
            } finally { release.complete(null); }
            return List.of(first.get(15,SECONDS), second.get(15,SECONDS));
        }
    }

    @Test void memberIdOrderWaitsThenBothCommit() throws Exception {
        var p = pair();
        Supplier<String> ordered = () -> { p.forEach(this::lockAndCredit); em.flush(); return "done"; };
        observeWait("wallet", ordered, ordered);
        tx(() -> { p.forEach(x -> checkBalance(x, 102)); return null; });
        System.out.println("LAB ordered: commits=2 balances=102,102");
    }

    private record Booking(UUID leader, UUID meeting, UUID room, List<Person> people) {}
    private Booking booking(UUID branch, String name, LocalDateTime from) {
        var people = List.of(person(), person());
        UUID leader = people.getFirst().id();
        var room = new Room(branch, name, 5, 50, leader);
        em.persist(room);
        var study = new Study(name, "description", leader, 10, ActivityRegion.SEOUL_GANGNAM);
        em.persist(study);
        var m = new Meeting(study.getId(), branch, name, "description", 100, from, from.plusHours(2), leader);
        em.persist(m);
        for (var p: people) {
            var sm = new StudyMember(study.getId(), p.id(), null);
            sm.approve(leader);
            em.persist(sm);
            em.persist(new MeetingParticipant(m.getId(), p.id(), sm.getId(), leader));
            em.persist(new MeetingRsvp(m.getId(), p.id(), MeetingRsvpStatus.ATTENDING, null, p.id()));
        }
        m.closeResponse(m.getCreatedAt(), true, leader);
        return new Booking(leader, m.getId(), room.getId(), people);
    }
    private ReservationResponse reserve(Booking b) {
        return reservations.create(b.leader(), new ReservationCreateRequest(b.meeting(), b.room()));
    }
    @Test void differentRoomsStillWaitOnSameBranch() throws Exception {
        var from = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(4).atTime(10, 0);
        var plans = tx(() -> {
            var branch = new Branch("test branch","address",person().id());
            em.persist(branch);
            return List.of(booking(branch.getId(),"room A",from),booking(branch.getId(),"room B",from));
        });
        var results = observeWait("branches", () -> reserve(plans.get(0)), () -> reserve(plans.get(1)));
        assertNotEquals(results.get(0).id(),results.get(1).id());
        tx(() -> {
            for(int i=0;i<2;i++) {
                var saved = em.find(Reservation.class, results.get(i).id());
                assertEquals(plans.get(i).room(), saved.getRoomId());
                assertEquals(100, saved.getTotalAmount());
                plans.get(i).people().forEach(x -> checkBalance(x,50));
            }
            return null;
        });
        System.out.println("LAB branch: rooms=2 reservations=2 balances=50,50,50,50");
    }
}
