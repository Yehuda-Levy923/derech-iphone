package com.derech.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipFile;

/** Downloads the timetable zip from the first address that works. */
public final class Download {
    private static final String[] ADDRESSES = {
        "https://gtfs.mot.gov.il/gtfsfiles/israel-public-transportation.zip",
        "https://files.mobilitydatabase.org/mdb-2519/latest.zip"
    };
    private static final int TRIES = 2;
    private static final int TIMEOUT = 60_000;
    // The whole of Israel is over 100 MB, so anything much smaller is an error page or cut short.
    private static final long SMALLEST = 50L << 20;

    /** @param args where to save it */
    public static void main(String[] args) throws IOException {
        // The Ministry's server leaves out its intermediate certificate. This lets Java fetch it from the
        // address in the certificate, as browsers do. The chain still has to be trusted.
        System.setProperty("com.sun.security.enableAIAcaIssuers", "true");
        File file = new File(args[0]);
        for (String address : ADDRESSES) {
            for (int attempt = 1; attempt <= TRIES; attempt++) {
                try {
                    download(address, file);
                    System.out.println(address + ": " + (file.length() >> 20) + " MB");
                    return;
                } catch (IOException e) {
                    System.out.println(address + ": " + e);
                }
            }
        }
        throw new IOException("no timetable could be downloaded");
    }

    private static void download(String address, File file) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(TIMEOUT);
        connection.setReadTimeout(TIMEOUT);
        connection.setRequestProperty("User-Agent", "Derech (personal public transport app)");
        if (connection.getResponseCode() != 200) {
            throw new IOException("the server answered " + connection.getResponseCode());
        }
        long modified = connection.getLastModified();
        try (InputStream input = connection.getInputStream()) {
            Files.copy(input, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        if (file.length() < SMALLEST) {
            throw new IOException("only " + file.length() + " bytes came");
        }
        try (ZipFile zip = new ZipFile(file)) {
            if (zip.getEntry("stop_times.txt") == null) {
                throw new IOException("it isn't a timetable");
            }
        }
        if (modified > 0) {
            file.setLastModified(modified);
        }
    }
}
