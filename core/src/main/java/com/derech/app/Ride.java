package com.derech.app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Follows a ride: works out where the rider is in the trip, and what is worth an alert. */
final class Ride {
    // How long after its arrival time a ride is dropped.
    private static final long OVERDUE_SECONDS = 5400;
    private static final int MEASURE_EVERY_SECONDS = 180;

    static Ride current;

    private final Timetable timetable;
    private Trip trip;
    private String destination;
    private double[] ends;
    private boolean joinedOnBoard;
    private boolean over;
    private boolean arrived;

    private int leg;
    private boolean riding;
    private boolean confirmedOnBoard;
    private boolean connectionMissed;
    private long reroutedAt;
    private RideGuide guide;
    private RideStep.RideSteps steps;
    private List<PastRide> pastRides = new ArrayList<>();
    private PastRide currentRide;

    private Tremp.Offer trempOffer;
    private long trempCheckedAt;

    // When delays were last assessed, and when they last changed.
    private DelayImpact impact;
    private DelayImpact lastWarning;
    private long impactCheckedAt;
    private long lastMovedAt;
    private long estimatedDelayAt;

    private final Set<String> alertsGiven = new HashSet<>();
    private Json alerts = Json.array();

    // The phone's position: latitude and longitude, or null if it isn't recent.
    private double[] here;
    private double speed = -1;
    private float bearing = -1;
    private boolean hasLocation;
    private long measuredAt;

    private Ride(Timetable timetable, Trip trip, String destination, double[] ends) {
        this.timetable = timetable;
        this.trip = trip;
        this.destination = destination;
        this.ends = ends;
    }

    static void start(Timetable timetable, TripViews.Open open, boolean onBoard) {
        Ride ride = new Ride(timetable, open.trip, open.name, open.ends);
        ride.joinedOnBoard = onBoard;
        ride.riding = onBoard;
        ride.useNewWalks();
        if (!onBoard) {
            ride.skipFinished(false);
        }
        current = ride;
    }

    /** Starts at the first ride that isn't over yet. */
    private void skipFinished(boolean record) {
        List<Trip.Leg> rides = trip.rides();
        while (leg < rides.size() - 1
                && RideGuide.legTimes(timetable, rides.get(leg), Live.feed(), null).to < Live.now()) {
            if (record) {
                advance(0);
            } else {
                leg++;
            }
            riding = confirmedOnBoard = false;
        }
    }

    /** The ride as text, to pick it up again after the app was closed. */
    String save() {
        StringBuilder text = new StringBuilder();
        text.append(leg)
                .append(' ')
                .append(riding ? 1 : 0)
                .append(' ')
                .append(confirmedOnBoard ? 1 : 0)
                .append(' ')
                .append(trip.startStop < 0 ? -1 : timetable.stopCode[trip.startStop])
                .append(' ')
                .append(trip.startTime)
                .append(' ')
                .append(leg < trip.rides().size() ? trip.rides().get(leg).delay : 0)
                .append(' ');
        for (String alert : alertsGiven) {
            text.append(alert).append(',');
        }
        text.append('\n').append(TripCodec.encode(timetable, trip, destination, ends).trim());
        for (int i = 0; i <= pastRides.size(); i++) {
            PastRide past = i < pastRides.size() ? pastRides.get(i) : currentRide;
            if (past == null) {
                continue;
            }
            Trip one = new Trip();
            one.legs.add(past.leg);
            text.append('\f')
                    .append(i < pastRides.size() ? 'p' : 'a')
                    .append(past.boardedAt)
                    .append(' ')
                    .append(past.leftAt)
                    .append(' ')
                    .append(past.boardDelay)
                    .append(' ')
                    .append(past.leaveDelay)
                    .append(' ')
                    .append(past.live ? 1 : 0)
                    .append('\n')
                    .append(TripCodec.encode(timetable, one, "", ends).trim());
        }
        return text.toString();
    }

    /** Picks up a saved ride. Returns false if it is over or no longer in the timetable. */
    static boolean restore(Timetable timetable, String text) {
        String[] blocks = text.split("\f");
        int cut = blocks[0].indexOf('\n');
        TripCodec.SavedTrip saved = cut < 0 ? null : TripCodec.decode(timetable, blocks[0].substring(cut + 1));
        if (saved == null || saved.trip.arrival() + OVERDUE_SECONDS < Live.now()) {
            return false;
        }
        Ride ride = new Ride(timetable, saved.trip, saved.name, saved.ends);
        ride.restorePastRides(blocks);
        ride.restoreProgress(blocks[0].substring(0, cut).split(" ", 7));
        ride.skipFinished(true);
        List<Trip.Leg> rides = ride.trip.rides();
        if (ride.leg < rides.size()
                && !ride.riding
                && Live.now()
                        > RideGuide.legTimes(timetable, rides.get(ride.leg), Live.feed(), null).from + 120) {
            ride.riding = true;
        }
        current = ride;
        return true;
    }

    private void restoreProgress(String[] fields) {
        if (fields.length != 7) {
            return;
        }
        leg = Math.min(Integer.parseInt(fields[0]), trip.rides().size());
        riding = fields[1].equals("1");
        confirmedOnBoard = fields[2].equals("1");
        int startCode = Integer.parseInt(fields[3]);
        for (int stop = 0; startCode >= 0 && stop < timetable.stopCount(); stop++) {
            if (timetable.stopCode[stop] == startCode) {
                trip.startStop = stop;
                trip.startTime = Long.parseLong(fields[4]);
                break;
            }
        }
        if (leg < trip.rides().size()) {
            trip.rides().get(leg).delay = Integer.parseInt(fields[5]);
        }
        for (String alert : fields[6].split(",")) {
            if (alert.length() > 0) {
                alertsGiven.add(alert);
            }
        }
    }

    private void restorePastRides(String[] blocks) {
        for (int i = 1; i < blocks.length; i++) {
            int cut = blocks[i].indexOf('\n');
            String[] numbers = blocks[i].substring(1, cut).split(" ");
            TripCodec.SavedTrip saved = TripCodec.decode(timetable, "\n" + blocks[i].substring(cut + 1));
            if (saved == null || saved.trip.rideCount() == 0) {
                continue;
            }
            PastRide past = new PastRide();
            past.leg = saved.trip.rides().get(0);
            past.boardedAt = Long.parseLong(numbers[0]);
            past.leftAt = Long.parseLong(numbers[1]);
            past.boardDelay = Long.parseLong(numbers[2]);
            past.leaveDelay = Long.parseLong(numbers[3]);
            past.live = numbers[4].equals("1");
            if (blocks[i].charAt(0) == 'p') {
                pastRides.add(past);
            } else {
                currentRide = past;
            }
        }
    }

    /** Uses the phone's latest position, if there is one. */
    void locate(Args args) {
        double[] point = args.point("here");
        here = point;
        hasLocation = args.is("hasLocation");
        speed = args.decimal("speed", -1);
        bearing = (float) args.decimal("bearing", -1);
    }

    private boolean isMoving() {
        return here != null && speed > 4;
    }

    private void alert(String title, String text) {
        alerts.add(Json.object().put("title", title).put("text", text));
    }

    private LegTracker.LegTimes timesOf(Trip.Leg ride) {
        return RideGuide.legTimes(timetable, ride, Live.feed(), Live.arrivals());
    }

    void boarded() {
        riding = true;
    }

    void missed() {
        riding = false;
        currentRide = null;
        connectionMissed = true;
        reroutedAt = 0;
    }

    void left() {
        if (riding) {
            advance(Live.now());
            riding = false;
            confirmedOnBoard = false;
        }
    }

    void takeBetterWay() {
        if (impact != null && impact.better != null) {
            follow(impact.better, impact.start);
        }
    }

    private void recordBoarding(long now) {
        if (!riding || leg >= trip.rides().size()) {
            return;
        }
        Trip.Leg ride = trip.rides().get(leg);
        if (currentRide != null && currentRide.leg.trip == ride.trip && currentRide.leg.day == ride.day) {
            return;
        }
        PastRide boarded = new PastRide();
        boarded.leg = ride;
        LegTracker.LegTimes times = timesOf(ride);
        boarded.live = times.live;
        // When joining midway, the boarding time is unknown.
        boarded.boardedAt = joinedOnBoard && pastRides.isEmpty() && leg == 0
                ? 0
                : times.live || !hasLocation ? times.from : Math.min(now, Math.max(times.from, now - 120));
        boarded.boardDelay = boarded.boardedAt == 0
                ? 0
                : boarded.boardedAt - IsraelTime.midnight(ride.day) - timetable.departure(ride.trip, ride.board);
        currentRide = boarded;
    }

    /** Moves on to the next ride. */
    private void advance(long when) {
        List<Trip.Leg> rides = trip.rides();
        if (riding && leg < rides.size()) {
            recordBoarding(when == 0 ? rides.get(leg).to : when);
            PastRide finished = currentRide;
            finished.leg = rides.get(leg);
            finished.leftAt = when;
            finished.leaveDelay = when == 0
                    ? 0
                    : when
                            - IsraelTime.midnight(finished.leg.day)
                            - timetable.arrival(finished.leg.trip, finished.leg.alight);
            pastRides.add(finished);
        }
        currentRide = null;
        leg++;
        impact = null;
    }

    /**
     * Follows another trip from here on.
     *
     * @param start where it starts, or null if that is the bus the rider is on
     */
    private void follow(Trip replacement, double[] start) {
        trip = replacement;
        if (start != null) {
            ends = new double[] {start[0], start[1], ends[2], ends[3]};
        }
        leg = 0;
        impact = null;
        lastWarning = null;
        impactCheckedAt = 0;
        alertsGiven.clear();
        confirmedOnBoard = false;
        trempOffer = null;
        trempCheckedAt = 0;
        if (!trip.rides().isEmpty() && riding && trip.legs.get(0).walk) {
            riding = false;
        }
    }

    /** Stop codes whose predictions the ride needs next. */
    List<Integer> stopCodes() {
        List<Integer> codes = new ArrayList<>();
        List<Trip.Leg> rides = trip.rides();
        if (leg < rides.size()) {
            codes.add(timetable.stopCode[rides.get(leg).fromStop]);
            codes.add(timetable.stopCode[rides.get(leg).toStop]);
            for (int i = leg + 1; i < rides.size() && i < leg + 3; i++) {
                codes.add(timetable.stopCode[rides.get(i).fromStop]);
            }
        }
        return codes;
    }

    private void useNewWalks() {
        Footpaths.applyToTrip(timetable, Settings.options(), trip, ends);
    }

    /**
     * The places to measure the walks around: the destination, and where the rider sets out from.
     *
     * @param isLost whether to plan again from here straight away
     */
    List<double[]> placesToMeasure(boolean isLost) {
        List<double[]> places = new ArrayList<>();
        places.add(new double[] {ends[2], ends[3]});
        if (riding && !isLost || leg >= trip.rides().size()) {
            return places;
        }
        long now = Live.now();
        // On the planned walk, its length says enough, and the server isn't asked again at every step.
        boolean isOnTheWay = leg == 0 && (here == null || RideGuide.isOnPlannedWalk(timetable, trip, here, ends));
        boolean isLeftBehind = isLost || now > timesOf(trip.rides().get(leg)).from + 30;
        if (here != null && (isLeftBehind || leg == 0 && !isOnTheWay && trip.startStop < 0)) {
            // Someone who goes there by car passes a new place every time.
            if (isLost || DoorWalks.around(here) != null || Math.abs(now - measuredAt) >= MEASURE_EVERY_SECONDS) {
                measuredAt = DoorWalks.around(here) == null ? now : measuredAt;
                places.add(here);
            }
        } else if (isOnTheWay && trip.legs.get(0).walk && trip.startStop < 0) {
            places.add(new double[] {ends[0], ends[1]});
        }
        return places;
    }

    /** Looks for changes worth making after new live data. */
    void refresh() {
        useNewWalks();
        boolean asked = connectionMissed;
        if (!reroute()) {
            if (asked) {
                alert("No better way found", "Your trip stays as it was.");
            }
            assessDelays();
        }
        checkTremp();
    }

    /** Plans again when a bus left without the rider. A late connection is up to {@link DelayImpact}. */
    private boolean reroute() {
        List<Trip.Leg> rides = trip.rides();
        long now = Live.now();
        if (leg >= rides.size() || now - reroutedAt < 60) {
            return false;
        }
        Trip.Leg ride = rides.get(leg);
        LegTracker.LegTimes times = timesOf(ride);
        boolean asked = connectionMissed;
        connectionMissed = false;
        // A bus that isn't reporting may still come, so it only counts as missed when it is long overdue.
        boolean leftBehind = asked || hasLocation && now > times.from + 60;
        if (riding || !leftBehind || !times.gone && !asked && now <= times.from + 1500) {
            return false;
        }
        double[] from = here != null
                ? here
                : new double[] {timetable.stopLat[ride.fromStop] / 1e6, timetable.stopLon[ride.fromStop] / 1e6};
        Planner planner = Planner.withUsualDelays(
                timetable, Settings.options().withAim(trip.aim), Live.trips(timetable), now);
        planner.setFreeUntil(Fares.freeUntilAfter(timetable, trip, leg));
        List<Trip> ways = planner.plan(from[0], from[1], ends[2], ends[3], now + 30, false, 1, null);
        if (asked) {
            reroutedAt = now;
        }
        if (ways.isEmpty() || Rerouter.continuesAs(trip, ways.get(0))) {
            return false;
        }
        reroutedAt = now;
        ways.get(0).midway = !pastRides.isEmpty() || trip.midway;
        String line = Names.lineName(timetable, timetable.routeOf(ride.line));
        follow(ways.get(0), from);
        alert(
                "New way: "
                        + (times.gone
                                ? "the " + line + " left at " + IsraelTime.formatTime(times.from)
                                : "without the " + line),
                Rerouter.describe(timetable, trip, false));
        return true;
    }

    private void assessDelays() {
        List<Trip.Leg> rides = trip.rides();
        long now = Live.now();
        if (leg >= rides.size()) {
            impact = null;
            return;
        }
        long sum = 0;
        for (int i = leg; i < rides.size(); i++) {
            LegTracker.LegTimes times = timesOf(rides.get(i));
            sum = sum * 31 + times.from / 60 * 7 + times.to / 60;
        }
        if (sum == lastMovedAt && now - impactCheckedAt < 120 && now >= impactCheckedAt) {
            return;
        }
        lastMovedAt = sum;
        impactCheckedAt = now;
        DelayImpact found = DelayImpact.assess(
                timetable,
                Settings.options().withAim(trip.aim),
                trip,
                leg,
                riding,
                here,
                Live.feed(),
                Live.arrivals(),
                ends,
                Settings.tremp,
                now);
        impact = found;
        if (found == null) {
            return;
        }
        if (found.isNewsAfter(lastWarning)) {
            alert(found.title, found.text);
            lastWarning = found;
        }
        // The current ride stays the same, so the trip can be updated without asking.
        if (found.nothingToDecide) {
            follow(found.better, found.start);
            lastWarning = found;
        }
    }

    private void checkTremp() {
        List<Trip.Leg> rides = trip.rides();
        long now = Live.now();
        if (!Settings.tremp || riding || leg >= rides.size()) {
            trempOffer = null;
            return;
        }
        if (trempOffer != null && (now > trempOffer.until || trempOffer.busArrival != trip.arrival())) {
            trempOffer = null;
        }
        if (now - trempCheckedAt < 90) {
            return;
        }
        trempCheckedAt = now;
        Trip.Leg ride = rides.get(leg);
        long walk = here == null ? 0 : (long) (Walk.to(timetable, here, ride.fromStop).metres / Settings.speed());
        if (walk > 1800) {
            return;
        }
        trempOffer = Tremp.whileWaiting(
                timetable,
                Settings.options(),
                Live.trips(timetable),
                ride.fromStop,
                now + walk,
                timesOf(ride).from,
                trip.arrival(),
                new double[] {ends[2], ends[3]});
        if (trempOffer != null) {
            trempOffer.insteadOfLeg = trip.legs.indexOf(ride);
        }
    }

    private double metresFromStop(int stop) {
        return here == null
                ? Double.NaN
                : RideGuide.metresBetween(
                        here, new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6});
    }

    /** Works out where the rider is now. */
    void check() {
        if (over) {
            return;
        }
        long now = Live.now();
        List<Trip.Leg> rides = trip.rides();
        if (leg < rides.size()) {
            followLeg(rides, now);
        }
        recordBoarding(now);
        estimateDelay(now);
        guide = RideGuide.at(
                timetable,
                Settings.options(),
                trip,
                leg,
                riding,
                here,
                Live.feed(),
                Live.arrivals(),
                ends,
                destination,
                Settings.spareAtFirstStop,
                now);
        if (guide.kind == RideGuide.ARRIVED) {
            if (alertsGiven.add("there")) {
                alert("You're there", destination);
            }
            arrived = over = true;
            return;
        }
        if (leg >= rides.size()
                ? now > guide.arrival + 2700 || here == null && now > trip.arrival() + 900
                : now > trip.arrival() + OVERDUE_SECONDS) {
            over = true;
            return;
        }
        if (leg < rides.size() && !riding) {
            alertBeforeBoarding(rides.get(leg), now);
        }
    }

    /** Notices getting on and off. */
    private void followLeg(List<Trip.Leg> rides, long now) {
        Trip.Leg ride = rides.get(leg);
        LegTracker.LegTimes times = timesOf(ride);
        double on = metresFromStop(ride.fromStop);
        double off = metresFromStop(ride.toStop);
        if (on < 150) {
            confirmedOnBoard = true;
        }
        // On board if the bus has left and so has the phone, or if the phone is moving along the route.
        if (!riding
                && on > 250
                && times.from <= now + 90
                && (confirmedOnBoard && (times.gone || now > times.from + 45) || isMoving())
                && RideGuide.isMovingAlong(timetable, ride, here, isMoving() ? bearing : -1)) {
            riding = true;
        }
        if (!riding
                && here == null
                && (confirmedOnBoard && now > times.from + 120 || !hasLocation && now > times.from + 45)) {
            riding = true;
        }
        if (!riding) {
            return;
        }
        int passed = RideGuide.stopPassed(
                timetable, timetable.linePattern[ride.line], ride.board, ride.alight, here, now, ride, times);
        boolean near = passed >= ride.alight - 1 && (off < 1200 || times.to - now < 120)
                || off < 500 && passed >= ride.alight - 2
                || here == null && times.to - now < 60;
        if (near && alertsGiven.add("off" + leg)) {
            alert(
                    "Get off at the next stop",
                    Names.stopWithCode(timetable, ride.toStop)
                            + (leg + 1 < rides.size()
                                    ? ". Then "
                                            + Names.lineName(
                                                    timetable, timetable.routeOf(rides.get(leg + 1).line))
                                            + " from "
                                            + Names.stopWithCode(timetable, rides.get(leg + 1).fromStop)
                                    : ""));
        }
        if (off < 90 && passed >= ride.alight - 2
                || alertsGiven.contains("off" + leg) && off > 900 && now > times.to - 60
                || now > times.to + (here == null ? 60 : 900)) {
            advance(now);
            riding = false;
            confirmedOnBoard = false;
        }
    }

    private void alertBeforeBoarding(Trip.Leg ride, long now) {
        LegTracker.LegTimes times = timesOf(ride);
        String line = Names.lineName(timetable, timetable.routeOf(ride.line));
        long in = times.from - now;
        if (leg == 0
                && guide.kind == RideGuide.WALK
                && now < times.from
                && alertsGiven.add("leave")
                && !confirmedOnBoard) {
            alert(
                    "Time to leave for the " + line,
                    guide.detail + (guide.isWalkGuessed ? ". " + RideGuide.GUESSED_WALK : ""));
        }
        if (guide.kind == RideGuide.IN_CAR) {
            if (metresFromStop(ride.fromStop) < 1500 && alertsGiven.add("car")) {
                alert(
                        "Get out soon",
                        Names.stopWithCode(timetable, ride.fromStop)
                                + ", then the "
                                + line
                                + " at "
                                + IsraelTime.formatTime(times.from));
            }
            return;
        }
        if (in < 200 && in > -30 && alertsGiven.add("on" + leg)) {
            alert(
                    "The " + line + (in < 60 ? " is arriving" : " comes in " + Names.formatMinutes(in)),
                    "Get on at "
                            + Names.stopWithCode(timetable, ride.fromStop)
                            + (times.live
                                    ? " (live, scheduled " + IsraelTime.formatTime(times.from - times.delay) + ")"
                                    : " (timetable only)"));
        }
        MissChance.Doubt doubt =
                MissChance.doubtAbout(timetable, Live.feed(), ride.line, ride.trip, ride.day, times.live, now);
        if (doubt != null && doubt.isStrong() && now > times.from + 180 && alertsGiven.add("silent" + leg)) {
            alert("The " + line + " hasn't shown up", doubt.text + " Tap I missed it for another way.");
        }
    }

    /** Derives the delay of a bus that isn't reporting from the phone's position. */
    private void estimateDelay(long now) {
        List<Trip.Leg> rides = trip.rides();
        if (!riding || leg >= rides.size() || here == null) {
            return;
        }
        Trip.Leg ride = rides.get(leg);
        if (timesOf(ride).live) {
            return;
        }
        double[] place = RunFinder.project(
                timetable,
                timetable.linePattern[ride.line],
                Timetable.toX(here[1]),
                Timetable.toY(here[0]),
                120,
                isMoving() ? bearing : -1);
        if (place == null || place[0] < ride.board || place[0] >= ride.alight) {
            return;
        }
        int segment = (int) place[0];
        long due = IsraelTime.midnight(ride.day)
                + timetable.departure(ride.trip, segment)
                + (long) (place[1]
                        * (timetable.arrival(ride.trip, segment + 1) - timetable.departure(ride.trip, segment)));
        long delay = Math.max(-300, Math.min(5400, now - due));
        // A route can pass the same place twice, so a large jump has to be seen twice.
        if (Math.abs(delay - ride.delay) > 420 && Math.abs(delay - estimatedDelayAt) > 180) {
            estimatedDelayAt = delay;
            return;
        }
        estimatedDelayAt = delay;
        if (Math.abs(delay - ride.delay) >= 45) {
            ride.delay = (int) delay;
        }
    }

    private Json bus(Trip.Leg ride) {
        return ride == null ? null : Show.badge(timetable, timetable.routeOf(ride.line));
    }

    private static String mark(boolean live) {
        return live ? "● live" : "○ timetable only";
    }

    private Json step(RideStep step) {
        Json points = Json.array();
        for (int stop : step.mapPoints) {
            points.add(Json.array().add(timetable.stopLat[stop] / 1e6).add(timetable.stopLon[stop] / 1e6));
        }
        if (step.mapEnd != null) {
            points.add(Json.array().add(step.mapEnd[0]).add(step.mapEnd[1]));
        }
        return Json.object()
                .put("done", step.done)
                .put("headline", step.headline)
                .put("detail", step.detail)
                .put("next", step.next)
                .put("warning", step.warning)
                .put("badge", bus(step.bus))
                .put("live", step.markerColor == 1)
                .put("mark", step.markerColor == 0 ? null : mark(step.markerColor == 1))
                .put("points", points);
    }

    /** Everything the ride screen shows, and the alerts since the last call. */
    Json view() {
        Json json = Json.object().put("alerts", alerts).put("over", over).put("arrived", arrived);
        alerts = Json.array();
        if (over || guide == null) {
            return json;
        }
        long now = Live.now();
        TripViews.Open open = TripViews.open(trip, ends, destination);
        steps = RideStep.stepsOf(
                timetable,
                Settings.options(),
                trip,
                leg,
                riding,
                pastRides,
                currentRide,
                Live.feed(),
                Live.arrivals(),
                ends,
                destination,
                now);
        Json list = Json.array();
        for (RideStep step : steps.steps) {
            list.add(step == null ? null : step(step));
        }
        boolean act = guide.kind == RideGuide.GET_OFF || guide.kind == RideGuide.WALK || guide.warning != null;
        json.put("trip", open.id)
                .put("name", destination)
                .put("end", Json.array().add(ends[2]).add(ends[3]))
                .put("steps", list)
                .put("at", steps.currentIndex)
                .put("headline", guide.headline)
                .put("detail", guide.detail)
                .put("next", guide.next)
                .put("warning", guide.warning)
                .put("walkWarning", guide.isWalkGuessed ? RideGuide.GUESSED_WALK : null)
                .put("act", act)
                .put("badge", bus(guide.bus))
                .put("live", guide.live)
                .put("mark", guide.bus == null ? null : mark(guide.live))
                .put("arrive", "Arrive " + IsraelTime.formatTime(guide.arrival))
                .put("arriveIn", "in " + Names.formatMinutes(Math.max(60, guide.arrival - now)))
                .put("riding", riding)
                .put("saved", save())
                .put("until", trip.arrival() + OVERDUE_SECONDS)
                .put("map", TripViews.map(timetable, trip, ends))
                .put("buses", TripViews.busesOf(timetable, trip));
        if (guide.target != null && (guide.kind == RideGuide.WALK || guide.kind == RideGuide.LAST_WALK)) {
            json.put("target", Json.array().add(guide.target[0]).add(guide.target[1]));
        }
        if (impact != null) {
            json.put(
                    "impact",
                    Json.object()
                            .put("title", impact.title)
                            .put("text", impact.text)
                            .put("better", impact.better != null));
        }
        if (trempOffer != null
                && trempOffer.until > now
                && (guide.kind == RideGuide.WAIT || guide.kind == RideGuide.LEAVE)) {
            json.put("tremp", TrempViews.offer(timetable, trempOffer, trip, ends, destination, now));
        }
        boolean waiting = guide.bus != null && !riding;
        boolean soon = waiting && guide.kind != RideGuide.IN_CAR && guide.nextAt < now + 600;
        return json.put("canBoard", soon)
                .put("canMiss", soon || riding && !hasLocation)
                .put("canGetLift", waiting);
    }
}
