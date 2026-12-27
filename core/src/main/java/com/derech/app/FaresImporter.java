package com.derech.app;

import java.io.IOException;

/** Reads prices from the Ministry of Transport's GTFS feed. */
final class FaresImporter {
    // Fare numbers in the feed: 20x for buses, 21x for trains, 22x around Eilat.
    private static final int[] BUS = {201, 202, 204, 205, 206};
    private static final int[] EILAT = {221, 222, 224, 225, 226};
    private static final int[] TRAIN = {211, 212, 213, 214, 215};

    static PriceList read(GtfsImporter.GtfsSource zip) throws IOException {
        int[] price = new int[1000];
        CsvReader csv = new CsvReader(zip.open("fare_attributes.txt"));
        int id = csv.column("fare_id");
        int amount = csv.column("price");
        while (csv.next()) {
            int fare = csv.integer(id, 0);
            if (fare > 0 && fare < price.length) {
                price[fare] = (int) Math.round(Double.parseDouble(csv.text(amount).trim()) * 100);
            }
        }
        csv.close();
        PriceList list = new PriceList();
        use(price, BUS, list.bus);
        use(price, EILAT, list.eilat);
        use(price, TRAIN, list.train);

        csv = new CsvReader(zip.open("fare_rules.txt"));
        id = csv.column("fare_id");
        int route = csv.column("route_id");
        int from = csv.column("origin_id");
        int to = csv.column("destination_id");
        while (csv.next()) {
            int fare = csv.integer(id, 0);
            if (fare <= 0 || fare >= price.length || price[fare] == 0) {
                continue;
            }
            int line = csv.integer(route, -1);
            int origin = csv.integer(from, -1);
            int destination = csv.integer(to, -1);
            if (line >= 0 && origin < 0 && destination < 0) {
                list.lines.put(line, price[fare]);
            } else if (fare / 10 == 21 && origin >= 0 && destination >= 0) {
                list.stations.put(PriceList.pair(origin, destination), price[fare]);
            }
        }
        csv.close();
        return list;
    }

    private static void use(int[] price, int[] numbers, int[] target) throws IOException {
        for (int i = 0; i < numbers.length; i++) {
            if (price[numbers[i]] <= 0) {
                throw new IOException("the timetable file has no price number " + numbers[i]);
            }
            target[i] = price[numbers[i]];
        }
    }
}
