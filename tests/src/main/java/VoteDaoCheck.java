import checks.TestDatabase;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkvotes.VoteDao;
import de.lovinoes.velocitynetworkvotes.VoteDao.Kind;
import de.lovinoes.velocitynetworkvotes.VoteDao.Reward;
import de.lovinoes.velocitynetworkvotes.VoteDao.Rules;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stored;
import de.lovinoes.velocitynetworkvotes.VoteDao.Top;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** What a vote changes: the 11 hours, streaks over days and a clock change, the party, the rewards. */
public final class VoteDaoCheck {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final long HOUR = 3_600_000;
    private static final Rules PLAIN = new Rules(11 * HOUR, true, 0, List.of());

    public static void main(String[] args) throws Exception {
        UUID steve = UUID.randomUUID();
        UUID alex = UUID.randomUUID();
        try (DatabaseManager database = TestDatabase.open(Path.of(args[0]))) {
            VoteDao dao = new VoteDao(database, "network_vote_", BERLIN);

            System.out.println("== votes and streaks");
            Fakes.expect("nobody yet", dao.stats(List.of(steve), at(3, 27, 23)).join().size(), 0);
            Fakes.expect("counts", dao.store(steve, "Steve", "a", at(3, 27, 23), PLAIN).join(), new Stored(true, false));
            Fakes.expect("the same site an hour later does not",
                    dao.store(steve, "Steve", "a", at(3, 28, 0), PLAIN).join().counted(), false);
            Fakes.expect("another site does", dao.store(steve, "Steve", "b", at(3, 28, 0), PLAIN).join().counted(), true);
            Fakes.expect("two days in a row, over midnight", stats(dao, steve, at(3, 28, 1)), new Stats(2, 2, 2, true));
            Fakes.expect("still alive the next day", stats(dao, steve, at(3, 29, 23)), new Stats(2, 2, 2, false));
            // 2026-03-29 has only 23 hours in Berlin.
            dao.store(steve, "Steve", "a", at(3, 29, 0), PLAIN).join();
            dao.store(steve, "Steve", "a", at(3, 30, 0), PLAIN).join();
            Fakes.expect("a day with 23 hours is a day", stats(dao, steve, at(3, 30, 1)).streak(), 4);
            Fakes.expect("over after a missed day", stats(dao, steve, at(4, 1, 0)), new Stats(4, 0, 0, false));
            dao.store(steve, "SteveNew", "a", at(4, 1, 0), PLAIN).join();
            Fakes.expect("and starts again", stats(dao, steve, at(4, 1, 0)), new Stats(5, 1, 1, true));
            Fakes.expect("exactly 11 hours later is late enough",
                    dao.store(steve, "SteveNew", "a", at(4, 1, 11), PLAIN).join().counted(), true);

            System.out.println("== top");
            dao.store(alex, "Alex", "a", at(4, 1, 1), PLAIN).join();
            Fakes.expect("this month, by the newest name", dao.top(10, at(4, 2, 0)).join(),
                    List.of(new Top("SteveNew", 2), new Top("Alex", 1)));
            Fakes.expect("no more than asked for", dao.top(1, at(4, 2, 0)).join().size(), 1);
            Fakes.expect("empty in a new month", dao.top(10, at(5, 1, 0)).join(), List.of());

            System.out.println("== rewards");
            List<Reward> open = dao.openRewards(List.of(steve)).join();
            Fakes.expect("one per vote, and one for the first vote of each day",
                    open.stream().map(reward -> reward.kind() + " " + reward.amount()).toList(),
                    List.of("VOTE 1", "STREAK 1", "VOTE 1", "STREAK 2", "VOTE 1", "STREAK 3", "VOTE 1", "STREAK 4",
                            "VOTE 1", "STREAK 1", "VOTE 1"));
            Fakes.expect("each has its own number", open.stream().map(Reward::id).distinct().count(), (long) open.size());
            dao.rewardPaid(open.getFirst().id(), alex).join();
            Fakes.expect("nobody can confirm someone else's", dao.openRewards(List.of(steve)).join().size(), open.size());
            dao.rewardPaid(open.getFirst().id(), steve).join();
            Fakes.expect("a paid one is gone", dao.openRewards(List.of(steve)).join(), open.subList(1, open.size()));

            System.out.println("== vote party");
            Rules party = new Rules(0, false, 3, List.of(steve, alex));
            List<UUID> both = List.of(steve, alex);
            dao.openRewards(both).join().forEach(reward -> dao.rewardPaid(reward.id(), reward.player()).join());
            dao.store(steve, "Steve", "a", at(4, 5, 0), party).join();
            dao.store(steve, "Steve", "a", at(4, 5, 0), party).join();
            Fakes.expect("two of three", dao.partyVotes().join(), 2);
            Fakes.expect("the third starts it", dao.store(steve, "Steve", "a", at(4, 5, 0), party).join(), new Stored(true, true));
            Fakes.expect("and the count is back to nothing", dao.partyVotes().join(), 0);
            Fakes.expect("everyone online gets one, also who did not vote", dao.openRewards(both).join().stream()
                    .filter(reward -> reward.kind() == Kind.PARTY).map(Reward::player).collect(Collectors.toSet()),
                    java.util.Set.of(steve, alex));
            Fakes.expect("no streak reward with streaks off", dao.openRewards(both).join().stream()
                    .anyMatch(reward -> reward.kind() == Kind.STREAK), false);

            System.out.println("== nothing half stored");
            List<Reward> before = dao.openRewards(both).join();
            String failure = "";
            try {
                // No list of who is online: fails at the party, after everything else was written.
                dao.store(alex, "Alex", "c", at(4, 6, 0), new Rules(0, true, 1, null)).join();
            } catch (RuntimeException e) {
                failure = "failed";
            }
            Fakes.expect("a vote that cannot be stored fails", failure, "failed");
            Fakes.expect("and leaves nothing behind", dao.openRewards(both).join(), before);
            Fakes.expect("not even in the count", stats(dao, alex, at(4, 6, 0)).total(), 1);

            System.out.println("== the clock is put back");
            Rules any = new Rules(0, false, 0, List.of());
            dao.store(alex, "Alex", "d", at(6, 1, 12), any).join();
            long paid = dao.openRewards(List.of(alex)).join().getLast().id();
            VoteDao restarted = new VoteDao(database, "network_vote_", BERLIN);
            restarted.store(alex, "Alex", "d", at(6, 1, 11), any).join();
            Fakes.expect("rewards still get higher numbers, or the server would take them for paid",
                    restarted.openRewards(List.of(alex)).join().getLast().id() > paid, true);

            System.out.println("== many players");
            List<UUID> crowd = new ArrayList<>(IntStream.range(0, 1200).mapToObj(i -> UUID.randomUUID()).toList());
            crowd.add(steve);
            Fakes.expect("asked for in parts", dao.stats(crowd, at(4, 5, 0)).join().keySet(), java.util.Set.of(steve));
        }
        Fakes.finish();
    }

    private static Stats stats(VoteDao dao, UUID player, long now) {
        return dao.stats(List.of(player), now).join().get(player);
    }

    private static long at(int month, int day, int hour) {
        return LocalDateTime.of(2026, month, day, hour, 30).atZone(BERLIN).toInstant().toEpochMilli();
    }

    private VoteDaoCheck() {
    }
}
