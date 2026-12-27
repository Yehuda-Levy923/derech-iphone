package com.derech.app;

import java.util.Arrays;

/**
 * Finds the cheapest route, and the earliest arrival among routes of that price.
 *
 * <p>What a ride adds to the price depends on the rides before it, so each label carries what those
 * leave behind: when the free change ends, and where a train journey began. A label is dropped only
 * if another at its stop is as early and couldn't become dearer whatever follows.
 */
final class FareSearch {
    private static final int NONE = -1;
    private static final int REMOVED = -2;
    /** For no free change. Times can be negative, so it has to be earlier than any. */
    static final int NEVER = Integer.MIN_VALUE / 2;

    private static final double EARTH_KM = 6371;
    // Enough for nearly every trip, without using up a phone's memory.
    private static final int MOST_LABELS = 600000;

    private static Geography sharedGeography;

    private final Planner planner;
    private final Timetable timetable;
    private final Fares fares;
    private final Geography geography;
    private final int profile;

    // What the passenger pays, by distance band.
    private final int[] busPrices;
    private final int[] eilatPrices;
    private final int[] trainPrices;
    private final int shortPrice;
    private final int leastPrice;
    private final int greatestTrainPrice;

    // By the same index as the rides and walks kept by the planner.
    private final Labels rides;
    private final Labels walks;

    // The search in progress. All of its times are the planner's.
    private int limit;
    private boolean stopAtFirst;
    private int bestPrice;
    private int bestArrival;
    private int bestRide;

    private Boarded[] boarded = new Boarded[64];
    private int boardedCount;
    // What the ride being weighed leads to.
    private final State after = new State();

    FareSearch(Planner planner, Timetable timetable, int profile) {
        this.planner = planner;
        this.timetable = timetable;
        this.profile = profile;
        fares = Fares.of(timetable);
        geography = geographyOf(timetable);
        busPrices = discounted(fares.busPrices, false);
        eilatPrices = discounted(fares.eilatPrices, false);
        trainPrices = discounted(fares.trainPrices, true);
        shortPrice = Math.max(busPrices[0], eilatPrices[0]);
        leastPrice = Math.min(Math.min(busPrices[0], eilatPrices[0]), trainPrices[0]);
        int greatest = 0;
        for (int price : fares.trainPrices) {
            greatest = Math.max(greatest, price);
        }
        for (int price : fares.stationPairPrices) {
            greatest = Math.max(greatest, price);
        }
        greatestTrainPrice = Fares.discounted(greatest, true, profile);
        rides = new Labels(timetable.stopCount());
        walks = new Labels(timetable.stopCount());
    }

    private int[] discounted(int[] prices, boolean isTrain) {
        int[] result = new int[prices.length];
        for (int band = 0; band < prices.length; band++) {
            result[band] = Fares.discounted(prices[band], isTrain, profile);
        }
        return result;
    }

    /** What has been paid so far, and what it is still good for. */
    private static class State {
        int paid;
        // When the free change ends, or NEVER.
        int freeUntil = NEVER;
        // The station a train journey began at, or NONE, and what was paid before it.
        int trainFrom = NONE;
        int paidBeforeTrain;

        void set(int paid, int freeUntil, int trainFrom, int paidBeforeTrain) {
            this.paid = paid;
            this.freeUntil = freeUntil;
            this.trainFrom = trainFrom;
            this.paidBeforeTrain = paidBeforeTrain;
        }
    }

    /** A trip being followed along a line. */
    private static final class Boarded extends State {
        int trip;
        int day;
        int delay;
        int shift;
        int position;
        int stop;
        int walk;
        int departs;
        // The state after the ride, where that is the same wherever it ends.
        int paidAfter;
        int freeUntilAfter;
    }

    /**
     * The labels at every stop, in linked lists. The numbers of a label are kept side by side, so that
     * going through a list is fast.
     */
    private final class Labels {
        private static final int TIME = 0;
        private static final int PAID = 1;
        private static final int FREE_UNTIL = 2;
        private static final int TRAIN_FROM = 3;
        private static final int PAID_BEFORE_TRAIN = 4;
        private static final int NEXT = 5;
        private static final int LENGTH = 6;

        // The newest label at each stop, or NONE.
        final int[] first;
        private int[] items = new int[4096 * LENGTH];
        int size;

        Labels(int stops) {
            first = new int[stops];
        }

        void clear() {
            Arrays.fill(first, NONE);
            size = 0;
        }

        /** Returns false if a label at the stop already covers this one. */
        boolean add(int stop, int time, State state) {
            int paid = state.paid;
            int freeUntil = state.freeUntil;
            int trainFrom = state.trainFrom;
            int paidBefore = state.paidBeforeTrain;
            int previous = NONE;
            // A label that is covered can't cover another that isn't, so one pass does for both.
            for (int label = first[stop]; label >= 0; ) {
                int at = label * LENGTH;
                int next = items[at + NEXT];
                int otherPaid = items[at + PAID];
                int otherFree = items[at + FREE_UNTIL];
                int otherTrain = items[at + TRAIN_FROM];
                int otherBefore = items[at + PAID_BEFORE_TRAIN];
                if (items[at] <= time
                        && isAsGood(
                                otherPaid,
                                otherFree,
                                otherTrain,
                                otherBefore,
                                paid,
                                freeUntil,
                                trainFrom,
                                paidBefore)) {
                    return false;
                }
                if (time <= items[at]
                        && isAsGood(
                                paid,
                                freeUntil,
                                trainFrom,
                                paidBefore,
                                otherPaid,
                                otherFree,
                                otherTrain,
                                otherBefore)) {
                    if (previous < 0) {
                        first[stop] = next;
                    } else {
                        items[previous * LENGTH + NEXT] = next;
                    }
                    items[at + NEXT] = REMOVED;
                } else {
                    previous = label;
                }
                label = next;
            }
            int at = size * LENGTH;
            if (at == items.length) {
                items = Arrays.copyOf(items, at * 2);
            }
            items[at] = time;
            items[at + PAID] = paid;
            items[at + FREE_UNTIL] = freeUntil;
            items[at + TRAIN_FROM] = trainFrom;
            items[at + PAID_BEFORE_TRAIN] = paidBefore;
            items[at + NEXT] = first[stop];
            first[stop] = size++;
            return true;
        }

        int time(int label) {
            return items[label * LENGTH];
        }

        int next(int label) {
            return items[label * LENGTH + NEXT];
        }

        void read(int label, State state) {
            int at = label * LENGTH;
            state.set(items[at + PAID], items[at + FREE_UNTIL], items[at + TRAIN_FROM], items[at + PAID_BEFORE_TRAIN]);
        }
    }

    /**
     * Whether someone in the first state never ends up paying more than someone in the second, by
     * following them.
     */
    private boolean isAsGood(
            int paid, int freeUntil, int trainFrom, int paidBefore, int paid2, int free2, int from2, int before2) {
        if (paid > paid2) {
            return false;
        }
        // At worst the first pays for one more short ride, which then gives a longer free change.
        int most = free2 > freeUntil ? shortPrice : 0;
        if (from2 >= 0 && (from2 != trainFrom || paidBefore > before2)) {
            // At worst the first has to buy a new train ticket where the second only extends one.
            most += greatestTrainPrice + paid2 - before2;
        }
        return paid + most <= paid2;
    }

    /**
     * Searches forward from a point, or from the planner's start seeds.
     *
     * @param limit only arrivals before this count
     * @param mostPaid only routes up to this price count
     * @param stopAtFirst whether any such route will do
     */
    Planner.Arrival search(int x, int y, int startTime, int limit, int mostPaid, boolean stopAtFirst) {
        this.limit = limit;
        this.stopAtFirst = stopAtFirst;
        bestPrice = mostPaid;
        bestArrival = limit;
        bestRide = NONE;
        rides.clear();
        walks.clear();
        planner.resetLabels();
        if (planner.startSeeds == null) {
            startFrom(x, y, startTime);
        } else {
            startFromSeeds(startTime);
        }
        int firstWalk = 0;
        for (int round = 1; planner.newlyMarked.size > 0 && !isDone(); round++) {
            planner.useNewWalks();
            planner.lineQueue.size = 0;
            for (int i = 0; i < planner.markedStops.size; i++) {
                planner.queueLinesAt(planner.markedStops.items[i]);
            }
            int firstRide = rides.size;
            int walksEnd = walks.size;
            int spare = round == 1 ? planner.firstChangeSeconds : planner.changeSeconds();
            for (int i = 0; i < planner.lineQueue.size; i++) {
                followLine(planner.lineQueue.items[i], spare, firstWalk);
            }
            firstWalk = walksEnd;
            walkFromRides(firstRide);
        }
        return bestRide < 0 ? null : new Planner.Arrival(0, bestArrival, bestRide);
    }

    private boolean isDone() {
        return stopAtFirst && bestRide >= 0 || isTooLarge() || planner.isCancelled();
    }

    /** Whether the search stopped early because there was too much to look through. */
    boolean isTooLarge() {
        return rides.size + walks.size > MOST_LABELS;
    }

    int price() {
        return bestPrice;
    }

    private void startFrom(int x, int y, int startTime) {
        IntList nearby = planner.stopsAround(x, y);
        State state = new State();
        for (int i = 0; i < nearby.size; i += 2) {
            int metres = nearby.items[i + 1];
            state.set(0, planner.startFreeUntil, NONE, 0);
            addWalk(nearby.items[i], startTime + planner.walkSecondsBetween(metres), state, NONE, metres);
        }
    }

    private void startFromSeeds(int startTime) {
        int[] seeds = planner.startSeeds;
        for (int i = 0; i < seeds.length; i += 2) {
            int stop = seeds[i];
            int time = seeds[i + 1];
            if (time < startTime) {
                continue;
            }
            after.set(0, NEVER, NONE, 0);
            Fares.Price price = planner.seedPrices == null ? null : planner.seedPrices[i / 2];
            if (price != null) {
                int paid = price.total(profile);
                int train = Fares.discounted(price.trainPrice, true, profile);
                after.set(paid, planner.toPlannerTime(price.freeUntil), price.trainFrom, paid - train);
            }
            addRide(stop, time, NONE, NONE, 0, 0, 0, 0, NONE);
        }
        walkFromRides(0);
    }

    /** Whether going on from here could still give a better route than the best so far. */
    private boolean isWorthwhile(int stop, int time, int paid) {
        int soonest = time + planner.secondsToGoal(stop);
        return soonest < limit && (paid < bestPrice || paid == bestPrice && soonest < bestArrival);
    }

    /** The least that a passenger who has left a vehicle will have paid at the end. */
    private int leastTotal(int stop, int time, State state) {
        if (state.trainFrom >= 0) {
            // Going on by train can lead back towards the first station, for less.
            return Math.min(state.paid, state.paidBeforeTrain + trainPrices[0]);
        }
        boolean paysAgain = state.freeUntil < time && planner.secondsToWalkOut(stop) < 0;
        return state.paid + (paysAgain ? leastPrice : 0);
    }

    /** The least that a passenger who takes another ride will have paid at the end. */
    private int leastTotalByRide(State state) {
        return state.trainFrom >= 0
                ? Math.min(state.paid, state.paidBeforeTrain + trainPrices[0])
                : state.paid + (state.freeUntil == NEVER ? leastPrice : 0);
    }

    private void addWalk(int stop, int time, State state, int ride, int metres) {
        if (state.freeUntil < time) {
            state.freeUntil = NEVER;
        }
        if (!geography.hasTrains[stop]) {
            state.trainFrom = NONE;
        }
        if (state.trainFrom < 0) {
            state.paidBeforeTrain = state.paid;
        }
        if (isWorthwhile(stop, time, leastTotalByRide(state)) && walks.add(stop, time, state)) {
            planner.recordWalk(stop, time, ride, metres);
            planner.mark(stop);
        }
    }

    /** Adds a ride that leaves the passenger in the state {@code after}. */
    private void addRide(int stop, int time, int trip, int line, int board, int alight, int day, int delay, int walk) {
        if (after.trainFrom < 0) {
            after.paidBeforeTrain = after.paid;
        }
        if (after.freeUntil < time) {
            after.freeUntil = NEVER;
        }
        if (!isWorthwhile(stop, time, leastTotal(stop, time, after)) || !rides.add(stop, time, after)) {
            return;
        }
        int ride = planner.recordRide(stop, time, trip, line, board, alight, day, delay, walk);
        int walkOut = planner.secondsToWalkOut(stop);
        if (walkOut < 0) {
            return;
        }
        int there = time + walkOut;
        if (there < limit && (after.paid < bestPrice || after.paid == bestPrice && there < bestArrival)) {
            bestPrice = after.paid;
            bestArrival = there;
            bestRide = ride;
        }
    }

    private void walkFromRides(int firstRide) {
        State state = new State();
        for (int ride = firstRide; ride < rides.size && !isDone(); ride++) {
            int stop = planner.rideStop.items[ride];
            int time = rides.time(ride);
            rides.read(ride, state);
            if (rides.next(ride) == REMOVED || !isWorthwhile(stop, time, leastTotal(stop, time, state))) {
                continue;
            }
            planner.walks.startAt(stop);
            while (planner.walks.next()) {
                int metres = planner.walks.metres;
                int reached = time + planner.walkSecondsBetween(metres);
                if (reached >= limit) {
                    break;
                }
                rides.read(ride, state);
                addWalk(planner.walks.stop, reached, state, ride, metres);
            }
        }
    }

    private void followLine(int line, int spare, int firstWalk) {
        int pattern = timetable.linePattern[line];
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        int route = timetable.patternRoute[pattern];
        int position = planner.takeLinePosition(line);
        if (!planner.isAllowed(timetable.routeType[route]) || isDone()) {
            return;
        }
        planner.useLiveTrips(line);
        boolean isTrain = timetable.routeType[route] == 2;
        // Whether a ride costs the same wherever it ends.
        boolean onePrice = !isTrain && (hasOnePrice(route) || geography.isShort(timetable, pattern));
        boardedCount = 0;
        for (; position < length; position++) {
            int stop = timetable.patternStop[patternOffset + position];
            if (boardedCount > 0 && planner.canAlight(patternOffset + position)) {
                for (int slot = 0; slot < boardedCount; slot++) {
                    Boarded ride = boarded[slot];
                    if (onePrice) {
                        after.set(ride.paidAfter, ride.freeUntilAfter, NONE, 0);
                    } else {
                        pay(ride, route, isTrain, ride.stop, stop, ride.departs);
                    }
                    addRide(
                            stop,
                            timetable.arrival(ride.trip, position) + ride.shift,
                            ride.trip,
                            line,
                            ride.position,
                            position,
                            ride.day,
                            ride.delay,
                            ride.walk);
                }
            }
            if (planner.canBoard(patternOffset + position)) {
                for (int walk = walks.first[stop]; walk >= firstWalk; walk = walks.next(walk)) {
                    board(walk, line, route, position, stop, spare, isTrain, onePrice);
                }
            }
        }
    }

    private boolean hasOnePrice(int route) {
        return fares.routePrices != null && fares.routePrices[route] >= 0;
    }

    /** Works out the state after a ride, by the same rules as {@link Fares#priceOf}. */
    private void pay(State before, int route, boolean isTrain, int from, int to, int departs) {
        if (isTrain) {
            int first = before.trainFrom < 0 ? from : before.trainFrom;
            int paidBefore = before.trainFrom < 0 ? before.paid : before.paidBeforeTrain;
            after.set(paidBefore + trainPrice(first, to), NEVER, first, paidBefore);
            return;
        }
        int band = hasOnePrice(route) ? -1 : geography.band(from, to, geography.busEdges);
        boolean isShort = band < 0 ? fares.isShortRide(fares.routePrices[route]) : band == 0;
        if (isShort && departs <= before.freeUntil) {
            after.set(before.paid, before.freeUntil, NONE, 0);
            return;
        }
        int price = band < 0
                ? Fares.discounted(fares.routePrices[route], false, profile)
                : (geography.nearEilat[from] || geography.nearEilat[to] ? eilatPrices : busPrices)[band];
        after.set(before.paid + price, isShort ? freeUntil(departs) : NEVER, NONE, 0);
    }

    private int freeUntil(int departs) {
        // Free changes are worth nothing to someone who doesn't pay, and nothing past the last arrival.
        return shortPrice == 0 ? NEVER : Math.min(limit, departs + Fares.FREE_CHANGE_SECONDS);
    }

    private int trainPrice(int from, int to) {
        int index = Arrays.binarySearch(
                fares.stationPairs, Fares.stationPair(timetable.stopCode[from], timetable.stopCode[to]));
        return index >= 0
                ? Fares.discounted(fares.stationPairPrices[index], true, profile)
                : trainPrices[geography.band(from, to, geography.trainEdges)];
    }

    private void board(
            int walk, int line, int route, int position, int stop, int spare, boolean isTrain, boolean onePrice) {
        int ready = walks.time(walk) + spare;
        while (planner.findTrip(line, position, ready)) {
            int departs = planner.foundTime;
            Boarded ride = slot(boardedCount);
            walks.read(walk, ride);
            boolean isFree = isTrain ? ride.trainFrom >= 0 : departs <= ride.freeUntil;
            int least = isTrain && isFree ? leastTotalByRide(ride) : ride.paid + (isFree ? 0 : leastPrice);
            if (!isWorthwhile(stop, departs, least)) {
                return;
            }
            ride.trip = planner.foundTrip;
            ride.day = planner.foundDay;
            ride.delay = planner.foundDelay;
            ride.shift = planner.foundShift();
            ride.position = position;
            ride.stop = stop;
            ride.walk = walk;
            ride.departs = departs;
            if (onePrice) {
                pay(ride, route, false, stop, stop, departs);
                ride.paidAfter = after.paid;
                ride.freeUntilAfter = after.freeUntil;
            }
            addBoarded(position, isTrain, onePrice);
            // A later bus can be the cheaper choice, because the free change then ends later.
            boolean startsFreeChange = !isTrain
                    && !isFree
                    && shortPrice > 0
                    && (!hasOnePrice(route) || fares.isShortRide(fares.routePrices[route]));
            int lastArrival = ride.paid + leastPrice == bestPrice ? bestArrival : limit;
            if (!startsFreeChange || departs + Fares.FREE_CHANGE_SECONDS >= lastArrival) {
                return;
            }
            ready = departs + 1;
        }
    }

    private Boarded slot(int index) {
        if (index == boarded.length) {
            boarded = Arrays.copyOf(boarded, index * 2);
        }
        if (boarded[index] == null) {
            boarded[index] = new Boarded();
        }
        return boarded[index];
    }

    /** Keeps the ride in the next free slot, unless another one covers it. */
    private void addBoarded(int position, boolean isTrain, boolean onePrice) {
        Boarded ride = boarded[boardedCount];
        int time = timetable.departure(ride.trip, position) + ride.shift;
        for (int slot = 0; slot < boardedCount; slot++) {
            if (covers(boarded[slot], ride, time, position, isTrain, onePrice)) {
                return;
            }
        }
        for (int slot = boardedCount - 1; slot >= 0; slot--) {
            Boarded other = boarded[slot];
            if (covers(
                    ride,
                    other,
                    timetable.departure(other.trip, position) + other.shift,
                    position,
                    isTrain,
                    onePrice)) {
                boardedCount--;
                boarded[slot] = boarded[boardedCount];
                boarded[boardedCount] = ride;
                boarded[boardedCount + 1] = other;
            }
        }
        boardedCount++;
    }

    /** Whether one ride on a line makes another needless, given when the other is at this stop. */
    private boolean covers(
            Boarded ride, Boarded other, int otherTime, int position, boolean isTrain, boolean onePrice) {
        if (timetable.departure(ride.trip, position) + ride.shift > otherTime) {
            return false;
        }
        if (onePrice) {
            return isAsGood(
                    ride.paidAfter, ride.freeUntilAfter, NONE, 0, other.paidAfter, other.freeUntilAfter, NONE, 0);
        }
        if (ride.stop != other.stop) {
            // The one that boards later may pay for a shorter distance.
            return false;
        }
        int most = !isTrain && other.departs > ride.departs && other.departs > other.freeUntil ? shortPrice : 0;
        return isAsGood(
                ride.paid + most,
                ride.freeUntil,
                ride.trainFrom,
                ride.paidBeforeTrain + most,
                other.paid,
                other.freeUntil,
                other.trainFrom,
                other.paidBeforeTrain);
    }

    private static synchronized Geography geographyOf(Timetable timetable) {
        if (sharedGeography == null || sharedGeography.timetable != timetable) {
            sharedGeography = new Geography(timetable);
        }
        return sharedGeography;
    }

    /** Distances between stops, fast enough to weigh millions of rides. */
    private static final class Geography {
        final Timetable timetable;
        final boolean[] nearEilat;
        final boolean[] hasTrains;
        final double[] busEdges = edges(Fares.BUS_BANDS_KM);
        final double[] trainEdges = edges(Fares.TRAIN_BANDS_KM);
        // The stops as points on a sphere with a radius of 1.
        private final double[] x;
        private final double[] y;
        private final double[] z;
        // By pattern: 0 is not known yet, 1 is short and 2 isn't.
        private final byte[] length;

        Geography(Timetable timetable) {
            this.timetable = timetable;
            int stops = timetable.stopCount();
            nearEilat = new boolean[stops];
            hasTrains = new boolean[stops];
            x = new double[stops];
            y = new double[stops];
            z = new double[stops];
            for (int stop = 0; stop < stops; stop++) {
                double lat = Math.toRadians(timetable.stopLat[stop] / 1e6);
                double lon = Math.toRadians(timetable.stopLon[stop] / 1e6);
                x[stop] = Math.cos(lat) * Math.cos(lon);
                y[stop] = Math.cos(lat) * Math.sin(lon);
                z[stop] = Math.sin(lat);
                nearEilat[stop] = Fares.isNearEilat(timetable, stop);
            }
            length = new byte[timetable.patternRoute.length];
            for (int pattern = 0; pattern < length.length; pattern++) {
                if (timetable.routeType[timetable.patternRoute[pattern]] == 2) {
                    for (int i = 0; i < timetable.patternLength(pattern); i++) {
                        hasTrains[timetable.stopAt(pattern, i)] = true;
                    }
                }
            }
        }

        private static double[] edges(double[] kilometres) {
            double[] result = new double[kilometres.length];
            for (int i = 0; i < result.length; i++) {
                double half = Math.sin(kilometres[i] / EARTH_KM / 2);
                result[i] = 4 * half * half;
            }
            return result;
        }

        int band(int from, int to, double[] edges) {
            double dx = x[from] - x[to];
            double dy = y[from] - y[to];
            double dz = z[from] - z[to];
            double squared = dx * dx + dy * dy + dz * dz;
            int band = 0;
            while (band < edges.length && squared > edges[band]) {
                band++;
            }
            return band;
        }

        /** Whether every ride on a pattern is up to 15 km, and at one price. */
        boolean isShort(Timetable timetable, int pattern) {
            if (length[pattern] == 0) {
                length[pattern] = 1;
                int stops = timetable.patternLength(pattern);
                for (int i = 0; i < stops && length[pattern] == 1; i++) {
                    int from = timetable.stopAt(pattern, i);
                    for (int k = i; k < stops; k++) {
                        int to = timetable.stopAt(pattern, k);
                        if (nearEilat[from] != nearEilat[to] || band(from, to, busEdges) > 0) {
                            length[pattern] = 2;
                            break;
                        }
                    }
                }
            }
            return length[pattern] == 1;
        }
    }
}
