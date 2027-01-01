package com.derech.app;

import java.util.Arrays;

/**
 * Works out what a route costs, by the Ministry of Transport's rules.
 *
 * <p>Each ride is priced by the straight line between its stops. Rides up to 15 km that follow each
 * other within 90 minutes count as one, on anything but Israel Railways. Trains have prices of their
 * own, and changing between trains counts as one journey.
 */
final class Fares {
    /** What the passenger pays. */
    static final int FULL = 0;

    static final int HALF = 1;
    static final int STUDENT = 2;
    static final int PASS = 3;
    static final int HIDDEN = 4;

    static final double[] BUS_BANDS_KM = {15, 40, 120, 225};
    static final double[] TRAIN_BANDS_KM = {15, 40, 75, 120};
    static final int FREE_CHANGE_SECONDS = 90 * 60;

    // The Ministry's price list of December 2026, for timetables imported without one. New prices are
    // due on 25 January 2027.
    private static final Fares BUILT_IN = new Fares(
            new int[] {800, 1450, 1900, 3050, 8732},
            new int[] {677, 1228, 1610, 2584, 7400},
            new int[] {1150, 2100, 2700, 3050, 5250},
            null,
            new int[0],
            new int[0]);
    private static final int BUILT_IN_UNTIL = GtfsImporter.epochDay(20270125);

    // Prices are in agorot, one for each distance band.
    final int[] busPrices;
    // Around Eilat there is no VAT.
    final int[] eilatPrices;
    final int[] trainPrices;
    // Price of a whole line whatever the distance, by route, or -1.
    final int[] routePrices;
    // Pairs of station codes (first << 16 | second), sorted, and the price of each.
    final int[] stationPairs;
    final int[] stationPairPrices;

    Fares(
            int[] busPrices,
            int[] eilatPrices,
            int[] trainPrices,
            int[] routePrices,
            int[] stationPairs,
            int[] stationPairPrices) {
        this.busPrices = busPrices;
        this.eilatPrices = eilatPrices;
        this.trainPrices = trainPrices;
        this.routePrices = routePrices;
        this.stationPairs = stationPairs;
        this.stationPairPrices = stationPairPrices;
    }

    static final class Price {
        // By leg. Changes that cost nothing extra are 0.
        final int[] byLeg;
        final boolean[] isTrain;
        // False if a ride is so close to the edge of a distance band that it may cost more or less.
        boolean exact = true;
        // When the free change ends after the last ride, or 0.
        long freeUntil;
        // Where a train journey still going on after the last ride began, or -1, and its price.
        int trainFrom = -1;
        int trainPrice;

        Price(int legs) {
            byLeg = new int[legs];
            isTrain = new boolean[legs];
        }

        int total(int profile) {
            int total = 0;
            for (int leg = 0; leg < byLeg.length; leg++) {
                total += of(leg, profile);
            }
            return total;
        }

        int of(int leg, int profile) {
            return discounted(byLeg[leg], isTrain[leg], profile);
        }
    }

    static int discounted(int price, boolean isTrain, int profile) {
        switch (profile) {
            case HALF:
                return Math.round(price / 2f);
            case STUDENT:
                return Math.round(price * 2 / 3f);
            case PASS:
                return isTrain ? price : 0;
            default:
                return price;
        }
    }

    static Fares of(Timetable timetable) {
        return timetable.fares == null ? BUILT_IN : timetable.fares;
    }

    /** Returns null for a trip that has no rides, or that starts in the middle of one. */
    static Price priceOf(Timetable timetable, Trip trip) {
        return trip.rideCount() == 0 || trip.startStop >= 0 ? null : priceOf(timetable, trip, 0);
    }

    /**
     * Prices the rides of any trip.
     *
     * @param freeUntil when a free change from an earlier ride ends, or 0
     */
    static Price priceOf(Timetable timetable, Trip trip, long freeUntil) {
        Fares fares = of(timetable);
        Price price = new Price(trip.legs.size());
        int trainStart = -1;
        for (int i = 0; i < trip.legs.size(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (leg.walk) {
                continue;
            }
            int route = timetable.routeOf(leg.line);
            if (timetable.routeType[route] == 2) {
                // Pay once, from the first station to the last.
                int first = trainStart < 0 ? i : trainStart;
                price.byLeg[first] = fares.trainPrice(timetable, trip.legs.get(first).fromStop, leg.toStop, price);
                price.isTrain[i] = true;
                trainStart = first;
                freeUntil = 0;
            } else {
                int cost = fares.busPrice(timetable, route, leg.fromStop, leg.toStop, price);
                if (!fares.isShortRide(cost)) {
                    freeUntil = 0;
                } else if (leg.from <= freeUntil) {
                    cost = 0;
                } else {
                    freeUntil = leg.from + FREE_CHANGE_SECONDS;
                }
                price.byLeg[i] = cost;
                trainStart = -1;
            }
            price.exact &= fares != BUILT_IN || leg.day < BUILT_IN_UNTIL;
        }
        price.freeUntil = freeUntil;
        if (trainStart >= 0) {
            price.trainFrom = trip.legs.get(trainStart).fromStop;
            price.trainPrice = price.byLeg[trainStart];
        }
        return price;
    }

    /** When the free change ends after the first rides of a trip, or 0. */
    static long freeUntilAfter(Timetable timetable, Trip trip, int rides) {
        Trip soFar = new Trip();
        soFar.legs.addAll(trip.rides().subList(0, rides));
        return priceOf(timetable, soFar, 0).freeUntil;
    }

    /** Whether a price is that of a ride with a free change. */
    boolean isShortRide(int price) {
        return price == busPrices[0] || price == eilatPrices[0];
    }

    private int busPrice(Timetable timetable, int route, int from, int to, Price price) {
        if (routePrices != null && routePrices[route] >= 0) {
            return routePrices[route];
        }
        int band = band(kilometres(timetable, from, to), BUS_BANDS_KM, price);
        return isNearEilat(timetable, from) || isNearEilat(timetable, to) ? eilatPrices[band] : busPrices[band];
    }

    private int trainPrice(Timetable timetable, int from, int to, Price price) {
        int index = Arrays.binarySearch(stationPairs, stationPair(timetable.stopCode[from], timetable.stopCode[to]));
        return index >= 0
                ? stationPairPrices[index]
                : trainPrices[band(kilometres(timetable, from, to), TRAIN_BANDS_KM, price)];
    }

    static int stationPair(int from, int to) {
        return from << 16 | to;
    }

    private int band(double kilometres, double[] edges, Price price) {
        // Some city lines have one price even where they are a little over 15 km. Without the
        // Ministry's list of those, leave more room for doubt.
        double doubt = this == BUILT_IN ? 3 : 0.5;
        int band = 0;
        for (double edge : edges) {
            if (kilometres > edge) {
                band++;
            }
            price.exact &= Math.abs(kilometres - edge) > doubt;
        }
        return band;
    }

    private static double kilometres(Timetable timetable, int from, int to) {
        double lat1 = Math.toRadians(timetable.stopLat[from] / 1e6);
        double lat2 = Math.toRadians(timetable.stopLat[to] / 1e6);
        double halfLat = Math.sin((lat2 - lat1) / 2);
        double halfLon = Math.sin(Math.toRadians((timetable.stopLon[to] - timetable.stopLon[from]) / 1e6) / 2);
        return 2 * 6371 * Math.asin(Math.sqrt(halfLat * halfLat + Math.cos(lat1) * Math.cos(lat2) * halfLon * halfLon));
    }

    /** Eilat and the villages beside it, but not the stops in the hills to the west. */
    static boolean isNearEilat(Timetable timetable, int stop) {
        int lat = timetable.stopLat[stop];
        return lat < 29600000 || lat < 29712000 && timetable.stopLon[stop] > 34950000;
    }

    /** The price of a trip and of each of its rides, or null if there is nothing to show. */
    static Json view(Timetable timetable, Trip trip, int profile) {
        Price price = profile == HIDDEN || trip.midway ? null : priceOf(timetable, trip);
        if (price == null) {
            return null;
        }
        Json rides = Json.array();
        for (int i = 0; i < trip.legs.size(); i++) {
            if (!trip.legs.get(i).walk) {
                rides.add(describeLeg(price, i, profile));
            }
        }
        String label = label(timetable, trip, profile);
        return Json.object()
                .put("text", label.isEmpty() ? "On your pass" : label)
                .put("agorot", price.total(profile))
                .put("rides", rides);
    }

    /** For example "₪14.50" or "about ₪14.50". Empty if there is nothing to pay or to show. */
    static String label(Timetable timetable, Trip trip, int profile) {
        Price price = profile == HIDDEN || trip.midway ? null : priceOf(timetable, trip);
        if (price == null || price.total(profile) == 0) {
            return "";
        }
        return (price.exact ? "" : "about ") + format(price.total(profile));
    }

    /**
     * The price of the buses before a ride in someone's car and after it, either of which may be null.
     * Null if there is nothing to pay or to show.
     */
    static String labelWithRide(Timetable timetable, Trip before, Trip after, int profile) {
        if (profile == HIDDEN) {
            return null;
        }
        int total = 0;
        boolean isExact = true;
        long freeUntil = 0;
        for (Trip trip : new Trip[] {before, after}) {
            if (trip != null) {
                Price price = priceOf(timetable, trip, freeUntil);
                total += price.total(profile);
                isExact &= price.exact;
                freeUntil = price.freeUntil;
            }
        }
        return total == 0 ? null : (isExact ? "" : "about ") + format(total);
    }

    /** What one ride of several adds to the price. */
    private static String describeLeg(Price price, int index, int profile) {
        if (price.of(index, profile) > 0) {
            return format(price.of(index, profile));
        }
        if (price.byLeg[index] > 0) {
            return "On your pass";
        }
        return price.isTrain[index] ? "Same ticket" : "Free change";
    }

    /** For example "₪6.50 less" or "about ₪8 more". Empty if there is no difference, or it isn't known. */
    static String describeDifference(Timetable timetable, Trip trip, Trip other, int profile) {
        if (profile == HIDDEN || trip.midway || other.midway || trip.startStop >= 0 || other.startStop >= 0) {
            return "";
        }
        Price price = priceOf(timetable, trip, 0);
        Price otherPrice = priceOf(timetable, other, 0);
        int more = price.total(profile) - otherPrice.total(profile);
        return more == 0
                ? ""
                : (price.exact && otherPrice.exact ? "" : "about ")
                        + format(Math.abs(more))
                        + (more > 0 ? " more" : " less");
    }

    static String format(int agorot) {
        int rest = agorot % 100;
        return "₪" + agorot / 100 + (rest == 0 ? "" : "." + (rest < 10 ? "0" : "") + rest);
    }
}
