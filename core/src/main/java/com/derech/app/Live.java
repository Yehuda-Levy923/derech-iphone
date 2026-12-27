package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.brotli.dec.BrotliInputStream;

/** The latest bus positions and arrival predictions. The page downloads them and passes them on. */
final class Live {
    private static final int POSITIONS_KEPT_SECONDS = 360;
    private static final int ARRIVALS_KEPT_SECONDS = 120;
    private static final int LEARN_EVERY_SECONDS = 600;

    static Fares fares = new Fares();
    static UsualDelays usualDelays = new UsualDelays();
    static boolean learning = true;
    // Why there are no live times, or null.
    static String problem;

    // Lets tests pretend it is another time.
    static long clockOffset;

    private static LiveFeed feed;
    private static long lastLearnedAt;
    private static final Map<Integer, StopArrivals> ARRIVALS = new HashMap<>();

    private static final class StopArrivals {
        long fetchedAt;
        final List<LiveFeed.Eta> etas = new ArrayList<>();
    }

    static long now() {
        return System.currentTimeMillis() / 1000 + clockOffset;
    }

    static void reset() {
        feed = null;
        ARRIVALS.clear();
        problem = null;
    }

    /**
     * Reads a snapshot of every bus in the country.
     *
     * @param id its time in UTC, such as "2026/12/27/10/29"
     */
    static void usePositions(Timetable timetable, String id, byte[] compressed) throws IOException {
        long snapshotAt = JsonReader.timestamp(
                id.substring(0, 10).replace('/', '-') + "T" + id.substring(11).replace('/', ':') + ":00Z");
        BrotliInputStream json = new BrotliInputStream(new ByteArrayInputStream(compressed), 1 << 16);
        List<LiveFeed.Bus> buses;
        try {
            buses = LiveFeed.parse(json, now());
        } finally {
            json.close();
        }
        feed = new LiveFeed(timetable, buses, snapshotAt, now());
        // Samples are at least ten minutes apart so that one slow bus isn't counted every minute.
        if (learning && Math.abs(snapshotAt - lastLearnedAt) >= LEARN_EVERY_SECONDS) {
            lastLearnedAt = snapshotAt;
            usualDelays.learn(timetable, feed);
        }
    }

    /** The positions, or null if they are too old to use. */
    static LiveFeed feed() {
        return feed != null && now() - feed.snapshotAt < POSITIONS_KEPT_SECONDS ? feed : null;
    }

    static void useArrivals(List<Integer> codes, byte[] json) throws IOException {
        long now = now();
        List<LiveFeed.Eta> etas = LiveFeed.parseArrivals(new ByteArrayInputStream(json), now);
        for (int code : codes) {
            StopArrivals entry = new StopArrivals();
            entry.fetchedAt = now;
            for (LiveFeed.Eta eta : etas) {
                if (eta.stopCode == code) {
                    entry.etas.add(eta);
                }
            }
            ARRIVALS.put(code, entry);
        }
    }

    /** Every prediction that is still fresh. */
    static List<LiveFeed.Eta> arrivals() {
        List<LiveFeed.Eta> etas = new ArrayList<>();
        for (StopArrivals entry : ARRIVALS.values()) {
            if (now() - entry.fetchedAt < ARRIVALS_KEPT_SECONDS) {
                etas.addAll(entry.etas);
            }
        }
        return etas;
    }

    /** Predicted arrivals at one stop by {@link LiveFeed#tripKey}, or null. */
    static Map<Long, Long> arrivalsAt(Timetable timetable, int stop) {
        StopArrivals entry = ARRIVALS.get(timetable.stopCode[stop]);
        return entry == null || now() - entry.fetchedAt >= ARRIVALS_KEPT_SECONDS || entry.etas.isEmpty()
                ? null
                : LiveFeed.arrivalsByTrip(timetable, entry.etas, timetable.stopCode[stop]);
    }

    /** Positions corrected by predictions, for route searches. */
    static Planner.LiveTrips trips(Timetable timetable) {
        List<LiveFeed.Eta> etas = arrivals();
        return etas.isEmpty() ? feed() : LiveFeed.withArrivals(timetable, feed(), etas);
    }
}
