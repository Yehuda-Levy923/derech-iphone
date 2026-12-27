package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Current positions of buses nationwide, matched to the timetable.
 *
 * <p>Positions come from the Ministry of Transport's SIRI feed, republished every minute by
 * Hasadna's Open Bus project. Arrival predictions come from the Ministry through curlbus.app.
 */
final class LiveFeed implements Planner.LiveTrips {
    static final int MAX_AGE_SECONDS = 600;

    private static Timetable cachedTimetable;
    private static Map<Integer, List<Integer>> cachedLines;

    final long snapshotAt;
    final List<Bus> buses;
    private final Map<Integer, Planner.LiveTrip[]> tripsByLine = new HashMap<>();
    // Trip and day to index in {@code buses}.
    private final LongIntMap busByTrip = new LongIntMap(8192);
    int matchedCount;

    private int[] reportingShare;

    static final class Bus {
        // GTFS route id.
        int routeNumber;
        // Scheduled departure from the first stop.
        long originDeparture;
        long reportedAt;
        double lat;
        double lon;
        int bearing = -1;
        int speed = -1;
        // Metres since the first stop, or -1 if unknown.
        int metresDriven = -1;
        int nextStopOrder;
        String plate;
        // Set once the bus is matched to a trip.
        int line = -1;
        int trip;
        int day;
        int delay;
        int passed;
    }

    static List<Bus> parse(InputStream json, long now) throws IOException {
        int[] size = new int[1];
        byte[] bytes = PositionsParser.readAll(json, size);
        try {
            return PositionsParser.parse(bytes, size[0], now);
        } catch (IOException e) {
            // The layout may have changed, so try the slower general parser.
            return parseLeniently(new ByteArrayInputStream(bytes, 0, size[0]), now);
        }
    }

    /** Slower than {@link PositionsParser}, but accepts any layout. */
    static List<Bus> parseLeniently(InputStream json, long now) throws IOException {
        List<Bus> buses = new ArrayList<>(7000);
        Object remainder = new JsonReader(json).forEachItem("MonitoredStopVisit", visit -> {
            Bus bus = busOn(visit, now);
            if (bus != null) {
                buses.add(bus);
            }
        });
        if (JsonReader.path(remainder, "Siri", "ServiceDelivery") == null) {
            throw new IOException("not a live feed");
        }
        return buses;
    }

    private static Bus busOn(Object visit, long now) {
        Object journey = JsonReader.path(visit, "MonitoredVehicleJourney");
        Bus bus = new Bus();
        bus.routeNumber = JsonReader.integer(journey, -1, "LineRef");
        bus.originDeparture = JsonReader.timestamp(JsonReader.string(journey, "OriginAimedDepartureTime"));
        bus.reportedAt = JsonReader.timestamp(JsonReader.string(visit, "RecordedAtTime"));
        if (bus.routeNumber < 0
                || bus.originDeparture == 0
                || bus.reportedAt == 0
                || now - bus.reportedAt > MAX_AGE_SECONDS
                || bus.reportedAt - now > 300) {
            return null;
        }
        bus.lat = JsonReader.decimal(journey, 0, "VehicleLocation", "Latitude");
        bus.lon = JsonReader.decimal(journey, 0, "VehicleLocation", "Longitude");
        bus.bearing = JsonReader.integer(journey, -1, "Bearing");
        bus.speed = JsonReader.integer(journey, -1, "Velocity");
        bus.plate = JsonReader.string(journey, "VehicleRef");
        bus.nextStopOrder = JsonReader.integer(journey, 0, "MonitoredCall", "Order");
        // Despite its name, this is the distance from the start of the trip. After the first stop, 0 means
        // unknown.
        bus.metresDriven =
                metresDriven(JsonReader.integer(journey, -1, "MonitoredCall", "DistanceFromStop"), bus.nextStopOrder);
        return bus;
    }

    static int metresDriven(int reported, int order) {
        return reported > 0 || (reported == 0 && order <= 1) ? reported : -1;
    }

    LiveFeed(Timetable timetable, List<Bus> allBuses, long minute, long now) {
        this.snapshotAt = minute;
        buses = allBuses;
        Map<Integer, List<Integer>> lines = linesByRoute(timetable);
        // If a bus is listed twice, the newest report wins.
        Collections.sort(
                allBuses, (a, bus) -> a.reportedAt > bus.reportedAt ? -1 : a.reportedAt < bus.reportedAt ? 1 : 0);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < allBuses.size(); i++) {
                Bus b = allBuses.get(i);
                if (b.line >= 0) {
                    continue;
                }
                long[] match = matchDeparture(
                        timetable,
                        lines.get(b.routeNumber),
                        b.originDeparture,
                        pass == 0 ? 59 : 900,
                        pass == 0 ? null : busByTrip);
                if (match == null) {
                    continue;
                }
                long key = tripKey((int) match[1], (int) match[2]);
                if (busByTrip.get(key) >= 0) {
                    continue;
                }
                b.line = (int) match[0];
                b.trip = (int) match[1];
                b.day = (int) match[2];
                if (!locate(timetable, b, now)) {
                    b.line = -1;
                    continue;
                }
                busByTrip.put(key, i);
                matchedCount++;
            }
        }
        Map<Integer, List<Planner.LiveTrip>> grouped = new HashMap<>();
        for (Bus bus : allBuses) {
            if (bus.line < 0) {
                continue;
            }
            Planner.LiveTrip liveTrip = new Planner.LiveTrip();
            liveTrip.trip = bus.trip;
            liveTrip.day = bus.day;
            liveTrip.delay = bus.delay;
            liveTrip.lastPassed = bus.passed;
            List<Planner.LiveTrip> onLine = grouped.get(bus.line);
            if (onLine == null) {
                onLine = new ArrayList<>();
                grouped.put(bus.line, onLine);
            }
            onLine.add(liveTrip);
        }
        for (Map.Entry<Integer, List<Planner.LiveTrip>> entry : grouped.entrySet()) {
            tripsByLine.put(entry.getKey(), entry.getValue().toArray(new Planner.LiveTrip[0]));
        }
    }

    static long tripKey(int trip, int day) {
        return (long) day << 32 | trip;
    }

    @Override
    public Planner.LiveTrip[] forLine(int line) {
        return tripsByLine.get(line);
    }

    Bus busOn(int trip, int day) {
        int index = busByTrip.get(tripKey(trip, day));
        return index < 0 ? null : buses.get(index);
    }

    /**
     * Percentage of an operator's scheduled buses that are in the feed, or -1 if there are too few
     * to tell.
     */
    synchronized int reportingShare(Timetable timetable, int agency) {
        if (reportingShare == null) {
            int[] due = new int[timetable.agencyId.length];
            int[] seen = new int[due.length];
            int today = IsraelTime.dayOf(snapshotAt);
            for (int day = today - 1; day <= today; day++) {
                int bit = day - timetable.baseDay;
                int secondOfDay = (int) (snapshotAt - IsraelTime.midnight(day));
                if (bit < 0 || bit > 62) {
                    continue;
                }
                for (int line = 0; line < timetable.lineCount(); line++) {
                    int route = timetable.routeOf(line);
                    int last = timetable.patternLength(timetable.linePattern[line]) - 1;
                    if (timetable.routeType[route] != 3 || (timetable.lineDays[line] >>> bit & 1) == 0) {
                        continue;
                    }
                    for (int trip = timetable.lineStart[line];
                            trip < timetable.lineStart[line + 1] && timetable.tripStart[trip] + 300 < secondOfDay;
                            trip++) {
                        if ((timetable.tripDays[trip] >>> bit & 1) == 0
                                || timetable.arrival(trip, last) - 120 < secondOfDay) {
                            continue;
                        }
                        due[timetable.routeAgency[route]]++;
                        if (busByTrip.get(tripKey(trip, day)) >= 0) {
                            seen[timetable.routeAgency[route]]++;
                        }
                    }
                }
            }
            for (int i = 0; i < due.length; i++) {
                due[i] = due[i] < 8 ? -1 : seen[i] * 100 / due[i];
            }
            reportingShare = due;
        }
        return reportingShare[agency];
    }

    static synchronized Map<Integer, List<Integer>> linesByRoute(Timetable timetable) {
        if (cachedTimetable == timetable) {
            return cachedLines;
        }
        Map<Integer, List<Integer>> byRoute = new HashMap<>();
        for (int line = 0; line < timetable.lineCount(); line++) {
            int number = timetable.routeNumber[timetable.routeOf(line)];
            List<Integer> onRoute = byRoute.get(number);
            if (onRoute == null) {
                onRoute = new ArrayList<>();
                byRoute.put(number, onRoute);
            }
            onRoute.add(line);
        }
        cachedTimetable = timetable;
        cachedLines = byRoute;
        return byRoute;
    }

    /** Finds the departure closest to the given time and returns {line, trip, day}, or null. */
    static long[] matchDeparture(Timetable timetable, List<Integer> lines, long origin, int within, LongIntMap taken) {
        if (lines == null) {
            return null;
        }
        long[] best = null;
        long bestGap = within + 1;
        int today = IsraelTime.dayOf(origin);
        for (int day = today - 1; day <= today; day++) {
            int start = (int) (origin - IsraelTime.midnight(day));
            for (int line : lines) {
                int first = timetable.lineStart[line];
                int end = timetable.lineStart[line + 1];
                int lo = first;
                int hi = end;
                while (lo < hi) {
                    int middle = (lo + hi) >>> 1;
                    if (timetable.tripStart[middle] >= start - within) {
                        hi = middle;
                    } else {
                        lo = middle + 1;
                    }
                }
                for (int trip = lo; trip < end && timetable.tripStart[trip] <= start + within; trip++) {
                    long difference = Math.abs(timetable.tripStart[trip] - start);
                    if (difference >= bestGap || !timetable.runsOn(trip, day)) {
                        continue;
                    }
                    if (taken != null && taken.get(tripKey(trip, day)) >= 0) {
                        continue;
                    }
                    bestGap = difference;
                    best = new long[] {line, trip, day};
                }
            }
        }
        return best;
    }

    /** Works out the delay from how far along its route the bus is. */
    static boolean locate(Timetable timetable, Bus bus, long now) {
        int pattern = timetable.linePattern[bus.line];
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        long midnight = IsraelTime.midnight(bus.day);
        long start = midnight + timetable.departure(bus.trip, 0);
        int metres = bus.metresDriven;
        if (metres < 0) {
            metres = bus.lat != 0 ? metresAlongRoute(timetable, pattern, bus) : -1;
        }
        if (metres < 0) {
            return false;
        }
        int total = timetable.patternDistance[patternOffset + length - 1];
        if (metres > total + 2000) {
            return false;
        }
        if (metres <= 60) {
            // At the first stop: on time until its departure, and late by however long it stays after that.
            bus.passed = -1;
            bus.delay = (int) Math.max(0, Math.max(bus.reportedAt, Math.min(now, bus.reportedAt + 90)) - start);
            return true;
        }
        int position = 0;
        while (position + 1 < length && timetable.patternDistance[patternOffset + position + 1] <= metres) {
            position++;
        }
        double scheduled;
        if (position + 1 >= length) {
            scheduled = timetable.arrival(bus.trip, length - 1);
            bus.passed = length - 1;
        } else {
            int here = timetable.patternDistance[patternOffset + position];
            int next = timetable.patternDistance[patternOffset + position + 1];
            double fraction = next > here ? (double) (metres - here) / (next - here) : 0;
            scheduled = timetable.departure(bus.trip, position)
                    + fraction * (timetable.arrival(bus.trip, position + 1) - timetable.departure(bus.trip, position));
            // A bus standing at a stop can still be caught.
            bus.passed = metres - here <= 30 && position > 0 ? position - 1 : position;
        }
        bus.delay = (int) (bus.reportedAt - midnight - Math.round(scheduled));
        // The bus hasn't reached its next stop, so its arrival there can't be in the past.
        if (bus.passed + 1 < length) {
            long nextArrival = midnight + timetable.arrival(bus.trip, bus.passed + 1) + bus.delay;
            if (nextArrival < now) {
                bus.delay += (int) (now - nextArrival);
            }
        }
        return bus.delay > -1800 && bus.delay < 4 * 3600;
    }

    /** Projects the bus onto its route. Returns -1 if it is nowhere near it. */
    private static int metresAlongRoute(Timetable timetable, int pattern, Bus bus) {
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        int x = Timetable.toX(bus.lon);
        int y = Timetable.toY(bus.lat);
        int metres = -1;
        double best = 1500.0 * 1500.0;
        for (int i = 0; i + 1 < length; i++) {
            int from = timetable.patternStop[patternOffset + i];
            int to = timetable.patternStop[patternOffset + i + 1];
            double dx = timetable.stopX[to] - timetable.stopX[from];
            double dy = timetable.stopY[to] - timetable.stopY[from];
            double lengthSquared = dx * dx + dy * dy;
            double along = lengthSquared == 0
                    ? 0
                    : Math.max(
                            0,
                            Math.min(
                                    1,
                                    ((x - timetable.stopX[from]) * dx + (y - timetable.stopY[from]) * dy)
                                            / lengthSquared));
            double offX = timetable.stopX[from] + along * dx - x;
            double offY = timetable.stopY[from] + along * dy - y;
            double distance = offX * offX + offY * offY;
            if (distance < best) {
                best = distance;
                metres = (int) (timetable.patternDistance[patternOffset + i]
                        + along
                                * (timetable.patternDistance[patternOffset + i + 1]
                                        - timetable.patternDistance[patternOffset + i]));
            }
        }
        return metres;
    }

    static final class Eta {
        int stopCode;
        int routeNumber;
        long originDeparture;
        long arrival;
        long predictedAt;
    }

    static List<Eta> parseArrivals(InputStream json, long now) throws IOException {
        Object answer = new JsonReader(json).value();
        Object visits = JsonReader.path(answer, "visits");
        if (!(visits instanceof Map)) {
            Object error = JsonReader.path(answer, "errors");
            throw new IOException(error == null ? "no arrivals in the answer" : String.valueOf(error));
        }
        List<Eta> arrivals = new ArrayList<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) visits).entrySet()) {
            if (!(entry.getValue() instanceof List)) {
                continue;
            }
            int code;
            try {
                code = Integer.parseInt(String.valueOf(entry.getKey()).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            for (Object visit : (List<?>) entry.getValue()) {
                Eta arrival = new Eta();
                arrival.stopCode = code;
                arrival.routeNumber = JsonReader.integer(visit, -1, "route_id");
                arrival.originDeparture = JsonReader.timestamp(JsonReader.string(visit, "departed"));
                arrival.arrival = JsonReader.timestamp(JsonReader.string(visit, "eta"));
                arrival.predictedAt = JsonReader.timestamp(JsonReader.string(visit, "timestamp"));
                // Old predictions are left over from buses that stopped reporting.
                if (arrival.routeNumber < 0
                        || arrival.arrival == 0
                        || arrival.predictedAt == 0
                        || now - arrival.predictedAt > MAX_AGE_SECONDS
                        || arrival.arrival < now - 60) {
                    continue;
                }
                arrivals.add(arrival);
            }
        }
        return arrivals;
    }

    /**
     * Combines the feed with arrival predictions, which also cover buses that haven't departed yet.
     */
    static Planner.LiveTrips withArrivals(Timetable timetable, LiveFeed base, List<Eta> etas) {
        Map<Integer, List<Planner.LiveTrip>> corrected = new HashMap<>();
        Map<Integer, List<Integer>> lines = linesByRoute(timetable);
        Map<Long, Integer> firstStop = new HashMap<>();
        for (Eta arrival : etas) {
            if (arrival.originDeparture == 0) {
                continue;
            }
            long[] match =
                    matchDeparture(timetable, lines.get(arrival.routeNumber), arrival.originDeparture, 300, null);
            if (match == null) {
                continue;
            }
            int line = (int) match[0];
            int trip = (int) match[1];
            int day = (int) match[2];
            int pattern = timetable.linePattern[line];
            int position = -1;
            for (int i = 0; i < timetable.patternLength(pattern); i++) {
                if (timetable.stopCode[timetable.stopAt(pattern, i)] == arrival.stopCode) {
                    position = i;
                    break;
                }
            }
            if (position < 0) {
                continue;
            }
            Bus bus = base == null ? null : base.busOn(trip, day);
            if (bus != null && bus.passed >= position) {
                continue;
            }
            Integer earlier = firstStop.get(tripKey(trip, day));
            if (earlier != null && earlier <= position) {
                // The stop closest to the bus has the best prediction.
                continue;
            }
            firstStop.put(tripKey(trip, day), position);
            Planner.LiveTrip liveTrip = new Planner.LiveTrip();
            liveTrip.trip = trip;
            liveTrip.day = day;
            liveTrip.lastPassed = bus == null ? -1 : bus.passed;
            liveTrip.delay = (int) (arrival.arrival - IsraelTime.midnight(day) - timetable.arrival(trip, position));
            List<Planner.LiveTrip> onLine = corrected.get(line);
            if (onLine == null) {
                onLine = new ArrayList<>();
                Planner.LiveTrip[] reported = base == null ? null : base.forLine(line);
                if (reported != null) {
                    for (Planner.LiveTrip reportedTrip : reported) {
                        onLine.add(reportedTrip);
                    }
                }
                corrected.put(line, onLine);
            }
            for (int i = onLine.size() - 1; i >= 0; i--) {
                if (onLine.get(i).trip == trip && onLine.get(i).day == day) {
                    onLine.remove(i);
                }
            }
            onLine.add(liveTrip);
        }
        Map<Integer, Planner.LiveTrip[]> merged = new HashMap<>();
        for (Map.Entry<Integer, List<Planner.LiveTrip>> entry : corrected.entrySet()) {
            merged.put(entry.getKey(), entry.getValue().toArray(new Planner.LiveTrip[0]));
        }
        return line -> {
            Planner.LiveTrip[] tripsOnLine = merged.get(line);
            return tripsOnLine != null ? tripsOnLine : base == null ? null : base.forLine(line);
        };
    }

    static Map<Long, Long> arrivalsByTrip(Timetable timetable, List<Eta> arrivals, int stopCode) {
        Map<Long, Long> byTrip = new HashMap<>();
        Map<Integer, List<Integer>> lines = linesByRoute(timetable);
        for (Eta arrival : arrivals) {
            if (arrival.stopCode != stopCode || arrival.originDeparture == 0) {
                continue;
            }
            long[] match =
                    matchDeparture(timetable, lines.get(arrival.routeNumber), arrival.originDeparture, 300, null);
            if (match != null) {
                byTrip.put(tripKey((int) match[1], (int) match[2]), arrival.arrival);
            }
        }
        return byTrip;
    }
}
