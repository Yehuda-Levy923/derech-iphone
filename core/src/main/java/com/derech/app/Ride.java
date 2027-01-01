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
    // How much the time to meet has to change before the driver should hear of it.
    private static final int NEWS_FOR_DRIVER_SECONDS = 300;
    // An earlier bus after the car is only worth a change if it saves this much.
    private static final int BETTER_BY_SECONDS = 180;
    // Metres per second.
    private static final int DRIVING_SPEED = 5;
    static final String UNTIL_THE_CAR = " That's to where you meet the driver.";

    static Ride current;

    private final Timetable timetable;
    private Trip trip;
    // The part of it that matters now, and the buses of that part.
    private RideStage stage;
    private Trip ride;
    private final String destination;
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

    // How close the rider came to the stop to get off at since being told to, in metres.
    private double nearestToStop = Double.MAX_VALUE;

    private boolean isInCar;
    private long inCarSince;
    // When the rider last wasn't in anything that drives, on the way from the last bus to the driver.
    private long drivingSince;
    private boolean isWithoutCar;
    private boolean wasDriverCalled;
    // When the driver expects the rider, as last said.
    private long driverToldAt;
    private long carCheckedAt;
    // When the rider will be where they meet the driver.
    private long meetingAt;
    // Driving times to where the rider gets out.
    private int[] drivesOut;
    private Trip.Leg drivesOutOf;

    private final Set<String> alertsGiven = new HashSet<>();
    private Json alerts = Json.array();

    // The phone's position: latitude and longitude, or null if it isn't recent.
    private double[] here;
    private double speed = -1;
    private float bearing = -1;
    private boolean hasLocation;
    // The app was just opened or shown again, and the phone is still finding where it is.
    private boolean isLooking;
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
        Trip.Leg first = open.trip.legs.get(0);
        // Someone who starts with the driver is about to get in, and not waiting for the car.
        ride.isInCar = first.car != null && first.from <= Live.now() + 60;
        ride.inCarSince = ride.isInCar ? Live.now() : 0;
        ride.takeStage();
        ride.useNewWalks();
        if (!onBoard) {
            ride.skipFinished(false);
        }
        current = ride;
    }

    /** Works out which part of the trip is next. */
    private void takeStage() {
        stage = RideStage.of(timetable, trip, ends, destination, isInCar);
        ride = stage.ride;
        isInCar = stage.isInCar;
    }

    /** Starts at the first ride that isn't over yet. */
    private void skipFinished(boolean record) {
        List<Trip.Leg> rides = ride.rides();
        while (stage.car == null
                && leg < rides.size() - 1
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
                .append(ride.startStop < 0 ? -1 : timetable.stopCode[ride.startStop])
                .append(' ')
                .append(ride.startTime)
                .append(' ')
                .append(leg < ride.rides().size() ? ride.rides().get(leg).delay : 0)
                .append(' ');
        for (String alert : alertsGiven) {
            text.append(alert).append(',');
        }
        text.append('\n').append(TripCodec.encode(timetable, trip, destination, ends).trim());
        if (stage.car != null || stage.nextCar != null) {
            text.append("\fc")
                    .append(isInCar ? 1 : 0)
                    .append(' ')
                    .append(inCarSince)
                    .append(' ')
                    .append(wasDriverCalled ? 1 : 0)
                    .append(' ')
                    .append(driverToldAt)
                    .append('\n');
        }
        if (lastWarning != null) {
            text.append("\fi").append(lastWarning.saveNews()).append('\n');
        }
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
        ride.takeStage();
        ride.restoreProgress(blocks[0].substring(0, cut).split(" ", 7));
        ride.skipFinished(true);
        current = ride;
        return true;
    }

    private void restoreProgress(String[] fields) {
        if (fields.length != 7) {
            return;
        }
        leg = Math.min(Integer.parseInt(fields[0]), ride.rides().size());
        riding = fields[1].equals("1");
        confirmedOnBoard = fields[2].equals("1");
        int startCode = Integer.parseInt(fields[3]);
        for (int stop = 0; startCode >= 0 && stop < timetable.stopCount(); stop++) {
            if (timetable.stopCode[stop] == startCode) {
                ride.startStop = stop;
                ride.startTime = Long.parseLong(fields[4]);
                break;
            }
        }
        if (leg < ride.rides().size()) {
            ride.rides().get(leg).delay = Integer.parseInt(fields[5]);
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
            if (blocks[i].charAt(0) == 'i') {
                lastWarning = DelayImpact.restoreNews(blocks[i].substring(1, cut));
                continue;
            }
            String[] numbers = blocks[i].substring(1, cut).split(" ");
            if (blocks[i].charAt(0) == 'c') {
                isInCar = numbers[0].equals("1");
                inCarSince = Long.parseLong(numbers[1]);
                wasDriverCalled = numbers[2].equals("1");
                driverToldAt = Long.parseLong(numbers[3]);
                continue;
            }
            TripCodec.SavedTrip saved = TripCodec.decode(timetable, "\n" + blocks[i].substring(cut + 1));
            if (saved == null || saved.trip.legs.get(0).walk) {
                continue;
            }
            PastRide past = new PastRide();
            past.leg = saved.trip.legs.get(0);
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
        isLooking = here == null && args.is("isLooking");
        speed = args.decimal("speed", -1);
        bearing = (float) args.decimal("bearing", -1);
    }

    /** Whether only the times can tell where the rider is. */
    private boolean isBlind() {
        return here == null && !isLooking;
    }

    private boolean isMoving() {
        return here != null && speed > 4;
    }

    private void alert(String title, String text) {
        alerts.add(Json.object().put("title", title).put("text", text));
    }

    private LegTracker.LegTimes timesOf(Trip.Leg bus) {
        return RideGuide.legTimes(timetable, bus, Live.feed(), Live.arrivals());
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
            replaceBuses(impact.better, impact.start);
        }
    }

    /** The rider got into the car, maybe before reaching the place to meet. */
    void gotIn() {
        if (hasCarAhead()) {
            getIn(Live.now());
        }
    }

    void gotOut() {
        if (isInCar && stage.car.toStop >= 0) {
            getOut(Live.now());
        }
    }

    /** The driver isn't coming after all. */
    void goWithoutCar() {
        if (hasCarAhead()) {
            isWithoutCar = true;
            refresh();
        }
    }

    private boolean hasCarAhead() {
        return stage.nextCar != null || stage.car != null && !stage.isInCar;
    }

    /** The bus the rider is on, or null. */
    Trip.Leg bus() {
        return riding && leg < ride.rides().size() ? ride.rides().get(leg) : null;
    }

    /** Whether this bus isn't where the journey started, or nobody knows where that was. */
    boolean isMidway() {
        return trip.midway || !pastRides.isEmpty() || leg > 0;
    }

    private void recordBoarding(long now) {
        if (!riding || leg >= ride.rides().size()) {
            return;
        }
        Trip.Leg bus = ride.rides().get(leg);
        if (currentRide != null && currentRide.leg.trip == bus.trip && currentRide.leg.day == bus.day) {
            return;
        }
        PastRide boarded = new PastRide();
        boarded.leg = bus;
        LegTracker.LegTimes times = timesOf(bus);
        boarded.live = times.live;
        // When joining midway, the boarding time is unknown.
        boarded.boardedAt = joinedOnBoard && pastRides.isEmpty() && leg == 0
                ? 0
                : times.live || !hasLocation ? times.from : Math.min(now, Math.max(times.from, now - 120));
        boarded.boardDelay = boarded.boardedAt == 0
                ? 0
                : boarded.boardedAt - IsraelTime.midnight(bus.day) - timetable.departure(bus.trip, bus.board);
        currentRide = boarded;
    }

    /** Moves on to the next ride. */
    private void advance(long when) {
        List<Trip.Leg> rides = ride.rides();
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
     * Takes another way in place of the buses that are followed now.
     *
     * @param start where it starts, or null if that is the bus the rider is on
     */
    private void replaceBuses(Trip better, double[] start) {
        startFrom(start);
        follow(stage.with(better));
    }

    /** The walk to the first stop is measured from where the trip starts, so that has to move along. */
    private void startFrom(double[] start) {
        if (start != null) {
            ends = new double[] {start[0], start[1], ends[2], ends[3]};
        }
    }

    /** Follows another trip from here on. */
    private void follow(Trip replacement) {
        trip = replacement;
        takeStage();
        leg = 0;
        impact = null;
        lastWarning = null;
        impactCheckedAt = 0;
        alertsGiven.clear();
        confirmedOnBoard = false;
        trempOffer = null;
        trempCheckedAt = 0;
        guide = null;
        if (!ride.rides().isEmpty() && riding && ride.legs.get(0).walk) {
            riding = false;
        }
    }

    /** Goes on with what is left of the trip after the buses to the car, or after the car. */
    private void goOn() {
        double[] start =
                stage.car == null ? stage.meetingPlace(timetable) : RideStage.placeAfter(timetable, stage.car, ends);
        Trip rest = stage.rest();
        startFrom(start);
        riding = false;
        currentRide = null;
        follow(rest);
    }

    private void getIn(long now) {
        if (stage.car == null) {
            if (riding) {
                advance(now);
            }
            goOn();
        }
        isInCar = true;
        inCarSince = now;
        takeStage();
        currentRide = new PastRide();
        currentRide.leg = stage.car;
        currentRide.boardedAt = now;
    }

    private void getOut(long now) {
        PastRide finished = currentRide;
        if (finished == null || finished.leg.car == null) {
            finished = new PastRide();
            finished.leg = stage.car;
        }
        finished.leftAt = now;
        pastRides.add(finished);
        isInCar = false;
        inCarSince = 0;
        forgetDriver();
        goOn();
    }

    private void forgetDriver() {
        wasDriverCalled = false;
        driverToldAt = 0;
        meetingAt = 0;
    }

    /** Stop codes whose predictions the ride needs next. */
    List<Integer> stopCodes() {
        List<Integer> codes = new ArrayList<>();
        List<Trip.Leg> rides = ride.rides();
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
        Footpaths.applyToTrip(timetable, Settings.options(), ride, stage.ends);
    }

    /**
     * The places to measure the walks around: the destination, and where the rider sets out from.
     *
     * @param isLost whether to plan again from here straight away
     */
    List<double[]> placesToMeasure(boolean isLost) {
        List<double[]> places = new ArrayList<>();
        places.add(new double[] {stage.ends[2], stage.ends[3]});
        if (isLost && hasCarAhead()) {
            // Maybe without the car, so the whole way counts.
            places.add(new double[] {ends[2], ends[3]});
            places.add(here != null ? here : stage.meetingPlace(timetable));
            return places;
        }
        if (stage.car != null || riding && !isLost || leg >= ride.rides().size()) {
            return places;
        }
        long now = Live.now();
        // On the planned walk, its length says enough, and the server isn't asked again at every step.
        boolean isOnTheWay = leg == 0 && (here == null || RideGuide.isOnPlannedWalk(timetable, ride, here, stage.ends));
        boolean isLeftBehind = isLost || now > timesOf(ride.rides().get(leg)).from + 30;
        if (here != null && (isLeftBehind || leg == 0 && !isOnTheWay && ride.startStop < 0)) {
            // Someone who goes there by car passes a new place every time.
            if (isLost || DoorWalks.around(here) != null || Math.abs(now - measuredAt) >= MEASURE_EVERY_SECONDS) {
                measuredAt = DoorWalks.around(here) == null ? now : measuredAt;
                places.add(here);
            }
        } else if (isOnTheWay && ride.legs.get(0).walk && ride.startStop < 0) {
            places.add(new double[] {stage.ends[0], stage.ends[1]});
        }
        return places;
    }

    /** Looks for changes worth making after new live data. */
    void refresh() {
        useNewWalks();
        prepareDrives();
        boolean asked = connectionMissed;
        boolean isLeavingCar = isWithoutCar;
        isWithoutCar = false;
        boolean hasNewWay = isLeavingCar ? findWayWithoutCar() : reroute();
        connectionMissed = false;
        if (hasNewWay) {
            checkTremp();
            return;
        }
        if (isLeavingCar) {
            alert("No way found without the ride", "Your trip stays as it was.");
        } else if (asked) {
            alert("No better way found", "Your trip stays as it was.");
        }
        if (!findWayAfterCar()) {
            assessDelays();
        }
        checkTremp();
    }

    /** By bus from here on, if the driver isn't coming. */
    private boolean findWayWithoutCar() {
        long now = Live.now();
        Planner.Options options = Settings.options().withAim(ride.aim);
        Trip.Leg bus = bus();
        Trip way;
        double[] start = null;
        if (bus != null) {
            way = Rerouter.fromBus(
                    timetable,
                    options,
                    Live.trips(timetable),
                    ride,
                    ride.legs.indexOf(bus),
                    timesOf(bus),
                    new double[] {ends[2], ends[3]},
                    now);
        } else {
            start = here != null ? here : stage.meetingPlace(timetable);
            List<Trip> ways = Planner.withUsualDelays(timetable, options, Live.trips(timetable), now)
                    .plan(start[0], start[1], ends[2], ends[3], now + 30, false, 1, null);
            way = ways.isEmpty() ? null : ways.get(0);
        }
        if (way == null) {
            return false;
        }
        way.midway |= isMidway();
        boolean isOnBus = riding && way.rideCount() > 0;
        isInCar = false;
        forgetDriver();
        startFrom(start);
        follow(way);
        alert("New way without the ride", Rerouter.describe(timetable, way, isOnBus));
        return true;
    }

    /** Checks whether the bus after the car still fits, or if an earlier one does. */
    private boolean findWayAfterCar() {
        long now = Live.now();
        if (guide == null || now - carCheckedAt < 55 && now >= carCheckedAt) {
            return false;
        }
        Trip.Leg car = stage.car != null ? stage.car : stage.nextCar;
        if (car == null || car.toStop < 0 || stage.car == null && meetingAt == 0) {
            return false;
        }
        Trip planned = trip.parts().get(1);
        if (planned.rideCount() == 0 || trip.cars().size() > 1) {
            return false;
        }
        carCheckedAt = now;
        long out = stage.car != null ? outAt(now) : RideStage.outAt(car, meetingAt);
        Trip.Leg bus = planned.rides().get(0);
        long walk = planned.legs.get(0).walk ? planned.legs.get(0).seconds() : 0;
        boolean isMissed = out > timesOf(bus).from - walk;
        Trip other = Planner.withUsualDelays(
                        timetable, Settings.options().withAim(trip.aim), Live.trips(timetable), now)
                .onward(new int[] {car.toStop}, new long[] {out + marginFor(out - now)}, ends[2], ends[3], 0);
        if (other == null
                || Rerouter.continuesAs(planned, other)
                || !isMissed && other.arrival() > planned.arrival() - BETTER_BY_SECONDS) {
            return false;
        }
        trip = trip.withPart(1, other);
        takeStage();
        alert(
                isMissed
                        ? "After the ride you'd miss the " + Names.lineName(timetable, timetable.routeOf(bus.line))
                        : "There's an earlier bus after the ride",
                Rerouter.describe(timetable, other, false));
        return true;
    }

    /** Traffic can still cost time on what is left of the drive. */
    private long marginFor(long drive) {
        return stage.isInCar
                ? Math.max(60, drive * 15 / 100)
                : (stage.car != null ? stage.car : stage.nextCar).car.spareSeconds;
    }

    /** Works out the drive to where the rider gets out, from anywhere. Takes a moment. */
    private void prepareDrives() {
        if (stage.car != null && drivesOutOf != stage.car) {
            drivesOut = Roads.drives(timetable, RideStage.placeAfter(timetable, stage.car, ends), true);
            drivesOutOf = stage.car;
        }
    }

    /** When the car is where the rider gets out. */
    private long outAt(long now) {
        Trip.Leg car = stage.car;
        if (!stage.isInCar) {
            return RideStage.outAt(car, now);
        }
        if (here == null || drivesOutOf != car) {
            return Math.max(now, inCarSince + car.seconds());
        }
        // Off the roads that buses take, the share of the way that is left says more.
        double[] out = RideStage.placeAfter(timetable, car, ends);
        double wholeWay = Math.max(1, RideGuide.metresBetween(stage.meetingPlace(timetable), out));
        long share = (long) (car.seconds() * (RideGuide.metresBetween(here, out) / wholeWay));
        return now + Math.min(share, Roads.secondsAt(timetable, drivesOut, here));
    }

    /** Plans again when a bus left without the rider. A late connection is up to {@link DelayImpact}. */
    private boolean reroute() {
        List<Trip.Leg> rides = ride.rides();
        long now = Live.now();
        if (stage.car != null || leg >= rides.size() || now - reroutedAt < 60) {
            return false;
        }
        Trip.Leg bus = rides.get(leg);
        LegTracker.LegTimes times = timesOf(bus);
        boolean asked = connectionMissed;
        connectionMissed = false;
        if (isLooking && !asked) {
            return false;
        }
        // A bus that isn't reporting may still come, so it only counts as missed when it is long overdue.
        boolean leftBehind = asked || hasLocation && now > times.from + 60;
        if (riding || !leftBehind || !times.gone && !asked && now <= times.from + 1500) {
            return false;
        }
        double[] from = here != null
                ? here
                : new double[] {timetable.stopLat[bus.fromStop] / 1e6, timetable.stopLon[bus.fromStop] / 1e6};
        Planner planner = Planner.withUsualDelays(
                timetable, Settings.options().withAim(ride.aim), Live.trips(timetable), now);
        planner.setFreeUntil(Fares.freeUntilAfter(timetable, ride, leg));
        List<Trip> ways = planner.plan(from[0], from[1], stage.ends[2], stage.ends[3], now + 30, false, 1, null);
        if (asked) {
            reroutedAt = now;
        }
        if (ways.isEmpty() || Rerouter.continuesAs(ride, ways.get(0))) {
            return false;
        }
        reroutedAt = now;
        ways.get(0).midway = isMidway();
        String line = Names.lineName(timetable, timetable.routeOf(bus.line));
        boolean isToCar = stage.nextCar != null;
        replaceBuses(ways.get(0), from);
        alert(
                "New way: "
                        + (times.gone
                                ? "the " + line + " left at " + IsraelTime.formatTime(times.from)
                                : "without the " + line),
                Rerouter.describe(timetable, ride, false) + (isToCar ? UNTIL_THE_CAR : ""));
        return true;
    }

    private void assessDelays() {
        List<Trip.Leg> rides = ride.rides();
        long now = Live.now();
        if (stage.car != null || leg >= rides.size()) {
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
                Settings.options().withAim(ride.aim),
                ride,
                leg,
                riding,
                here,
                Live.feed(),
                Live.arrivals(),
                stage.ends,
                Settings.tremp,
                now);
        impact = found;
        if (found == null) {
            return;
        }
        if (stage.nextCar != null) {
            found.text += UNTIL_THE_CAR;
        }
        if (found.isNewsAfter(lastWarning)) {
            alert(found.title, found.text);
            lastWarning = found;
        }
        // The current ride stays the same, so the trip can be updated without asking.
        if (found.nothingToDecide) {
            replaceBuses(found.better, found.start);
            lastWarning = found;
        }
    }

    private void checkTremp() {
        List<Trip.Leg> rides = ride.rides();
        long now = Live.now();
        // A driver who comes at a fixed time isn't there any sooner.
        boolean isPointless = stage.nextCar != null && !stage.nextCar.car.isFlexible;
        if (!Settings.tremp || isPointless || riding || leg >= rides.size()) {
            trempOffer = null;
            return;
        }
        if (trempOffer != null && (now > trempOffer.until || trempOffer.busArrival != ride.arrival())) {
            trempOffer = null;
        }
        if (now - trempCheckedAt < 90) {
            return;
        }
        trempCheckedAt = now;
        Trip.Leg bus = rides.get(leg);
        long walk = here == null ? 0 : (long) (Walk.to(timetable, here, bus.fromStop).metres / Settings.speed());
        long readyAt = now + walk;
        if (stage.car != null) {
            readyAt = Math.max(now, outAt(now)) + (ride.legs.get(0) == bus ? 0 : ride.legs.get(0).seconds());
        } else if (walk > 1800) {
            return;
        }
        Tremp.Offer offer = Tremp.whileWaiting(
                timetable,
                Settings.options(),
                Live.trips(timetable),
                bus.fromStop,
                readyAt,
                timesOf(bus).from,
                ride.arrival(),
                new double[] {stage.ends[2], stage.ends[3]});
        if (offer != null) {
            offer.insteadOfLeg = ride.legs.indexOf(bus);
        }
        boolean helps = offer != null
                && (stage.nextCar == null
                        || Tremp.helpsBefore(
                                timetable,
                                Settings.options(),
                                Live.trips(timetable),
                                offer,
                                stage.nextCar,
                                trip.parts().get(1),
                                new double[] {ends[2], ends[3]}));
        trempOffer = helps ? offer : null;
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
        if (stage.car != null) {
            checkCar(now);
            return;
        }
        List<Trip.Leg> rides = ride.rides();
        if (leg < rides.size() && !isLooking) {
            followLeg(rides, now);
        }
        recordBoarding(now);
        estimateDelay(now);
        guide = RideGuide.at(
                timetable,
                Settings.options(),
                ride,
                leg,
                riding,
                here,
                Live.feed(),
                Live.arrivals(),
                stage.ends,
                stage.name,
                Settings.spareAtFirstStop,
                now);
        if (stage.nextCar != null) {
            boolean isThere = leg >= rides.size() && isBlind() && now > ride.arrival() + 60;
            if (guide.kind == RideGuide.ARRIVED || isThere) {
                goOn();
                alert(
                        "Meet the driver here",
                        stage.meetingName(timetable) + ", about "
                                + IsraelTime.formatTime(Math.max(now, stage.car.from)));
                check();
                return;
            }
            boolean isDriving = leg >= rides.size() && isDrivingAwayFrom(stage.meetingPlace(timetable));
            if (!isDriving || drivingSince == 0) {
                drivingSince = now;
            }
            // Before the driver is due, it's more likely the bus, a moment before it stops or past the stop.
            if (now - drivingSince >= 60 && now > stage.nextCar.from - 180) {
                getIn(drivingSince);
                check();
                return;
            }
            keepDriverInformed(now);
        }
        if (guide.kind == RideGuide.ARRIVED) {
            arrive();
            return;
        }
        if (leg >= rides.size()
                ? now > guide.arrival + 2700 || isBlind() && now > ride.arrival() + 900
                : now > trip.arrival() + OVERDUE_SECONDS) {
            over = true;
            return;
        }
        if (leg < rides.size() && !riding) {
            alertBeforeBoarding(rides.get(leg), now);
        }
    }

    private void arrive() {
        if (alertsGiven.add("there")) {
            alert("You're there", destination);
        }
        arrived = over = true;
    }

    private boolean isDrivingAwayFrom(double[] place) {
        return here != null && speed > DRIVING_SPEED && RideGuide.metresBetween(here, place) > 300;
    }

    /** Follows the rider from the place to meet the driver to where they get out. */
    private void checkCar(long now) {
        Trip.Leg car = stage.car;
        if (!isInCar
                && (isBlind() && now > car.from + 120 || isDrivingAwayFrom(stage.meetingPlace(timetable)))) {
            getIn(now);
        }
        long out = outAt(now);
        if (isInCar && car.toStop >= 0) {
            int metres = here == null ? -1 : RideGuide.metresBetween(here, RideStage.placeAfter(timetable, car, ends));
            if (metres < 0 ? isBlind() && now > out + car.car.spareSeconds : metres < 120 && speed < 2) {
                getOut(now);
                check();
                return;
            }
            if (metres >= 0 && metres < 1500 && alertsGiven.add("car")) {
                alert("Get out soon", Names.stopWithCode(timetable, car.toStop) + afterCar());
            }
        }
        guide = RideGuide.atCar(timetable, stage, here, out, now);
        if (isInCar) {
            guide.next = afterCar().replaceFirst("^, then", "Then");
        }
        if (guide.kind == RideGuide.ARRIVED) {
            arrive();
        } else if (now > trip.arrival() + OVERDUE_SECONDS
                || isInCar && car.toStop < 0 && isBlind() && now > guide.arrival + 900) {
            over = true;
        }
    }

    /** For example ", then the 160 at 15:20", or empty if the car goes to the destination. */
    private String afterCar() {
        if (stage.car.toStop < 0) {
            return "";
        }
        if (ride.rideCount() == 0) {
            return ", then walk " + Names.formatMinutes(Math.max(60, ride.seconds())) + " to " + stage.name;
        }
        Trip.Leg bus = ride.rides().get(0);
        return ", then the "
                + Names.lineName(timetable, timetable.routeOf(bus.line))
                + " at "
                + IsraelTime.formatTime(timesOf(bus).from)
                + (bus.fromStop == stage.car.toStop ? "" : " from " + Names.stopWithCode(timetable, bus.fromStop));
    }

    /**
     * Says when the driver has to set off, and when the rider will be there at another time than the
     * driver expects.
     */
    private void keepDriverInformed(long now) {
        Trip.Leg car = stage.nextCar;
        meetingAt = guide.arrival;
        long late = meetingAt - car.from;
        String where = Names.stopWithCode(timetable, car.fromStop);
        String when = IsraelTime.formatTime(meetingAt);
        boolean isMissed = !car.car.isFlexible && late >= 60;
        guide.next += (guide.next.length() == 0 ? "The" : ". The")
                + (isMissed ? " driver is there about " : " driver meets you there about ")
                + IsraelTime.formatTime(isMissed ? car.from : Math.max(meetingAt, car.from));
        guide.arrival = stage.arrivalAfter(car, RideStage.outAt(car, meetingAt));
        if (isMissed) {
            guide.warning = "You'd miss the driver by " + Names.formatMinutes(late) + ". Ask them to wait";
            if (alertsGiven.add("driver")) {
                alert(
                        "You may miss the driver",
                        "You'd be at " + where + " at " + when + ", and the car passes around "
                                + IsraelTime.formatTime(car.from) + ".");
            }
        }
        if (!car.car.isFlexible) {
            return;
        }
        if (driverToldAt == 0) {
            driverToldAt = car.from;
        }
        if (!wasDriverCalled && car.car.secondsToMeet >= 60 && now >= meetingAt - car.car.secondsToMeet - 60) {
            wasDriverCalled = true;
            driverToldAt = meetingAt;
            alert(
                    "The driver should set off now",
                    "You'll be at " + where + " at " + when + ". It's about "
                            + Names.formatMinutes(car.car.secondsToMeet) + " for them.");
        } else if (Math.abs(meetingAt - driverToldAt) >= NEWS_FOR_DRIVER_SECONDS) {
            driverToldAt = meetingAt;
            alert(
                    "Tell the driver you'll be there at " + when,
                    where + ", "
                            + (wasDriverCalled
                                    ? ""
                                    : "so they should set off at "
                                            + IsraelTime.formatTime(meetingAt - car.car.secondsToMeet) + ", ")
                            + Names.formatMinutes(Math.abs(late)) + (late > 0 ? " later" : " earlier")
                            + " than planned.");
        }
    }

    /** Notices getting on and off. */
    private void followLeg(List<Trip.Leg> rides, long now) {
        Trip.Leg bus = rides.get(leg);
        LegTracker.LegTimes times = timesOf(bus);
        double on = metresFromStop(bus.fromStop);
        double off = metresFromStop(bus.toStop);
        if (on < 150) {
            confirmedOnBoard = true;
        }
        // On board if the bus has left and so has the phone, or if the phone is moving along the route.
        if (!riding
                && on > 250
                && times.from <= now + 90
                && (confirmedOnBoard && (times.gone || now > times.from + 45) || isMoving())
                && RideGuide.isMovingAlong(timetable, bus, here, isMoving() ? bearing : -1)) {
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
                timetable, timetable.linePattern[bus.line], bus.board, bus.alight, here, now, bus, times);
        boolean near = passed >= bus.alight - 1 && (off < 1200 || times.to - now < 120)
                || off < 500 && passed >= bus.alight - 2
                || here == null && times.to - now < 60;
        if (near && !alertsGiven.contains("off" + leg)) {
            nearestToStop = Double.MAX_VALUE;
        }
        nearestToStop = Double.isNaN(off) ? nearestToStop : Math.min(nearestToStop, off);
        boolean isPastStop = off > 900 && off > nearestToStop + 500;
        if (near && alertsGiven.add("off" + leg)) {
            alert(
                    "Get off at the next stop",
                    Names.stopWithCode(timetable, bus.toStop)
                            + (leg + 1 < rides.size()
                                    ? ". Then "
                                            + Names.lineName(
                                                    timetable, timetable.routeOf(rides.get(leg + 1).line))
                                            + " from "
                                            + Names.stopWithCode(timetable, rides.get(leg + 1).fromStop)
                                    : ""));
        }
        if (off < 90 && passed >= bus.alight - 2
                || alertsGiven.contains("off" + leg) && isPastStop && now > times.to - 60
                || now > times.to + (here == null ? 60 : 900)) {
            advance(now);
            riding = false;
            confirmedOnBoard = false;
        }
    }

    private void alertBeforeBoarding(Trip.Leg bus, long now) {
        LegTracker.LegTimes times = timesOf(bus);
        String line = Names.lineName(timetable, timetable.routeOf(bus.line));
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
            if (metresFromStop(bus.fromStop) < 1500 && alertsGiven.add("car")) {
                alert(
                        "Get out soon",
                        Names.stopWithCode(timetable, bus.fromStop)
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
                            + Names.stopWithCode(timetable, bus.fromStop)
                            + (times.live
                                    ? " (live, scheduled " + IsraelTime.formatTime(times.from - times.delay) + ")"
                                    : " (timetable only)"));
        }
        MissChance.Doubt doubt =
                MissChance.doubtAbout(timetable, Live.feed(), bus.line, bus.trip, bus.day, times.live, now);
        if (doubt != null && doubt.isStrong() && now > times.from + 180 && alertsGiven.add("silent" + leg)) {
            alert("The " + line + " hasn't shown up", doubt.text + " Tap I missed it for another way.");
        }
    }

    /** Derives the delay of a bus that isn't reporting from the phone's position. */
    private void estimateDelay(long now) {
        List<Trip.Leg> rides = ride.rides();
        if (!riding || leg >= rides.size() || here == null) {
            return;
        }
        Trip.Leg bus = rides.get(leg);
        if (timesOf(bus).live) {
            return;
        }
        double[] place = RunFinder.project(
                timetable,
                timetable.linePattern[bus.line],
                Timetable.toX(here[1]),
                Timetable.toY(here[0]),
                120,
                isMoving() ? bearing : -1);
        if (place == null || place[0] < bus.board || place[0] >= bus.alight) {
            return;
        }
        int segment = (int) place[0];
        long due = IsraelTime.midnight(bus.day)
                + timetable.departure(bus.trip, segment)
                + (long) (place[1]
                        * (timetable.arrival(bus.trip, segment + 1) - timetable.departure(bus.trip, segment)));
        long delay = Math.max(-300, Math.min(5400, now - due));
        // A route can pass the same place twice, so a large jump has to be seen twice.
        if (Math.abs(delay - bus.delay) > 420 && Math.abs(delay - estimatedDelayAt) > 180) {
            estimatedDelayAt = delay;
            return;
        }
        estimatedDelayAt = delay;
        if (Math.abs(delay - bus.delay) >= 45) {
            bus.delay = (int) delay;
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
                timetable, stage, leg, riding, pastRides, currentRide, Live.feed(), Live.arrivals(), now);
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
                && (guide.kind == RideGuide.WAIT || guide.kind == RideGuide.LEAVE || stage.car != null)) {
            json.put("tremp", TrempViews.offer(timetable, trempOffer, ride, stage.ends, stage.name, now));
        }
        boolean waiting = guide.bus != null && !riding;
        boolean soon = waiting && guide.kind != RideGuide.IN_CAR && guide.nextAt < now + 600;
        return json.put("canBoard", soon)
                .put("canMiss", soon || riding && !hasLocation)
                .put("canGetLift", waiting && !hasCarAhead() && stage.car == null)
                .put("canAddLift", bus() != null && !hasCarAhead())
                .put("canGetIn", hasCarAhead() && !riding)
                .put("canGoWithoutCar", hasCarAhead())
                .put("canGetOut", stage.isInCar && stage.car.toStop >= 0);
    }
}
