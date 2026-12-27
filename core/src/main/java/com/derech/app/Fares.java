package com.derech.app;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Works out what a trip costs, in agorot. */
final class Fares {
    static final int NO_DISCOUNT = 0;
    static final int HALF_PRICE = 1;
    static final int STUDENT = 2;
    static final int MONTHLY_PASS = 3;
    static final int FREE = 4;

    private static final int MAGIC = 0x46415245;
    private static final int[] BUS_KM = {15, 40, 120, 225};
    private static final int[] TRAIN_KM = {15, 40, 75, 120};
    private static final int TRAIN = 2;
    private static final int FREE_CHANGE_SECONDS = 90 * 60;
    // How near a boundary a price by distance may turn out to be the next one.
    private static final double UNSURE_KM = 0.5;

    int[] bus = {800, 1450, 1900, 3050, 8732};
    int[] eilat = {677, 1228, 1610, 2584, 7400};
    int[] train = {1150, 2100, 2700, 3050, 5250};
    // Lines with one price for any distance, by the Ministry's route number.
    final Map<Integer, Integer> lines = new HashMap<>();
    // Prices between two stations, by both stop codes.
    final Map<Long, Integer> stations = new HashMap<>();

    /** The price of one ride. */
    private static final class Price {
        int agorot;
        boolean about;
        boolean freeChange;
    }

    static long pair(int from, int to) {
        return (long) from << 32 | to;
    }

    byte[] save() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        for (int[] prices : new int[][] {bus, eilat, train}) {
            for (int price : prices) {
                output.writeInt(price);
            }
        }
        output.writeInt(lines.size());
        for (Map.Entry<Integer, Integer> line : lines.entrySet()) {
            output.writeInt(line.getKey());
            output.writeInt(line.getValue());
        }
        output.writeInt(stations.size());
        for (Map.Entry<Long, Integer> station : stations.entrySet()) {
            output.writeLong(station.getKey());
            output.writeInt(station.getValue());
        }
        return bytes.toByteArray();
    }

    static Fares load(byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        if (buffer.getInt() != MAGIC) {
            throw new IOException("damaged prices");
        }
        Fares fares = new Fares();
        for (int[] prices : new int[][] {fares.bus, fares.eilat, fares.train}) {
            for (int i = 0; i < prices.length; i++) {
                prices[i] = buffer.getInt();
            }
        }
        for (int i = buffer.getInt(); i > 0; i--) {
            int line = buffer.getInt();
            fares.lines.put(line, buffer.getInt());
        }
        for (int i = buffer.getInt(); i > 0; i--) {
            long station = buffer.getLong();
            fares.stations.put(station, buffer.getInt());
        }
        return fares;
    }

    private static double kilometres(Timetable timetable, int from, int to) {
        double lat1 = Math.toRadians(timetable.stopLat[from] / 1e6);
        double lat2 = Math.toRadians(timetable.stopLat[to] / 1e6);
        double lat = Math.sin((lat2 - lat1) / 2);
        double lon = Math.sin(Math.toRadians((timetable.stopLon[to] - timetable.stopLon[from]) / 1e6) / 2);
        return 2 * 6371 * Math.asin(Math.sqrt(lat * lat + Math.cos(lat1) * Math.cos(lat2) * lon * lon));
    }

    private static boolean isEilat(Timetable timetable, int stop) {
        double lat = timetable.stopLat[stop] / 1e6;
        return lat < 29.6 || lat < 29.712 && timetable.stopLon[stop] / 1e6 > 34.95;
    }

    private static Price byDistance(int[] prices, int[] bands, double kilometres) {
        Price price = new Price();
        int band = 0;
        while (band < bands.length && kilometres > bands[band]) {
            band++;
        }
        price.agorot = prices[band];
        for (int edge : bands) {
            price.about |= Math.abs(kilometres - edge) < UNSURE_KM;
        }
        return price;
    }

    private Price trainPrice(Timetable timetable, int from, int to) {
        Integer known = stations.get(pair(timetable.stopCode[from], timetable.stopCode[to]));
        if (known == null) {
            return byDistance(train, TRAIN_KM, kilometres(timetable, from, to));
        }
        Price price = new Price();
        price.agorot = known;
        return price;
    }

    private Price busPrice(Timetable timetable, Trip.Leg leg) {
        Integer known = lines.get(timetable.routeNumber[timetable.routeOf(leg.line)]);
        if (known != null) {
            Price price = new Price();
            price.agorot = known;
            return price;
        }
        boolean south = isEilat(timetable, leg.fromStop) || isEilat(timetable, leg.toStop);
        return byDistance(south ? eilat : bus, BUS_KM, kilometres(timetable, leg.fromStop, leg.toStop));
    }

    /** The price of each ride, or null for a train that continues the one before it. */
    private Price[] prices(Timetable timetable, List<Trip.Leg> rides) {
        Price[] prices = new Price[rides.size()];
        // When the first of the short rides that share one fare was boarded.
        long changesFrom = Long.MIN_VALUE / 2;
        for (int i = 0; i < prices.length; i++) {
            Trip.Leg ride = rides.get(i);
            if (isTrain(timetable, ride)) {
                int last = i;
                while (last + 1 < prices.length && isTrain(timetable, rides.get(last + 1))) {
                    last++;
                }
                prices[i] = trainPrice(timetable, ride.fromStop, rides.get(last).toStop);
                i = last;
                changesFrom = Long.MIN_VALUE / 2;
                continue;
            }
            prices[i] = busPrice(timetable, ride);
            boolean isShort = prices[i].agorot <= bus[0];
            if (!isShort) {
                changesFrom = Long.MIN_VALUE / 2;
            } else if (ride.from - changesFrom <= FREE_CHANGE_SECONDS) {
                prices[i].agorot = 0;
                prices[i].freeChange = true;
            } else {
                changesFrom = ride.from;
            }
        }
        return prices;
    }

    private static boolean isTrain(Timetable timetable, Trip.Leg leg) {
        return timetable.routeType[timetable.routeOf(leg.line)] == TRAIN;
    }

    private static int discounted(int agorot, boolean train, int discount) {
        switch (discount) {
            case HALF_PRICE:
                return Math.round(agorot / 2f);
            case STUDENT:
                return Math.round(agorot * 2 / 3f);
            case MONTHLY_PASS:
                return train ? agorot : 0;
            case FREE:
                return 0;
            default:
                return agorot;
        }
    }

    static String format(int agorot) {
        int rest = agorot % 100;
        return "₪" + agorot / 100 + (rest == 0 ? "" : "." + (rest < 10 ? "0" : "") + rest);
    }

    /** How much more a trip costs than another, in agorot, or 0 if either is unknown. */
    int difference(Timetable timetable, Trip trip, Trip other, int discount) {
        int price = total(timetable, trip, discount);
        int otherPrice = total(timetable, other, discount);
        return price < 0 || otherPrice < 0 ? 0 : price - otherPrice;
    }

    /** The price of a trip in agorot, or -1 if it can't be told. */
    private int total(Timetable timetable, Trip trip, int discount) {
        if (trip.midway || discount == FREE) {
            return -1;
        }
        List<Trip.Leg> rides = trip.rides();
        Price[] prices = prices(timetable, rides);
        int total = 0;
        for (int i = 0; i < prices.length; i++) {
            if (prices[i] != null) {
                total += discounted(prices[i].agorot, isTrain(timetable, rides.get(i)), discount);
            }
        }
        return total;
    }

    /** The price of a trip and of each of its rides, or null if it can't be told. */
    Json of(Timetable timetable, Trip trip, int discount) {
        List<Trip.Leg> rides = trip.rides();
        if (trip.midway || discount == FREE || rides.isEmpty()) {
            return null;
        }
        Price[] prices = prices(timetable, rides);
        Json parts = Json.array();
        int total = 0;
        boolean about = false;
        for (int i = 0; i < prices.length; i++) {
            Price price = prices[i];
            if (price == null) {
                parts.add("Same ticket");
                continue;
            }
            int agorot = discounted(price.agorot, isTrain(timetable, rides.get(i)), discount);
            total += agorot;
            about |= price.about && agorot > 0;
            parts.add(
                    price.freeChange
                            ? "Free change"
                            : discount == MONTHLY_PASS && agorot == 0
                                    ? "On your pass"
                                    : (price.about ? "about " : "") + format(agorot));
        }
        String text = total == 0 ? "On your pass" : (about ? "about " : "") + format(total);
        return Json.object().put("text", text).put("agorot", total).put("rides", parts);
    }
}
