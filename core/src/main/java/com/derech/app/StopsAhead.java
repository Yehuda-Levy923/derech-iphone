package com.derech.app;

/** The stops where the rider of a bus can still get off, and when it gets there. */
final class StopsAhead {
    final int[] stops;
    final long[] times;
    private final int[] positions;
    private final Trip.Leg bus;
    private final boolean isLive;
    private final int delay;

    private StopsAhead(Trip.Leg bus, boolean isLive, int delay, int[] stops, int[] positions, long[] times) {
        this.bus = bus;
        this.isLive = isLive;
        this.delay = delay;
        this.stops = stops;
        this.positions = positions;
        this.times = times;
    }

    /** Returns null if the bus doesn't stop any more. */
    static StopsAhead of(Timetable timetable, Trip.Leg bus, LegTracker.LegTimes busTimes, long now) {
        int pattern = timetable.linePattern[bus.line];
        int length = timetable.patternLength(pattern);
        int delay = busTimes.live && busTimes.bus != null ? busTimes.bus.delay : busTimes.delay;
        long midnight = IsraelTime.midnight(bus.day);
        IntList stops = new IntList(32);
        IntList positions = new IntList(32);
        int next = Math.max(bus.board + 1, busTimes.bus == null ? 0 : busTimes.bus.passed + 1);
        for (int k = next; k < length; k++) {
            if ((timetable.patternFlags[timetable.patternStart[pattern] + k] & Timetable.DROPOFF) == 0
                    || midnight + timetable.arrival(bus.trip, k) + delay < now - 60) {
                continue;
            }
            stops.add(timetable.stopAt(pattern, k));
            positions.add(k);
        }
        if (stops.size == 0) {
            return null;
        }
        long[] times = new long[stops.size];
        for (int k = 0; k < times.length; k++) {
            times[k] = Math.max(now, midnight + timetable.arrival(bus.trip, positions.items[k]) + delay);
        }
        return new StopsAhead(bus, busTimes.live, delay, stops.trim(), positions.trim(), times);
    }

    /** Puts the bus in front of a trip that goes on from one of these stops. */
    void addBusTo(Trip onward) {
        int chosen = 0;
        while (chosen < stops.length - 1 && (stops[chosen] != onward.startStop || times[chosen] != onward.startTime)) {
            chosen++;
        }
        Trip.Leg leg = new Trip.Leg();
        leg.line = bus.line;
        leg.trip = bus.trip;
        leg.day = bus.day;
        leg.board = bus.board;
        leg.alight = positions[chosen];
        leg.delay = delay;
        leg.live = isLive;
        leg.fromStop = bus.fromStop;
        leg.toStop = onward.startStop;
        leg.from = bus.from;
        leg.to = onward.startTime;
        onward.legs.add(0, leg);
        onward.startStop = -1;
    }
}
