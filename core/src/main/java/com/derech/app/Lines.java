package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Groups timetable patterns into the lines passengers know, and provides departures and search. */
final class Lines {
    private static final Comparator<Departure> BY_TIME =
            (a, b) -> a.expected < b.expected ? -1 : a.expected > b.expected ? 1 : 0;
    private static final Comparator<Departure> BY_SCHED =
            (a, b) -> a.scheduled < b.scheduled ? -1 : a.scheduled > b.scheduled ? 1 : 0;

    final Timetable timetable;
    final List<Line> lines = new ArrayList<>();
    final int[] byPattern;
    private final int[] patternLinesStart;
    // Timetable lines of each pattern.
    private final int[] patternLines;
    private final int[] tripCount;

    // An inverted index: every word in a stop's names, sorted, with the stops it appears in.
    private String[] stopText;
    private String[] lineNumberText;
    private WordIndex wordIndex;
    private WordIndex soundIndex;

    // Sorted by code, with the stop in the low 20 bits.
    private long[] stopCodesSorted;

    static final class Line {
        int id;
        // One of its routes, for the name and operator.
        int route;
        final List<Integer> patterns = new ArrayList<>();
    }

    String endsLabel(Line line) {
        int pattern = line.patterns.get(0);
        return Names.origin(timetable, pattern) + " – " + Names.destination(timetable, pattern);
    }

    /** Stable across timetable updates. */
    String key(Line line) {
        return endsLabel(line.patterns.get(0).intValue());
    }

    static final class Departure {
        int line;
        int trip;
        int day;
        // Index of the stop in the pattern.
        int position;
        long scheduled;
        // Epoch seconds: the scheduled time, and the best known one.
        long expected;
        boolean live;
        boolean predicted;
        boolean gone;

        long key() {
            return LiveFeed.tripKey(trip, day);
        }
    }

    Lines(Timetable timetable) {
        this.timetable = timetable;
        int patternTotal = timetable.patternRoute.length;
        int lineTotal = timetable.lineCount();
        byPattern = new int[patternTotal];
        tripCount = new int[patternTotal];
        patternLinesStart = new int[patternTotal + 1];
        patternLines = new int[lineTotal];
        for (int line = 0; line < lineTotal; line++) {
            patternLinesStart[timetable.linePattern[line] + 1]++;
            tripCount[timetable.linePattern[line]] += timetable.lineStart[line + 1] - timetable.lineStart[line];
        }
        for (int pattern = 0; pattern < patternTotal; pattern++) {
            patternLinesStart[pattern + 1] += patternLinesStart[pattern];
        }
        int[] fill = Arrays.copyOf(patternLinesStart, patternTotal);
        for (int line = 0; line < lineTotal; line++) {
            patternLines[fill[timetable.linePattern[line]]++] = line;
        }
        // Routes belong to one line if they share a licence number, or an operator, number and pair of end
        // points. Some lines have a licence for each direction.
        LongIntMap byLicence = new LongIntMap(4096);
        LongIntMap pairs = new LongIntMap(8192);
        LongIntMap byEnds = new LongIntMap(8192);
        Map<String, Integer> unusualLicences = new HashMap<>();
        for (int pattern = 0; pattern < patternTotal; pattern++) {
            int route = timetable.patternRoute[pattern];
            int first = timetable.stopAt(pattern, 0);
            int last = timetable.stopAt(pattern, timetable.patternLength(pattern) - 1);
            boolean byCity = timetable.routeType[route] != 2 && timetable.stopCity[first] != timetable.stopCity[last];
            int startName = byCity ? cityNameId(timetable.stopCity[first]) : timetable.stopName[first];
            int endName = byCity ? cityNameId(timetable.stopCity[last]) : timetable.stopName[last];
            long pair = (long) (Math.min(startName, endName) + 1) << 32 | Math.max(startName, endName) + 1;
            int id = pairs.get(pair + 1);
            if (id < 0) {
                pairs.put(pair + 1, id = pattern);
            }
            long sameKey = ((long) timetable.agencyId[timetable.routeAgency[route]] << 48
                            | (long) (timetable.routeShortName[route] + 1) << 24
                            | id)
                    + 1;
            long licence = timetable.routeType[route] == 2
                    ? 0
                    : licenceNumber(
                            // Every train is a route of its own.
                            timetable.routeDescription[route], unusualLicences);
            int group = licence == 0 ? -1 : byLicence.get(licence);
            if (group < 0) {
                group = byEnds.get(sameKey);
            }
            if (group < 0) {
                Line created = new Line();
                created.id = group = lines.size();
                created.route = route;
                lines.add(created);
            }
            if (licence != 0) {
                byLicence.put(licence, group);
            }
            byEnds.put(sameKey, group);
            lines.get(group).patterns.add(pattern);
            byPattern[pattern] = group;
        }
        Comparator<Integer> busiest = (a, b) -> tripCount[b] - tripCount[a];
        for (Line line : lines) {
            if (line.patterns.size() > 1) {
                Collections.sort(line.patterns, busiest);
            }
            line.route = timetable.patternRoute[line.patterns.get(0)];
        }
    }

    private int cityNameId(int city) {
        return city < 0 ? -1 : timetable.cityName[city];
    }

    /** The licence is the part of "10001-1-0" before the first dash. Returns 0 if there is none. */
    private long licenceNumber(int text, Map<String, Integer> unusual) {
        if (text < 0) {
            return 0;
        }
        long value = 0;
        int start = timetable.textStart[text];
        int end = timetable.textStart[text + 1];
        int at = start;
        boolean numeric = timetable.textBytes[start] != '0';
        for (; at < end && timetable.textBytes[at] != '-'; at++) {
            int digit = timetable.textBytes[at] - '0';
            if (digit < 0 || digit > 9 || at - start > 15) {
                numeric = false;
            } else {
                value = value * 10 + digit;
            }
        }
        if (at == end || at == start) {
            return 0;
        }
        if (numeric) {
            return value;
        }
        String prefix = timetable.text(text).substring(0, timetable.text(text).indexOf('-'));
        Integer number = unusual.get(prefix);
        if (number == null) {
            number = unusual.size();
            unusual.put(prefix, number);
        }
        return 1L << 60 | number;
    }

    private String endsLabel(int pattern) {
        int route = timetable.patternRoute[pattern];
        int first = timetable.stopAt(pattern, 0);
        int last = timetable.stopAt(pattern, timetable.patternLength(pattern) - 1);
        boolean byCity = timetable.routeType[route] != 2 && timetable.stopCity[first] != timetable.stopCity[last];
        String start = byCity ? cityName(timetable.stopCity[first]) : timetable.text(timetable.stopName[first]);
        String end = byCity ? cityName(timetable.stopCity[last]) : timetable.text(timetable.stopName[last]);
        return timetable.agencyId[timetable.routeAgency[route]]
                + "/"
                + timetable.text(timetable.routeShortName[route])
                + "/"
                + (start.compareTo(end) < 0 ? start + "/" + end : end + "/" + start);
    }

    private String cityName(int city) {
        return city < 0 ? "" : timetable.text(timetable.cityName[city]);
    }

    int tripCount(int pattern) {
        return tripCount[pattern];
    }

    int[] timetableLinesOf(int pattern) {
        return Arrays.copyOfRange(patternLines, patternLinesStart[pattern], patternLinesStart[pattern + 1]);
    }

    Line lineByKey(String key) {
        for (Line line : lines) {
            if (key(line).equals(key)) {
                return line;
            }
        }
        return null;
    }

    /** Patterns grouped by direction, busiest first. */
    List<List<Integer>> directions(Line line) {
        List<List<Integer>> result = new ArrayList<>();
        for (int way = 0; way < 2; way++) {
            List<Integer> patterns = new ArrayList<>();
            for (int pattern : line.patterns) {
                if (isReturn(line, pattern) == (way == 1)) {
                    patterns.add(pattern);
                }
            }
            if (!patterns.isEmpty()) {
                result.add(patterns);
            }
        }
        return result;
    }

    /** True if the pattern runs opposite to the line's busiest one. */
    private boolean isReturn(Line line, int pattern) {
        int main = line.patterns.get(0);
        if (pattern == main) {
            return false;
        }
        int mainFirst = timetable.stopAt(main, 0);
        int mainLast = timetable.stopAt(main, timetable.patternLength(main) - 1);
        int first = timetable.stopAt(pattern, 0);
        int last = timetable.stopAt(pattern, timetable.patternLength(pattern) - 1);
        if (timetable.routeType[line.route] == 2) {
            return timetable.stopName[first] != timetable.stopName[mainFirst];
        }
        if (timetable.stopCity[mainFirst] != timetable.stopCity[mainLast]) {
            if (timetable.stopCity[first] == timetable.stopCity[mainLast]
                    || timetable.stopCity[last] == timetable.stopCity[mainFirst]) {
                return true;
            }
            if (timetable.stopCity[first] == timetable.stopCity[mainFirst]
                    || timetable.stopCity[last] == timetable.stopCity[mainLast]) {
                return false;
            }
        }
        return timetable.patternDirection[pattern] != timetable.patternDirection[main];
    }

    private void applyLiveTimes(Departure departure, LiveFeed feed, Map<Long, Long> arrivals, long now) {
        departure.expected = departure.scheduled;
        LiveFeed.Bus bus = feed == null ? null : feed.busOn(departure.trip, departure.day);
        if (bus != null) {
            departure.live = true;
            if (bus.passed >= departure.position) {
                departure.gone = true;
            } else {
                departure.expected = departure.scheduled + bus.delay;
            }
        }
        Long arrival = arrivals == null ? null : arrivals.get(departure.key());
        if (arrival != null && !departure.gone) {
            departure.expected = arrival;
            departure.live = true;
            departure.predicted = true;
        }
        if (!departure.live && departure.scheduled < now) {
            departure.gone = true;
        }
    }

    /**
     * All departures on one day, including those that have left. A stop of -1 means the first stop
     * of each pattern.
     */
    List<Departure> departuresOn(
            List<Integer> patterns, int stop, int day, LiveFeed live, Map<Long, Long> arrivals, long now) {
        List<Departure> departures = new ArrayList<>();
        long midnight = IsraelTime.midnight(day);
        for (int pattern : patterns) {
            int n = timetable.patternLength(pattern);
            for (int i = 0; i < (stop < 0 ? 1 : n - 1); i++) {
                if (stop >= 0 && timetable.stopAt(pattern, i) != stop) {
                    continue;
                }
                for (int line : timetableLinesOf(pattern)) {
                    for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                        if (!timetable.runsOn(trip, day)) {
                            continue;
                        }
                        Departure departure = new Departure();
                        departure.line = line;
                        departure.trip = trip;
                        departure.day = day;
                        departure.position = i;
                        departure.scheduled = midnight + timetable.departure(trip, i);
                        applyLiveTimes(departure, live, arrivals, now);
                        departures.add(departure);
                    }
                }
                break;
            }
        }
        Collections.sort(departures, BY_SCHED);
        return departures;
    }

    List<Departure> stopDeparturesOn(int stop, int day, LiveFeed live, Map<Long, Long> arrivals, long now) {
        List<Departure> departures = new ArrayList<>();
        long midnight = IsraelTime.midnight(day);
        for (int entry = timetable.stopLinesStart[stop]; entry < timetable.stopLinesStart[stop + 1]; entry++) {
            int line = timetable.stopLine[entry];
            int position = timetable.stopLinePosition[entry];
            int pattern = timetable.linePattern[line];
            if (position == timetable.patternLength(pattern) - 1
                    || (timetable.patternFlags[timetable.patternStart[pattern] + position] & Timetable.PICKUP) == 0) {
                continue;
            }
            for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                if (!timetable.runsOn(trip, day)) {
                    continue;
                }
                Departure departure = new Departure();
                departure.line = line;
                departure.trip = trip;
                departure.day = day;
                departure.position = position;
                departure.scheduled = midnight + timetable.departure(trip, position);
                applyLiveTimes(departure, live, arrivals, now);
                departures.add(departure);
            }
        }
        Collections.sort(departures, BY_SCHED);
        return departures;
    }

    /** Upcoming departures by expected time, up to a day ahead. */
    List<Departure> nextDepartures(int stop, LiveFeed live, Map<Long, Long> arrivals, long now, int max) {
        int today = IsraelTime.dayOf(now);
        List<Departure> departures = new ArrayList<>();
        for (int dayOffset = -1; dayOffset <= 1; dayOffset++) {
            for (Departure departure : stopDeparturesOn(stop, today + dayOffset, live, arrivals, now)) {
                if (!departure.gone && departure.expected >= now - 60 && departure.expected < now + 86400) {
                    departures.add(departure);
                }
            }
        }
        Collections.sort(departures, BY_TIME);
        return departures.size() > max ? new ArrayList<Departure>(departures.subList(0, max)) : departures;
    }

    List<Line> linesAt(int stop) {
        List<Line> lines = new ArrayList<>();
        boolean[] seen = new boolean[this.lines.size()];
        for (int entry = timetable.stopLinesStart[stop]; entry < timetable.stopLinesStart[stop + 1]; entry++) {
            int group = byPattern[timetable.linePattern[timetable.stopLine[entry]]];
            if (!seen[group]) {
                seen[group] = true;
                lines.add(this.lines.get(group));
            }
        }
        Collections.sort(
                lines,
                (a, b) -> compareNumbers(Names.lineName(timetable, a.route), Names.lineName(timetable, b.route)));
        return lines;
    }

    static int compareNumbers(String a, String b) {
        int numberA = leadingNumber(a);
        int numberB = leadingNumber(b);
        return numberA != numberB ? (numberA < numberB ? -1 : 1) : a.compareTo(b);
    }

    private static int leadingNumber(String text) {
        int value = 0;
        int at = 0;
        while (at < text.length() && Character.isDigit(text.charAt(at)) && at < 8) {
            value = value * 10 + text.charAt(at++) - '0';
        }
        return at == 0 ? Integer.MAX_VALUE : value;
    }

    private static final class WordIndex {
        final String[] words;
        final int[] wordStart;
        final int[] wordStops;

        WordIndex(WordSplitter splitter) {
            words = splitter.words.toArray(new String[0]);
            Arrays.sort(words);
            int[] rank = new int[words.length];
            for (int i = 0; i < words.length; i++) {
                rank[splitter.ids.get(words[i])] = i;
            }
            int pairCount = splitter.pairWord.size;
            wordStart = new int[words.length + 1];
            wordStops = new int[pairCount];
            for (int i = 0; i < pairCount; i++) {
                wordStart[rank[splitter.pairWord.items[i]] + 1]++;
            }
            for (int i = 0; i < words.length; i++) {
                wordStart[i + 1] += wordStart[i];
            }
            int[] fill = Arrays.copyOf(wordStart, words.length);
            for (int i = 0; i < pairCount; i++) {
                wordStops[fill[rank[splitter.pairWord.items[i]]]++] = splitter.pairStop.items[i];
            }
        }

        /**
         * Marks stops where a word starts with the prefix. A stop's count only reaches {@code step}
         * if all earlier words matched too.
         */
        void markMatches(String prefix, int step, int[] hits) {
            int lo = 0;
            int hi = words.length;
            while (lo < hi) {
                int middle = (lo + hi) >>> 1;
                if (words[middle].compareTo(prefix) >= 0) {
                    hi = middle;
                } else {
                    lo = middle + 1;
                }
            }
            for (; lo < words.length && words[lo].startsWith(prefix); lo++) {
                for (int entry = wordStart[lo]; entry < wordStart[lo + 1]; entry++) {
                    if (hits[wordStops[entry]] == step - 1) {
                        hits[wordStops[entry]] = step;
                    }
                }
            }
        }
    }

    /** Builds the search index. Called ahead of time in the background. */
    synchronized void prepareSearch() {
        if (stopText != null) {
            return;
        }
        int stopTotal = timetable.stopCount();
        String[] texts = new String[stopTotal];
        String[] numbers = new String[lines.size()];
        WordSplitter byWord = new WordSplitter(false);
        WordSplitter bySound = new WordSplitter(true);
        long[] codes = new long[stopTotal];
        int codeCount = 0;
        for (int i = 0; i < stopTotal; i++) {
            if (timetable.isServed(i)) {
                int city = timetable.stopCity[i];
                int hebrewName = timetable.stopName[i];
                int hebrewCity = city < 0 ? -1 : timetable.cityName[city];
                int englishName = timetable.stopNameEn[i];
                int englishCity = city < 0 ? -1 : timetable.cityNameEn[city];
                texts[i] = new StringBuilder(80)
                        .append(' ')
                        .append(join(byWord.plainText(hebrewName), byWord.plainText(hebrewCity)))
                        .append(' ')
                        .append(join(byWord.plainText(englishName), byWord.plainText(englishCity)))
                        .append(' ')
                        .append(timetable.stopCode[i])
                        .toString();
                byWord.add(hebrewName, i);
                byWord.add(hebrewCity, i);
                byWord.add(englishName, i);
                byWord.add(englishCity, i);
                bySound.add(englishName, i);
                bySound.add(englishCity, i);
                codes[codeCount++] = (long) timetable.stopCode[i] << 20 | i;
            }
        }
        stopCodesSorted = Arrays.copyOf(codes, codeCount);
        Arrays.sort(stopCodesSorted);
        for (Line line : lines) {
            numbers[line.id] = Names.normalize(timetable.text(timetable.routeShortName[line.route]));
        }
        wordIndex = new WordIndex(byWord);
        soundIndex = new WordIndex(bySound);
        lineNumberText = numbers;
        stopText = texts;
    }

    private static String join(String a, String b) {
        return a.length() == 0 ? b : b.length() == 0 ? a : a + " " + b;
    }

    /** Splits names into words. Each distinct name is split once, since many stops share one. */
    private final class WordSplitter {
        final boolean bySound;
        final HashMap<String, Integer> ids = new HashMap<>(1 << 15);
        final List<String> words = new ArrayList<>();
        final int[][] wordsOfText = new int[timetable.textStart.length][];
        final String[] plainText = new String[timetable.textStart.length];
        final IntList pairWord = new IntList(1 << 17);
        final IntList pairStop = new IntList(1 << 17);
        private final HashMap<String, Integer> soundIds = new HashMap<>();

        WordSplitter(boolean bySound) {
            this.bySound = bySound;
        }

        String plainText(int textId) {
            if (textId < 0) {
                return "";
            }
            if (plainText[textId] == null) {
                plainText[textId] = Names.normalize(timetable.text(textId));
            }
            return plainText[textId];
        }

        private int wordId(String word) {
            if (bySound) {
                Integer known = soundIds.get(word);
                if (known != null) {
                    return known;
                }
                String sound = Names.soundOf(word);
                Integer id = putWord(sound);
                soundIds.put(word, id);
                return id;
            }
            return putWord(word);
        }

        private int putWord(String word) {
            Integer id = ids.get(word);
            if (id == null) {
                ids.put(word, id = words.size());
                words.add(word);
            }
            return id;
        }

        void add(int textId, int stop) {
            if (textId < 0) {
                return;
            }
            int[] wordIds = wordsOfText[textId];
            if (wordIds == null) {
                IntList found = new IntList(8);
                String plain = plainText(textId);
                for (int i = 0, length = plain.length(); i < length; ) {
                    int space = plain.indexOf(' ', i);
                    if (space < 0) {
                        space = length;
                    }
                    if (space > i) {
                        found.add(wordId(plain.substring(i, space)));
                    }
                    i = space + 1;
                }
                wordIds = wordsOfText[textId] = found.trim();
            }
            for (int wordId : wordIds) {
                pairWord.add(wordId);
                pairStop.add(stop);
            }
        }
    }

    static final class SearchResult {
        final List<Line> lines = new ArrayList<>();
        final List<Integer> stops = new ArrayList<>();
    }

    /**
     * @param x map position to rank by distance from, or {@link Integer#MIN_VALUE}
     */
    SearchResult search(String query, int max, int x, int y) {
        SearchResult result = new SearchResult();
        // "stop 63501" is a search for a stop code.
        String plainQuery = Names.normalize(query)
                .replaceFirst("^(?:stop number|stop no|stop|תחנה מספר|מספר תחנה|תחנה) (?=\\d+$)", "");
        if (plainQuery.length() == 0) {
            return result;
        }
        prepareSearch();
        String[] queryWords = plainQuery.split(" ");
        // Lines, such as "361" or "361 jerusalem".
        List<long[]> rankedLines = new ArrayList<>();
        int lastKind = -1;
        String[] lastRest = null;
        for (Line line : lines) {
            String number = this.lineNumberText[line.id];
            int type = timetable.routeType[line.route];
            // Queries such as "train jerusalem", "light rail" and "cable car".
            if (type != 3) {
                int agency = timetable.agencyId[timetable.routeAgency[line.route]];
                int vehicleKind = type * 2 + (agency == 20 ? 1 : 0);
                if (vehicleKind != lastKind) {
                    lastRest = wordsAfterKind(type, agency, queryWords);
                    lastKind = vehicleKind;
                }
                String[] remaining = lastRest;
                if (remaining != null) {
                    int pattern = line.patterns.get(0);
                    StringBuilder content = new StringBuilder(" ").append(number);
                    for (int i = 0; i < timetable.patternLength(pattern); i++) {
                        if (type == 2 || i == 0 || i == timetable.patternLength(pattern) - 1) {
                            content.append(stopText[timetable.stopAt(pattern, i)])
                                    .append(' ');
                        }
                    }
                    String searchable = content.toString();
                    boolean matches = true;
                    for (String word : remaining) {
                        matches &= searchable.contains(" " + word);
                    }
                    if (matches) {
                        rankedLines.add(
                                new long[] {(type == 2 ? 500 : 0) - Math.min(400, tripCount(pattern)), line.id});
                        continue;
                    }
                }
            }
            if (number.length() == 0 || !number.startsWith(queryWords[0])) {
                continue;
            }
            boolean matches = true;
            if (queryWords.length > 1) {
                int pattern = line.patterns.get(0);
                String endsText = stopText[timetable.stopAt(pattern, 0)]
                        + " "
                        + stopText[timetable.stopAt(pattern, timetable.patternLength(pattern) - 1)]
                        + " "
                        + Names.normalize(Names.operatorName(timetable, line.route));
                for (int i = 1; i < queryWords.length && matches; i++) {
                    matches = endsText.contains(" " + queryWords[i]);
                }
            }
            if (!matches) {
                continue;
            }
            long distance = 0;
            if (x != Integer.MIN_VALUE) {
                distance = metresTo(line, x, y) / 1000;
            }
            // An exact number ranks first, unless it is much farther away than a partial match.
            rankedLines.add(new long[] {
                (number.equals(queryWords[0]) ? 0 : x == Integer.MIN_VALUE ? 1000 : 40)
                        + number.length() * 5L
                        + Math.min(900, distance),
                line.id
            });
        }
        sortByRank(rankedLines);
        for (int i = 0; i < rankedLines.size() && i < max; i++) {
            result.lines.add(lines.get((int) rankedLines.get(i)[1]));
        }
        // Stops, where every query word must start a word of the name, city or code.
        String[] querySounds = Names.soundOf(plainQuery).split(" ");
        int stopTotal = stopText.length;
        int[] hits = new int[stopTotal];
        int[] sounded = plainQuery.length() < 4 ? null : new int[stopTotal];
        for (int word = 0; word < queryWords.length; word++) {
            wordIndex.markMatches(queryWords[word], word + 1, hits);
            matchStopCodes(queryWords[word], word + 1, hits);
        }
        if (sounded != null) {
            for (int word = 0; word < querySounds.length; word++) {
                if (querySounds[word].length() == 0) {
                    sounded = null;
                    break;
                } else {
                    soundIndex.markMatches(querySounds[word], word + 1, sounded);
                }
            }
        }
        String whole = " " + plainQuery;
        long[] rankedStops = new long[64];
        int stopMatches = 0;
        for (int i = 0; i < stopTotal; i++) {
            long rank;
            if (hits[i] == queryWords.length) {
                rank = stopText[i].endsWith(whole) ? 0 : stopText[i].startsWith(whole) ? 1 : 2;
            } else if (sounded != null && sounded[i] == querySounds.length) {
                rank = 3;
            } else {
                continue;
            }
            long distance = x == Integer.MIN_VALUE
                    ? 0
                    : (long) Math.hypot(timetable.stopX[i] - x, timetable.stopY[i] - y) / 100;
            int busy = timetable.stopLinesStart[i + 1] - timetable.stopLinesStart[i];
            if (stopMatches == rankedStops.length) {
                rankedStops = Arrays.copyOf(rankedStops, stopMatches * 2);
            }
            rankedStops[stopMatches++] =
                    (rank * 1000000L + Math.min(99999, distance) * 10 - Math.min(400, busy * 4) + 400) << 20 | i;
        }
        Arrays.sort(rankedStops, 0, stopMatches);
        for (int i = 0; i < stopMatches && i < max; i++) {
            result.stops.add((int) (rankedStops[i] & 0xfffff));
        }
        return result;
    }

    private void matchStopCodes(String prefix, int step, int[] hits) {
        if (prefix.length() == 0 || prefix.length() > 9 || prefix.charAt(0) == '0' && prefix.length() > 1) {
            return;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (prefix.charAt(i) < '0' || prefix.charAt(i) > '9') {
                return;
            }
        }
        long value = Long.parseLong(prefix);
        for (long scale = 1; value * scale <= Integer.MAX_VALUE; scale *= 10) {
            long from = value * scale << 20;
            long end = (value + 1) * scale << 20;
            int lo = 0;
            int hi = stopCodesSorted.length;
            while (lo < hi) {
                int middle = (lo + hi) >>> 1;
                if (stopCodesSorted[middle] >= from) {
                    hi = middle;
                } else {
                    lo = middle + 1;
                }
            }
            for (; lo < stopCodesSorted.length && stopCodesSorted[lo] < end; lo++) {
                int stop = (int) (stopCodesSorted[lo] & 0xfffff);
                if (hits[stop] == step - 1) {
                    hits[stop] = step;
                }
            }
            if (value == 0) {
                break;
            }
        }
    }

    /** The query without words such as "train", or null if it doesn't name this kind of vehicle. */
    private static String[] wordsAfterKind(int type, int agency, String[] queryWords) {
        String[] names = type == 2
                ? new String[] {"train", "trains", "rail", "railway", "רכבת"}
                : type == 0
                        ? new String[] {"light rail", "tram", "lightrail", "רכבת קלה", "קלה"}
                        : type == 8
                                ? new String[] {"taxi", "sherut", "מונית", "שירות"}
                                : agency == 20
                                        ? new String[] {"carmelit", "כרמלית"}
                                        : type == 715
                                                ? new String[] {"on request", "on demand"}
                                                : new String[] {"cable car", "cable", "rakavlit", "רכבל", "רכבלית"};
        String query = " " + join(queryWords) + " ";
        for (String name : names) {
            if (query.contains(" " + Names.normalize(name) + " ")) {
                String remaining =
                        query.replace(" " + Names.normalize(name) + " ", " ").trim();
                return remaining.length() == 0 ? new String[0] : remaining.split(" ");
            }
        }
        return null;
    }

    private static String join(String[] parts) {
        StringBuilder joined = new StringBuilder();
        for (String word : parts) {
            joined.append(joined.length() == 0 ? "" : " ").append(word);
        }
        return joined.toString();
    }

    private long metresTo(Line line, int x, int y) {
        double nearest = 1e9;
        int pattern = line.patterns.get(0);
        for (int i = 0; i < timetable.patternLength(pattern); i++) {
            nearest = Math.min(
                    nearest,
                    Math.hypot(
                            timetable.stopX[timetable.stopAt(pattern, i)] - x,
                            timetable.stopY[timetable.stopAt(pattern, i)] - y));
        }
        return (long) nearest;
    }

    private static void sortByRank(List<long[]> ranked) {
        Collections.sort(ranked, (a, b) -> a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0);
    }

    /** The closest stops, as pairs of stop and metres. */
    int[] closestStops(double lat, double lon, int max) {
        IntList nearby = new IntList(64);
        int x = Timetable.toX(lon);
        int y = Timetable.toY(lat);
        for (int radius = 400; radius <= 6400 && nearby.size < max * 2; radius *= 2) {
            timetable.stopsWithin(x, y, radius, nearby);
        }
        List<long[]> ranked = new ArrayList<>();
        for (int k = 0; k < nearby.size; k += 2) {
            ranked.add(new long[] {nearby.items[k + 1], nearby.items[k]});
        }
        sortByRank(ranked);
        int[] pairs = new int[Math.min(max, ranked.size()) * 2];
        for (int i = 0; i < pairs.length / 2; i++) {
            pairs[i * 2] = (int) ranked.get(i)[1];
            pairs[i * 2 + 1] = (int) ranked.get(i)[0];
        }
        return pairs;
    }
}
