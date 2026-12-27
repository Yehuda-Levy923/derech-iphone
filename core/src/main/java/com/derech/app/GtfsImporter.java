package com.derech.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Converts the Ministry of Transport's GTFS feed into the compact format that {@link Timetable}
 * loads.
 */
final class GtfsImporter {
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final GtfsSource zip;
    private final Progress progress;
    private final int baseDay;
    private final int horizon;
    private long totalBytes;
    private long doneBytes;
    private final Timetable timetable = new Timetable();

    // Strings are pooled as UTF-8 and referred to by index.
    private byte[] textBytes = new byte[1 << 20];
    private int textLength;
    private final IntList textStart = new IntList(1 << 16);
    private final HashMap<String, Integer> textIds = new HashMap<>();

    int stopTimeRows;
    int tripsRead;
    int tripsKept;
    int tripsSplit;
    int tripsUnusable;

    private LongIntMap agencyIds;
    private LongIntMap routeIds;
    private LongIntMap serviceIds;
    private LongIntMap tripIds;
    private LongIntMap stopIds;

    private long[] serviceMask = new long[1024];
    private int serviceCount;

    private int[] tripRoute;
    private int[] tripDirection;
    private long[] tripDays;
    private long[] tripShapeHash;

    private final HashMap<String, Integer> cityIds = new HashMap<>();
    private final IntList cityNames = new IntList(1500);
    private long[] stopHash;

    private int[] rowStop = new int[256];
    private int[] rowArrival = new int[256];
    private int[] rowDeparture = new int[256];
    private int[] rowDistance = new int[256];
    private int[] rowSequence = new int[256];
    private byte[] rowFlags = new byte[256];
    private int rowCount;

    private final LongIntMap patternIds = new LongIntMap(12000);
    private final LongIntMap profileIds = new LongIntMap(60000);
    private final LongIntMap uniqueTripIds = new LongIntMap(200000);
    private final IntList patternRoute = new IntList(12000);
    private final IntList patternDirection = new IntList(12000);
    private final IntList patternStart = new IntList(12000);
    private final IntList patternStop = new IntList(400000);
    private final IntList patternDistance = new IntList(400000);
    private final IntList patternFlags = new IntList(400000);
    private long[] patternShapeHash = new long[12000];
    private final IntList profileStart = new IntList(60000);
    private final IntList profileArrival = new IntList(1 << 20);
    private final IntList profileDeparture = new IntList(1 << 20);
    private final IntList uniquePattern = new IntList(200000);
    private final IntList uniqueStart = new IntList(200000);
    private final IntList uniqueProfile = new IntList(200000);
    private long[] uniqueDays = new long[200000];

    interface Progress {
        void onProgress(String what, int percent);

        boolean isCancelled();
    }

    interface GtfsSource {
        InputStream open(String name) throws IOException;

        long size(String name);

        void close() throws IOException;
    }

    static final class LocalZip implements GtfsSource {
        private final ZipFile zip;

        LocalZip(File file) throws IOException {
            zip = new ZipFile(file);
        }

        private ZipEntry entry(String name) {
            ZipEntry entry = zip.getEntry(name);
            if (entry != null) {
                return entry;
            }
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry candidate = entries.nextElement();
                if (candidate.getName().endsWith("/" + name)) {
                    return candidate;
                }
            }
            return null;
        }

        @Override
        public InputStream open(String name) throws IOException {
            ZipEntry entry = entry(name);
            return entry == null ? null : zip.getInputStream(entry);
        }

        @Override
        public long size(String name) {
            ZipEntry entry = entry(name);
            return entry == null ? -1 : entry.getSize();
        }

        @Override
        public void close() throws IOException {
            zip.close();
        }
    }

    static final String[] FILES = {
        "agency.txt",
        "routes.txt",
        "calendar.txt",
        "calendar_dates.txt",
        "trips.txt",
        "stops.txt",
        "stop_times.txt",
        "shapes.txt",
        "translations.txt"
    };

    static final class Cancelled extends IOException {
        Cancelled() {
            super("cancelled");
        }
    }

    /**
     * @param firstDay epoch day to start from; use yesterday to keep trips that run past midnight
     */
    GtfsImporter(GtfsSource source, int firstDay, int days, Progress progress) {
        zip = source;
        this.progress = progress;
        baseDay = firstDay;
        horizon = Math.min(days, 62);
    }

    static Timetable build(GtfsSource zipFile, File target, int firstDay, int days, long feedStamp, Progress progress)
            throws IOException {
        GtfsImporter importer = new GtfsImporter(zipFile, firstDay, days, progress);
        try {
            Timetable timetable = importer.importAll();
            timetable.feedModifiedAt = feedStamp;
            timetable.builtAt = System.currentTimeMillis();
            File temporary = new File(target.getPath() + ".new");
            boolean written = false;
            FileOutputStream output = new FileOutputStream(temporary);
            try {
                timetable.write(output);
                output.getFD().sync();
                written = true;
            } finally {
                output.close();
                if (!written) {
                    temporary.delete();
                }
            }
            if (!temporary.renameTo(target)) {
                throw new IOException("could not save the timetable");
            }
            return timetable;
        } finally {
            importer.zip.close();
        }
    }

    private CsvReader open(String name, boolean needed) throws IOException {
        InputStream input = zip.open(name);
        if (input == null) {
            if (needed) {
                throw new IOException("the timetable file has no " + name);
            }
            return null;
        }
        return new CsvReader(zip.size(name) > 4 << 20 ? new ReadAheadStream(input) : input);
    }

    private void reportProgress(CsvReader csv, String stage) throws IOException {
        if (progress == null) {
            return;
        }
        if (progress.isCancelled()) {
            throw new Cancelled();
        }
        progress.onProgress(stage, (int) Math.min(99, (doneBytes + csv.bytesRead) * 100 / Math.max(1, totalBytes)));
    }

    private void finish(CsvReader csv, String stage) throws IOException {
        reportProgress(csv, stage);
        doneBytes += csv.bytesRead;
        csv.close();
    }

    private int textId(String value) {
        if (value == null || value.length() == 0) {
            return -1;
        }
        Integer known = textIds.get(value);
        if (known != null) {
            return known;
        }
        byte[] bytes = value.getBytes(UTF8);
        while (textLength + bytes.length > textBytes.length) {
            textBytes = Arrays.copyOf(textBytes, textBytes.length * 2);
        }
        System.arraycopy(bytes, 0, textBytes, textLength, bytes.length);
        int id = textStart.size;
        textStart.add(textLength);
        textLength += bytes.length;
        textIds.put(value, id);
        return id;
    }

    /** The feed writes two apostrophes where Hebrew uses a quotation mark. */
    static String clean(String value) {
        value = value.trim();
        if (value.indexOf('\'') >= 0) {
            value = value.replace("''", "\"");
        }
        while (value.indexOf("  ") >= 0) {
            value = value.replace("  ", " ");
        }
        return value;
    }

    private Timetable importAll() throws IOException {
        for (String name : FILES) {
            totalBytes += Math.max(0, zip.size(name));
        }
        timetable.baseDay = baseDay;
        readAgencies();
        readRoutes();
        readCalendar();
        readTrips();
        readStops();
        readStopTimes();
        // Keep the current timetable rather than replace it with a mostly unreadable one.
        if (tripsUnusable * 4 > tripsKept) {
            throw new IOException("the timetable is laid out in a way this version can't read");
        }
        readShapes();
        readTranslations();
        timetable.textStart = Arrays.copyOf(textStart.items, textStart.size + 1);
        timetable.textStart[textStart.size] = textLength;
        timetable.textBytes = Arrays.copyOf(textBytes, textLength);
        timetable.buildIndexes();
        timetable.buildLinks();
        return timetable;
    }

    private void readAgencies() throws IOException {
        CsvReader csv = open("agency.txt", true);
        int id = csv.column("agency_id");
        int name = csv.column("agency_name");
        IntList ids = new IntList(64);
        IntList names = new IntList(64);
        agencyIds = new LongIntMap(64);
        while (csv.next()) {
            agencyIds.put(csv.hash(id), ids.size);
            ids.add(csv.integer(id, 0));
            names.add(textId(clean(csv.text(name))));
        }
        timetable.agencyId = ids.trim();
        timetable.agencyName = names.trim();
        finish(csv, "Reading lines");
    }

    private void readRoutes() throws IOException {
        CsvReader csv = open("routes.txt", true);
        int idColumn = csv.column("route_id");
        int agencyColumn = csv.column("agency_id");
        int shortNameColumn = csv.column("route_short_name");
        int longNameColumn = csv.column("route_long_name");
        int descriptionColumn = csv.column("route_desc");
        int typeColumn = csv.column("route_type");
        int colorColumn = csv.column("route_color");
        IntList numbers = new IntList(8192);
        IntList agencies = new IntList(8192);
        IntList shortNames = new IntList(8192);
        IntList longNames = new IntList(8192);
        IntList descriptions = new IntList(8192);
        IntList types = new IntList(8192);
        IntList colors = new IntList(8192);
        routeIds = new LongIntMap(9000);
        while (csv.next()) {
            routeIds.put(csv.hash(idColumn), numbers.size);
            numbers.add(csv.integer(idColumn, -1));
            agencies.add(Math.max(0, agencyIds.get(csv.hash(agencyColumn))));
            shortNames.add(textId(clean(csv.text(shortNameColumn))));
            longNames.add(textId(clean(csv.text(longNameColumn))));
            descriptions.add(textId(clean(csv.text(descriptionColumn))));
            types.add(csv.integer(typeColumn, 3));
            String colorText = csv.text(colorColumn).trim();
            int color = -1;
            if (colorText.length() == 6) {
                try {
                    color = Integer.parseInt(colorText, 16);
                } catch (NumberFormatException e) {
                    color = -1;
                }
            }
            colors.add(color);
        }
        timetable.routeNumber = numbers.trim();
        timetable.routeAgency = agencies.trim();
        timetable.routeShortName = shortNames.trim();
        timetable.routeLongName = longNames.trim();
        timetable.routeDescription = descriptions.trim();
        timetable.routeType = types.trim();
        timetable.routeColor = colors.trim();
        finish(csv, "Reading lines");
    }

    private int serviceId(long hash) {
        int id = serviceIds.get(hash);
        if (id < 0) {
            id = serviceCount++;
            if (id == serviceMask.length) {
                serviceMask = Arrays.copyOf(serviceMask, id * 2);
            }
            serviceIds.put(hash, id);
        }
        return id;
    }

    static int epochDay(int yyyymmdd) {
        int year = yyyymmdd / 10000;
        int month = yyyymmdd / 100 % 100;
        int day = yyyymmdd % 100;
        year -= month <= 2 ? 1 : 0;
        int era = Math.floorDiv(year, 400);
        int yearOfEra = year - era * 400;
        int dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1;
        int dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear;
        return era * 146097 + dayOfEra - 719468;
    }

    private static int dateColumn(CsvReader csv, int column) {
        String text = csv.text(column).replace("-", "").trim();
        try {
            return epochDay(Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE / 2;
        }
    }

    private void readCalendar() throws IOException {
        serviceIds = new LongIntMap(30000);
        CsvReader csv = open("calendar.txt", false);
        int lastDay = 0;
        if (csv != null) {
            String[] names = {"sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"};
            int[] weekdayColumns = new int[7];
            for (int i = 0; i < 7; i++) {
                weekdayColumns[i] = csv.column(names[i]);
            }
            int idColumn = csv.column("service_id");
            int startColumn = csv.column("start_date");
            int endColumn = csv.column("end_date");
            while (csv.next()) {
                int service = serviceId(csv.hash(idColumn));
                int from = Math.max(dateColumn(csv, startColumn), baseDay);
                int to = Math.min(dateColumn(csv, endColumn), baseDay + horizon - 1);
                for (int day = from; day <= to; day++) {
                    int weekday = Math.floorMod(day + 4, 7); // epoch day 0 was a Thursday
                    if (csv.integer(weekdayColumns[weekday], 0) == 1) {
                        serviceMask[service] |= 1L << (day - baseDay);
                        lastDay = Math.max(lastDay, day - baseDay + 1);
                    }
                }
            }
            finish(csv, "Reading days");
        }
        csv = open("calendar_dates.txt", false);
        if (csv != null) {
            int idColumn = csv.column("service_id");
            int dateColumn = csv.column("date");
            int exceptionColumn = csv.column("exception_type");
            while (csv.next()) {
                int offset = dateColumn(csv, dateColumn) - baseDay;
                if (offset < 0 || offset >= horizon) {
                    continue;
                }
                int service = serviceId(csv.hash(idColumn));
                if (csv.integer(exceptionColumn, 1) == 2) {
                    serviceMask[service] &= ~(1L << offset);
                } else {
                    serviceMask[service] |= 1L << offset;
                    lastDay = Math.max(lastDay, offset + 1);
                }
            }
            finish(csv, "Reading days");
        }
        if (lastDay == 0) {
            throw new IOException("the timetable has no trips for the coming days");
        }
        timetable.dayCount = lastDay;
    }

    private void readTrips() throws IOException {
        CsvReader csv = open("trips.txt", true);
        int idColumn = csv.column("trip_id");
        int routeColumn = csv.column("route_id");
        int serviceColumn = csv.column("service_id");
        int directionColumn = csv.column("direction_id");
        int shapeColumn = csv.column("shape_id");
        tripIds = new LongIntMap(250000);
        int count = 0;
        int capacity = 1 << 17;
        tripRoute = new int[capacity];
        tripDirection = new int[capacity];
        tripDays = new long[capacity];
        tripShapeHash = new long[capacity];
        while (csv.next()) {
            if ((++tripsRead & 8191) == 0) {
                reportProgress(csv, "Reading trips");
            }
            int service = serviceIds.get(csv.hash(serviceColumn));
            int route = routeIds.get(csv.hash(routeColumn));
            if (service < 0 || route < 0 || serviceMask[service] == 0) {
                continue;
            }
            if (count == capacity) {
                capacity *= 2;
                tripRoute = Arrays.copyOf(tripRoute, capacity);
                tripDirection = Arrays.copyOf(tripDirection, capacity);
                tripDays = Arrays.copyOf(tripDays, capacity);
                tripShapeHash = Arrays.copyOf(tripShapeHash, capacity);
            }
            tripRoute[count] = route;
            tripDirection[count] = csv.integer(directionColumn, 0);
            tripDays[count] = serviceMask[service];
            tripShapeHash[count] = csv.hash(shapeColumn);
            tripIds.put(csv.hash(idColumn), count++);
        }
        tripsKept = count;
        finish(csv, "Reading trips");
    }

    /** Extracts one labelled part from a description such as "רחוב: X 12 עיר: Y רציף: 3 קומה: ". */
    static String descriptionPart(String description, String label) {
        int start = description.indexOf(label);
        if (start < 0) {
            return "";
        }
        start += label.length();
        int end = description.length();
        for (String other : new String[] {"רחוב:", "עיר:", "רציף:", "קומה:"}) {
            int at = description.indexOf(other, start);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        return clean(description.substring(start, end));
    }

    private void readStops() throws IOException {
        CsvReader csv = open("stops.txt", true);
        int idColumn = csv.column("stop_id");
        int codeColumn = csv.column("stop_code");
        int nameColumn = csv.column("stop_name");
        int descriptionColumn = csv.column("stop_desc");
        int latColumn = csv.column("stop_lat");
        int lonColumn = csv.column("stop_lon");
        int parentColumn = csv.column("parent_station");
        int platformColumn = csv.column("platform_code");
        IntList lats = new IntList(36000);
        IntList lons = new IntList(36000);
        IntList codes = new IntList(36000);
        IntList names = new IntList(36000);
        IntList cities = new IntList(36000);
        IntList platforms = new IntList(36000);
        IntList streets = new IntList(36000);
        stopIds = new LongIntMap(36000);
        long[] parentHash = new long[36000];
        stopHash = new long[36000];
        while (csv.next()) {
            int n = lats.size;
            if (n == parentHash.length) {
                parentHash = Arrays.copyOf(parentHash, n * 2);
                stopHash = Arrays.copyOf(stopHash, n * 2);
            }
            parentHash[n] = csv.hash(parentColumn);
            stopHash[n] = csv.hash(idColumn);
            stopIds.put(stopHash[n], n);
            lats.add(csv.microDegrees(latColumn));
            lons.add(csv.microDegrees(lonColumn));
            codes.add(csv.integer(codeColumn, 0));
            names.add(textId(clean(csv.text(nameColumn))));
            String description = csv.text(descriptionColumn);
            String city = descriptionPart(description, "עיר:");
            if (city.length() == 0) {
                cities.add(-1);
            } else {
                Integer cityId = cityIds.get(city);
                if (cityId == null) {
                    cityId = cityNames.size;
                    cityIds.put(city, cityId);
                    cityNames.add(textId(city));
                }
                cities.add(cityId);
            }
            String platform = descriptionPart(description, "רציף:");
            if (platform.length() == 0) {
                platform = clean(csv.text(platformColumn));
            }
            platforms.add(textId(platform));
            streets.add(textId(descriptionPart(description, "רחוב:")));
        }
        int n = lats.size;
        timetable.stopLat = lats.trim();
        timetable.stopLon = lons.trim();
        timetable.stopCode = codes.trim();
        timetable.stopName = names.trim();
        timetable.stopCity = cities.trim();
        timetable.stopPlatform = platforms.trim();
        timetable.stopStreet = streets.trim();
        timetable.stopParent = new int[n];
        for (int i = 0; i < n; i++) {
            timetable.stopParent[i] = stopIds.get(parentHash[i]);
        }
        timetable.cityName = cityNames.trim();
        // Railway stations have no city, so use the city of the nearest stop that has one.
        for (int i = 0; i < n; i++) {
            if (timetable.stopCity[i] < 0) {
                double nearest = 4e6;
                for (int other = 0; other < n; other++) {
                    if (cities.items[other] < 0) {
                        continue;
                    }
                    double dy = (timetable.stopLat[other] - timetable.stopLat[i]) * 0.1112;
                    double dx = (timetable.stopLon[other] - timetable.stopLon[i]) * 0.0945;
                    double distance = dx * dx + dy * dy;
                    if (distance < nearest) {
                        nearest = distance;
                        timetable.stopCity[i] = cities.items[other];
                    }
                }
            }
        }
        finish(csv, "Reading stops");
    }

    private void readStopTimes() throws IOException {
        CsvReader csv = open("stop_times.txt", true);
        int tripColumn = csv.column("trip_id");
        int arrivalColumn = csv.column("arrival_time");
        int departureColumn = csv.column("departure_time");
        int stopColumn = csv.column("stop_id");
        int sequenceColumn = csv.column("stop_sequence");
        int pickupColumn = csv.column("pickup_type");
        int dropOffColumn = csv.column("drop_off_type");
        int distanceColumn = csv.column("shape_dist_traveled");
        long currentHash = 0;
        int trip = -1;
        while (csv.next()) {
            if ((++stopTimeRows & 65535) == 0) {
                reportProgress(csv, "Reading times");
            }
            long hash = csv.hash(tripColumn);
            if (hash != currentHash) {
                if (trip >= 0) {
                    addTrip(trip);
                }
                currentHash = hash;
                rowCount = 0;
                trip = tripIds.get(hash);
            }
            if (trip < 0) {
                continue;
            }
            int stop = stopIds.get(csv.hash(stopColumn));
            if (stop < 0) {
                continue;
            }
            if (rowCount == rowStop.length) {
                int capacity = rowCount * 2;
                rowStop = Arrays.copyOf(rowStop, capacity);
                rowArrival = Arrays.copyOf(rowArrival, capacity);
                rowDeparture = Arrays.copyOf(rowDeparture, capacity);
                rowDistance = Arrays.copyOf(rowDistance, capacity);
                rowSequence = Arrays.copyOf(rowSequence, capacity);
                rowFlags = Arrays.copyOf(rowFlags, capacity);
            }
            rowStop[rowCount] = stop;
            rowArrival[rowCount] = csv.timeOfDay(arrivalColumn);
            rowDeparture[rowCount] = csv.timeOfDay(departureColumn);
            rowSequence[rowCount] = csv.integer(sequenceColumn, rowCount);
            rowDistance[rowCount] = csv.integer(distanceColumn, -1);
            int flags = 0;
            if (csv.integer(pickupColumn, 0) != 1) {
                flags |= Timetable.PICKUP;
            }
            if (csv.integer(dropOffColumn, 0) != 1) {
                flags |= Timetable.DROPOFF;
            }
            rowFlags[rowCount++] = (byte) flags;
        }
        if (trip >= 0) {
            addTrip(trip);
        }
        finish(csv, "Reading times");
        tripIds = null;
        buildLines();
    }

    private void swapRows(int first, int second) {
        int value = rowStop[first];
        rowStop[first] = rowStop[second];
        rowStop[second] = value;
        value = rowArrival[first];
        rowArrival[first] = rowArrival[second];
        rowArrival[second] = value;
        value = rowDeparture[first];
        rowDeparture[first] = rowDeparture[second];
        rowDeparture[second] = value;
        value = rowDistance[first];
        rowDistance[first] = rowDistance[second];
        rowDistance[second] = value;
        value = rowSequence[first];
        rowSequence[first] = rowSequence[second];
        rowSequence[second] = value;
        byte flags = rowFlags[first];
        rowFlags[first] = rowFlags[second];
        rowFlags[second] = flags;
    }

    private static long mix(long hash, long value) {
        hash ^= value + 0x9E3779B97F4A7C15L;
        hash *= 0xbf58476d1ce4e5b9L;
        return hash ^ (hash >>> 29);
    }

    private void addTrip(int trip) {
        for (int i = 1; i < rowCount; i++) {
            for (int k = i; k > 0 && rowSequence[k] < rowSequence[k - 1]; k--) {
                swapRows(k, k - 1);
            }
        }
        // Interpolate missing times and make sure they never go backwards.
        int n = rowCount;
        if (n < 2) {
            tripsUnusable++;
            return;
        }
        for (int i = 0; i < n; i++) {
            if (rowArrival[i] < 0) {
                rowArrival[i] = rowDeparture[i];
            }
            if (rowDeparture[i] < 0) {
                rowDeparture[i] = rowArrival[i];
            }
        }
        if (rowDeparture[0] < 0 || rowArrival[n - 1] < 0) {
            tripsUnusable++;
            return;
        }
        for (int i = 1; i < n; i++) {
            if (rowArrival[i] < 0) {
                int timed = i;
                while (rowArrival[timed] < 0) {
                    timed++;
                }
                rowArrival[i] = rowDeparture[i] =
                        rowDeparture[i - 1] + (rowArrival[timed] - rowDeparture[i - 1]) / (timed - i + 1);
            }
        }
        for (int i = 1; i < n; i++) {
            rowArrival[i] = Math.max(rowArrival[i], rowDeparture[i - 1]);
            rowDeparture[i] = Math.max(rowDeparture[i], rowArrival[i]);
        }
        int start = rowDeparture[0];
        rowArrival[0] = start;
        if (rowDeparture[n - 1] - start > 65000) {
            tripsUnusable++;
            return;
        }

        long hash = mix(7, tripRoute[trip]);
        for (int i = 0; i < n; i++) {
            hash = mix(hash, rowStop[i] * 4L + rowFlags[i]);
        }
        int pattern = patternIds.get(hash);
        if (pattern < 0) {
            pattern = patternRoute.size;
            patternIds.put(hash, pattern);
            patternRoute.add(tripRoute[trip]);
            patternDirection.add(tripDirection[trip]);
            patternStart.add(patternStop.size);
            if (pattern == patternShapeHash.length) {
                patternShapeHash = Arrays.copyOf(patternShapeHash, pattern * 2);
            }
            patternShapeHash[pattern] = tripShapeHash[trip];
            for (int i = 0; i < n; i++) {
                patternStop.add(rowStop[i]);
                patternFlags.add(rowFlags[i]);
                patternDistance.add(rowDistance[i]);
            }
        }
        hash = mix(11, n);
        for (int i = 0; i < n; i++) {
            hash = mix(hash, (rowArrival[i] - start) * 100000L + (rowDeparture[i] - start));
        }
        int profile = profileIds.get(hash);
        if (profile < 0) {
            profile = profileStart.size;
            profileIds.put(hash, profile);
            profileStart.add(profileArrival.size);
            for (int i = 0; i < n; i++) {
                profileArrival.add(rowArrival[i] - start);
                profileDeparture.add(rowDeparture[i] - start);
            }
        }
        hash = mix(mix(mix(13, pattern), profile), start);
        int unique = uniqueTripIds.get(hash);
        if (unique >= 0) {
            uniqueDays[unique] |= tripDays[trip];
            return;
        }
        unique = uniquePattern.size;
        uniqueTripIds.put(hash, unique);
        uniquePattern.add(pattern);
        uniqueStart.add(start);
        uniqueProfile.add(profile);
        if (unique == uniqueDays.length) {
            uniqueDays = Arrays.copyOf(uniqueDays, unique * 2);
        }
        uniqueDays[unique] = tripDays[trip];
    }

    /**
     * Sorts each pattern's trips by time and splits off trips that overtake others, so that every
     * line is in order at every stop.
     */
    private void buildLines() throws IOException {
        int patternCount = patternRoute.size;
        int tripCount = uniquePattern.size;
        patternStart.add(patternStop.size);
        timetable.patternRoute = patternRoute.trim();
        timetable.patternDirection = patternDirection.trim();
        timetable.patternStart = patternStart.trim();
        timetable.patternStop = patternStop.trim();
        timetable.patternDistance = patternDistance.trim();
        timetable.patternFlags = new byte[patternFlags.size];
        for (int i = 0; i < patternFlags.size; i++) {
            timetable.patternFlags[i] = (byte) patternFlags.items[i];
        }
        timetable.profileStart = profileStart.trim();
        timetable.profileArrival = toChars(profileArrival);
        timetable.profileDeparture = toChars(profileDeparture);
        fixDistances();
        int[] patternTripsStart = new int[patternCount + 1];
        for (int i = 0; i < tripCount; i++) {
            patternTripsStart[uniquePattern.items[i] + 1]++;
        }
        for (int i = 0; i < patternCount; i++) {
            patternTripsStart[i + 1] += patternTripsStart[i];
        }
        long[] order = new long[tripCount];
        int[] nextSlot = Arrays.copyOf(patternTripsStart, patternCount);
        for (int i = 0; i < tripCount; i++) {
            order[nextSlot[uniquePattern.items[i]]++] = (long) uniqueStart.items[i] << 32 | i;
        }
        IntList linePattern = new IntList(patternCount * 2);
        IntList lineStart = new IntList(patternCount * 2);
        IntList starts = new IntList(tripCount);
        IntList profiles = new IntList(tripCount);
        long[] days = new long[tripCount];
        for (int pattern = 0; pattern < patternCount; pattern++) {
            int from = patternTripsStart[pattern];
            int to = patternTripsStart[pattern + 1];
            int length = timetable.patternLength(pattern);
            Arrays.sort(order, from, to);
            List<IntList> groups = new ArrayList<>();
            for (int k = from; k < to; k++) {
                int trip = (int) order[k];
                IntList target = null;
                for (IntList group : groups) {
                    if (follows(group.items[group.size - 1], trip, length)) {
                        target = group;
                        break;
                    }
                }
                if (target == null) {
                    target = new IntList(16);
                    groups.add(target);
                }
                target.add(trip);
            }
            tripsSplit += Math.max(0, groups.size() - 1);
            for (IntList group : groups) {
                linePattern.add(pattern);
                lineStart.add(starts.size);
                for (int k = 0; k < group.size; k++) {
                    int trip = group.items[k];
                    days[starts.size] = uniqueDays[trip];
                    starts.add(uniqueStart.items[trip]);
                    profiles.add(uniqueProfile.items[trip]);
                }
            }
        }
        lineStart.add(starts.size);
        timetable.linePattern = linePattern.trim();
        timetable.lineStart = lineStart.trim();
        timetable.tripStart = starts.trim();
        timetable.tripProfile = profiles.trim();
        timetable.tripDays = days;
        // Index the lines that serve each stop.
        int stopCount = timetable.stopCount();
        int[] callsStart = new int[stopCount + 1];
        for (int line = 0; line < timetable.linePattern.length; line++) {
            for (int callIndex = timetable.patternStart[timetable.linePattern[line]];
                    callIndex < timetable.patternStart[timetable.linePattern[line] + 1];
                    callIndex++) {
                callsStart[timetable.patternStop[callIndex] + 1]++;
            }
        }
        for (int i = 0; i < stopCount; i++) {
            callsStart[i + 1] += callsStart[i];
        }
        timetable.stopLinesStart = callsStart;
        timetable.stopLine = new int[callsStart[stopCount]];
        timetable.stopLinePosition = new char[callsStart[stopCount]];
        int[] fill = Arrays.copyOf(callsStart, stopCount);
        for (int line = 0; line < timetable.linePattern.length; line++) {
            int patternOffset = timetable.patternStart[timetable.linePattern[line]];
            int length = timetable.patternLength(timetable.linePattern[line]);
            for (int i = 0; i < length; i++) {
                int slot = fill[timetable.patternStop[patternOffset + i]]++;
                timetable.stopLine[slot] = line;
                timetable.stopLinePosition[slot] = (char) i;
            }
        }
    }

    private boolean follows(int earlier, int later, int n) {
        int earlierTimes = profileStart.items[uniqueProfile.items[earlier]];
        int laterTimes = profileStart.items[uniqueProfile.items[later]];
        int startGap = uniqueStart.items[later] - uniqueStart.items[earlier];
        if (earlierTimes == laterTimes) {
            return true;
        }
        for (int i = 0; i < n; i++) {
            if (profileArrival.items[laterTimes + i] + startGap < profileArrival.items[earlierTimes + i]
                    || profileDeparture.items[laterTimes + i] + startGap < profileDeparture.items[earlierTimes + i]) {
                return false;
            }
        }
        return true;
    }

    private static char[] toChars(IntList values) {
        char[] result = new char[values.size];
        for (int i = 0; i < values.size; i++) {
            result[i] = (char) values.items[i];
        }
        return result;
    }

    /** Distance along the road for each stop. Falls back to 1.3 times the straight line. */
    private void fixDistances() {
        for (int pattern = 0; pattern < timetable.patternRoute.length; pattern++) {
            int first = timetable.patternStart[pattern];
            int end = timetable.patternStart[pattern + 1];
            boolean usable = timetable.patternDistance[end - 1] > 0;
            for (int k = first + 1; k < end && usable; k++) {
                if (timetable.patternDistance[k] < timetable.patternDistance[k - 1]) {
                    usable = false;
                }
            }
            if (usable) {
                continue;
            }
            timetable.patternDistance[first] = 0;
            for (int k = first + 1; k < end; k++) {
                double dy =
                        (timetable.stopLat[timetable.patternStop[k]] - timetable.stopLat[timetable.patternStop[k - 1]])
                                / 1e6
                                * Timetable.METRES_PER_LAT;
                double dx =
                        (timetable.stopLon[timetable.patternStop[k]] - timetable.stopLon[timetable.patternStop[k - 1]])
                                / 1e6
                                * Timetable.METRES_PER_LON;
                timetable.patternDistance[k] =
                        timetable.patternDistance[k - 1] + (int) (Math.sqrt(dx * dx + dy * dy) * 1.3);
            }
        }
    }

    // Shapes are simplified to about 6 m and stored as zigzag varint deltas.

    private void readShapes() throws IOException {
        int patternCount = timetable.patternRoute.length;
        timetable.patternShape = new int[patternCount];
        Arrays.fill(timetable.patternShape, -1);
        CsvReader csv = open("shapes.txt", false);
        LongIntMap wanted = new LongIntMap(patternCount);
        IntList shapeOf = new IntList(patternCount);
        for (int pattern = 0; pattern < patternCount; pattern++) {
            if (patternShapeHash[pattern] != 0 && wanted.get(patternShapeHash[pattern]) < 0) {
                wanted.put(patternShapeHash[pattern], shapeOf.size);
                shapeOf.add(-1);
            }
        }
        IntList starts = new IntList(patternCount);
        byte[][] output = {new byte[1 << 20]};
        int[] length = {0};
        if (csv != null) {
            int idColumn = csv.column("shape_id");
            int latColumn = csv.column("shape_pt_lat");
            int lonColumn = csv.column("shape_pt_lon");
            int sequenceColumn = csv.column("shape_pt_sequence");
            IntList points = new IntList(4096);
            long currentHash = 0;
            int shapeSlot = -1;
            int rows = 0;
            int lastSeq = -1;
            boolean sorted = true;
            while (true) {
                boolean more = csv.next();
                if ((++rows & 65535) == 0) {
                    reportProgress(csv, "Reading roads");
                }
                long hash = more ? csv.hash(idColumn) : 0;
                if (hash != currentHash) {
                    if (shapeSlot >= 0 && sorted && points.size >= 4 && shapeOf.items[shapeSlot] < 0) {
                        shapeOf.items[shapeSlot] = starts.size;
                        starts.add(length[0]);
                        encodeShape(points, output, length);
                    }
                    currentHash = hash;
                    points.size = 0;
                    lastSeq = -1;
                    sorted = true;
                    shapeSlot = wanted.get(hash);
                }
                if (!more) {
                    break;
                }
                if (shapeSlot < 0) {
                    continue;
                }
                int sequence = csv.integer(sequenceColumn, 0);
                if (sequence <= lastSeq) {
                    sorted = false;
                }
                lastSeq = sequence;
                points.add(csv.microDegrees(latColumn));
                points.add(csv.microDegrees(lonColumn));
            }
            finish(csv, "Reading roads");
        }
        starts.add(length[0]);
        timetable.shapeStart = starts.trim();
        timetable.shapeData = Arrays.copyOf(output[0], length[0]);
        for (int pattern = 0; pattern < patternCount; pattern++) {
            int slot = wanted.get(patternShapeHash[pattern]);
            if (slot >= 0) {
                timetable.patternShape[pattern] = shapeOf.items[slot];
            }
        }
    }

    private static void encodeShape(IntList points, byte[][] output, int[] length) {
        int n = points.size / 2;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        IntList stack = new IntList(64);
        stack.add(0);
        stack.add(n - 1);
        while (stack.size > 0) {
            int last = stack.items[--stack.size];
            int first = stack.items[--stack.size];
            double firstX = points.items[first * 2 + 1] * 0.0945;
            double firstY = points.items[first * 2] * 0.1112;
            double lastX = points.items[last * 2 + 1] * 0.0945;
            double lastY = points.items[last * 2] * 0.1112;
            double dx = lastX - firstX;
            double dy = lastY - firstY;
            double lengthSquared = dx * dx + dy * dy;
            double worst = 36;
            int farthest = -1;
            for (int i = first + 1; i < last; i++) {
                double pointX = points.items[i * 2 + 1] * 0.0945 - firstX;
                double pointY = points.items[i * 2] * 0.1112 - firstY;
                double along =
                        lengthSquared == 0 ? 0 : Math.max(0, Math.min(1, (pointX * dx + pointY * dy) / lengthSquared));
                double offX = pointX - along * dx;
                double offY = pointY - along * dy;
                double distance = offX * offX + offY * offY;
                if (distance > worst) {
                    worst = distance;
                    farthest = i;
                }
            }
            if (farthest >= 0) {
                keep[farthest] = true;
                stack.add(first);
                stack.add(farthest);
                stack.add(farthest);
                stack.add(last);
            }
        }
        int lat = 0;
        int lon = 0;
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                writeVarint(points.items[i * 2] - lat, output, length);
                writeVarint(points.items[i * 2 + 1] - lon, output, length);
                lat = points.items[i * 2];
                lon = points.items[i * 2 + 1];
            }
        }
    }

    private static void writeVarint(int value, byte[][] output, int[] length) {
        int zigzag = value << 1 ^ value >> 31;
        if (length[0] + 5 > output[0].length) {
            output[0] = Arrays.copyOf(output[0], output[0].length * 2);
        }
        while ((zigzag & ~127) != 0) {
            output[0][length[0]++] = (byte) (zigzag & 127 | 128);
            zigzag >>>= 7;
        }
        output[0][length[0]++] = (byte) zigzag;
    }

    private void readTranslations() throws IOException {
        int stopCount = timetable.stopCount();
        timetable.stopNameEn = new int[stopCount];
        Arrays.fill(timetable.stopNameEn, -1);
        timetable.cityNameEn = new int[timetable.cityName.length];
        Arrays.fill(timetable.cityNameEn, -1);
        CsvReader csv = open("translations.txt", false);
        if (csv == null) {
            return;
        }
        HashMap<String, String> english = new HashMap<>();
        int legacyColumn = csv.column("trans_id");
        if (legacyColumn >= 0) {
            int languageColumn = csv.column("lang");
            int translationColumn = csv.column("translation");
            while (csv.next()) {
                if (csv.text(languageColumn).equalsIgnoreCase("EN")) {
                    english.put(
                            clean(csv.text(legacyColumn)).replace("\"\"", "\""), clean(csv.text(translationColumn)));
                }
            }
        } else {
            int tableColumn = csv.column("table_name");
            int fieldColumn = csv.column("field_name");
            int languageColumn = csv.column("language");
            int translationColumn = csv.column("translation");
            int recordColumn = csv.column("record_id");
            int valueColumn = csv.column("field_value");
            while (csv.next()) {
                if (!csv.text(languageColumn).equalsIgnoreCase("EN")
                        || !csv.text(tableColumn).equals("stops")) {
                    continue;
                }
                String field = csv.text(fieldColumn);
                if (field.equals("stop_name")) {
                    int stop = stopIds.get(csv.hash(recordColumn));
                    if (stop >= 0) {
                        timetable.stopNameEn[stop] = textId(clean(csv.text(translationColumn)));
                    } else if (!csv.isEmpty(valueColumn)) {
                        english.put(clean(csv.text(valueColumn)), clean(csv.text(translationColumn)));
                    }
                } else if (field.equals("stop_desc")) {
                    // Format: "Street: X City: Y platform: ..."
                    int stop = stopIds.get(csv.hash(recordColumn));
                    String description = csv.text(translationColumn);
                    int cityAt = description.toLowerCase(Locale.US).indexOf("city:");
                    if (stop >= 0
                            && cityAt >= 0
                            && timetable.stopCity[stop] >= 0
                            && timetable.cityNameEn[timetable.stopCity[stop]] < 0) {
                        int platformAt = description.toLowerCase(Locale.US).indexOf("platform:", cityAt);
                        String city = clean(
                                description.substring(cityAt + 5, platformAt < 0 ? description.length() : platformAt));
                        if (city.length() > 0) {
                            timetable.cityNameEn[timetable.stopCity[stop]] = textId(city);
                        }
                    }
                }
            }
        }
        finish(csv, "Reading names");
        for (int i = 0; i < stopCount; i++) {
            if (timetable.stopNameEn[i] < 0 && timetable.stopName[i] >= 0) {
                String name = english.get(textOf(timetable.stopName[i]));
                if (name != null) {
                    timetable.stopNameEn[i] = textId(name);
                }
            }
        }
        for (int i = 0; i < timetable.cityName.length; i++) {
            if (timetable.cityNameEn[i] < 0) {
                String name = english.get(textOf(timetable.cityName[i]));
                if (name != null) {
                    timetable.cityNameEn[i] = textId(name);
                }
            }
        }
    }

    private String textOf(int id) {
        int start = textStart.items[id];
        int end = id + 1 < textStart.size ? textStart.items[id + 1] : textLength;
        return new String(textBytes, start, end - start, UTF8);
    }
}
