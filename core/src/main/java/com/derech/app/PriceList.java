package com.derech.app;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** The Ministry's prices in agorot, in the file that is downloaded beside the timetable. */
final class PriceList {
    private static final int MAGIC = 0x46415245;

    // One for each distance band.
    final int[] bus = new int[5];
    final int[] eilat = new int[5];
    final int[] train = new int[5];
    // Lines with one price for any distance, by the Ministry's route number.
    final Map<Integer, Integer> lines = new HashMap<>();
    // Prices between two stations, by both stop codes.
    final Map<Long, Integer> stations = new HashMap<>();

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

    static PriceList load(byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        if (buffer.getInt() != MAGIC) {
            throw new IOException("damaged prices");
        }
        PriceList list = new PriceList();
        for (int[] prices : new int[][] {list.bus, list.eilat, list.train}) {
            for (int i = 0; i < prices.length; i++) {
                prices[i] = buffer.getInt();
            }
        }
        for (int i = buffer.getInt(); i > 0; i--) {
            int line = buffer.getInt();
            list.lines.put(line, buffer.getInt());
        }
        for (int i = buffer.getInt(); i > 0; i--) {
            long station = buffer.getLong();
            list.stations.put(station, buffer.getInt());
        }
        return list;
    }

    /** The same prices by the routes and stops of a timetable. */
    Fares of(Timetable timetable) {
        int[] routes = new int[timetable.routeNumber.length];
        for (int route = 0; route < routes.length; route++) {
            routes[route] = lines.getOrDefault(timetable.routeNumber[route], -1);
        }
        long[] pairs = new long[stations.size()];
        int count = 0;
        for (Map.Entry<Long, Integer> station : stations.entrySet()) {
            int pair = Fares.stationPair((int) (station.getKey() >> 32), station.getKey().intValue());
            pairs[count++] = (long) pair << 32 | station.getValue();
        }
        Arrays.sort(pairs);
        int[] stationPairs = new int[count];
        int[] stationPairPrices = new int[count];
        for (int i = 0; i < count; i++) {
            stationPairs[i] = (int) (pairs[i] >> 32);
            stationPairPrices[i] = (int) pairs[i];
        }
        return new Fares(bus, eilat, train, routes, stationPairs, stationPairPrices);
    }
}
