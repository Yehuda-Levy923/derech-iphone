package com.derech.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Turns the Ministry of Transport's timetable zip into the files that the app downloads. */
public final class BuildTimetable {
    private static final int DAYS = 35;

    /**
     * @param args the zip, the folder for the results and, for old zips, the first day as yyyymmdd
     */
    public static void main(String[] args) throws IOException {
        File zip = new File(args[0]);
        File folder = new File(args[1]);
        int today = args.length > 2
                ? GtfsImporter.epochDay(Integer.parseInt(args[2]))
                : IsraelTime.dayOf(System.currentTimeMillis() / 1000);
        File timetable = new File(folder, "timetable.bin");
        // Yesterday's trips can still be on the road.
        GtfsImporter.build(new GtfsImporter.LocalZip(zip), timetable, today - 1, DAYS, zip.lastModified(), null);
        GtfsImporter.LocalZip source = new GtfsImporter.LocalZip(zip);
        try {
            byte[] fares = FaresImporter.read(source).save();
            Files.write(new File(folder, "fares.bin").toPath(), fares);
            System.out.println("timetable " + timetable.length() + " bytes, prices " + fares.length + " bytes");
        } finally {
            source.close();
        }
    }
}
