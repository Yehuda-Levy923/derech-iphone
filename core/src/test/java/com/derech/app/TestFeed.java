package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds a small timetable from made-up GTFS files. */
final class TestFeed implements GtfsImporter.GtfsSource {
    static final int SUNDAY = GtfsImporter.epochDay(20260607);

    private final Map<String, StringBuilder> files = new LinkedHashMap<>();
    private int lines;

    TestFeed() {
        add("agency.txt", "agency_id,agency_name");
        add("agency.txt", "3,אגד");
        add("routes.txt", "route_id,agency_id,route_short_name,route_long_name,route_desc,route_type,route_color");
        add("calendar.txt", "service_id,sunday,monday,tuesday,wednesday,thursday,friday,saturday,start_date,end_date");
        add("calendar.txt", "daily,1,1,1,1,1,1,1,20260601,20260630");
        add("calendar.txt", "sunday,1,0,0,0,0,0,0,20260601,20260630");
        add("trips.txt", "route_id,service_id,trip_id,direction_id,shape_id");
        add("stops.txt", "stop_id,stop_code,stop_name,stop_desc,stop_lat,stop_lon,parent_station");
        add("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type");
    }

    /** The Ministry's price list of December 2026. */
    TestFeed prices() {
        add("fare_attributes.txt", "fare_id,price");
        String[] prices = {
            "201,8.00", "202,14.50", "204,19.00", "205,30.50", "206,87.32",
            "211,11.50", "212,21.00", "213,27.00", "214,30.50", "215,52.50",
            "221,6.77", "222,12.28", "224,16.10", "225,25.84", "226,74.00"
        };
        for (String price : prices) {
            add("fare_attributes.txt", price);
        }
        add("fare_rules.txt", "fare_id,route_id,origin_id,destination_id");
        return this;
    }

    TestFeed fareRule(int fare, String line, String from, String to) {
        add("fare_rules.txt", fare + "," + line + "," + from + "," + to);
        return this;
    }

    private void add(String file, String row) {
        files.computeIfAbsent(file, name -> new StringBuilder()).append(row).append('\n');
    }

    /** The code is also the stop's id. */
    TestFeed stop(int code, double lat, double lon) {
        add("stops.txt", code + "," + code + ",Stop " + code + ",," + lat + "," + lon + ",");
        return this;
    }

    /**
     * Adds a line with one trip for each departure.
     *
     * @param minutes from each stop to the next
     */
    TestFeed line(String number, String service, int[] stops, int minutes, String... departures) {
        return line(number, service, 3, stops, minutes, departures);
    }

    TestFeed train(int[] stops, int minutes, String... departures) {
        return line("", "daily", 2, stops, minutes, departures);
    }

    private TestFeed line(String number, String service, int type, int[] stops, int minutes, String... departures) {
        lines++;
        add("routes.txt", lines + ",3," + number + ",,," + type + ",");
        for (String departure : departures) {
            String trip = lines + "-" + departure;
            add("trips.txt", lines + "," + service + "," + trip + ",0,");
            String[] parts = departure.split(":");
            int time = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
            for (int i = 0; i < stops.length; i++) {
                String text = String.format("%02d:%02d:00", time / 60, time % 60);
                add("stop_times.txt", trip + "," + text + "," + text + "," + stops[i] + "," + (i + 1) + ",0,0");
                time += minutes;
            }
        }
        return this;
    }

    Timetable build() throws IOException {
        File file = File.createTempFile("timetable", ".bin");
        try {
            GtfsImporter.build(this, file, SUNDAY - 1, 14, 0, null);
            Timetable timetable = Timetable.read(ByteBuffer.wrap(Files.readAllBytes(file.toPath())));
            if (files.containsKey("fare_attributes.txt")) {
                timetable.fares = priceList().of(timetable);
            }
            return timetable;
        } finally {
            file.delete();
        }
    }

    PriceList priceList() throws IOException {
        return FaresImporter.read(this);
    }

    @Override
    public InputStream open(String name) {
        StringBuilder text = files.get(name);
        return text == null ? null : new ByteArrayInputStream(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public long size(String name) {
        return files.containsKey(name) ? files.get(name).length() : -1;
    }

    @Override
    public void close() {}
}
