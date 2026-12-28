package com.derech.app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Display names for stops, lines, operators and times, in English or Hebrew. */
final class Names {
    static volatile boolean hebrew;

    private static final Map<Integer, String> ENGLISH_NAMES = new HashMap<>();
    private static final Map<Integer, Integer> COLORS = new HashMap<>();

    static final String CODE_PREFIX = "\u00A0(";

    private static void addOperator(int id, String name, int color) {
        ENGLISH_NAMES.put(id, name);
        COLORS.put(id, 0xFF000000 | color);
    }

    static {
        addOperator(2, "Israel Railways", 0x1C3F94);
        addOperator(3, "Egged", 0x0A7A3C);
        addOperator(4, "Electra Afikim", 0x00707A);
        addOperator(5, "Dan", 0x1F5FBF);
        addOperator(6, "S.A.M.", 0x4A5055);
        addOperator(7, "Nesiot VeTayarut", 0x7A5C00);
        addOperator(8, "GB Tours", 0x4A5055);
        addOperator(10, "Eilot Regional Council", 0x4A5055);
        addOperator(14, "Nateev Express", 0x5A3FA0);
        addOperator(15, "Metropoline", 0xB85500);
        addOperator(16, "Superbus", 0x8A1C5C);
        addOperator(18, "Kavim", 0x0F6E93);
        addOperator(20, "Carmelit", 0xA31D2D);
        addOperator(21, "Kfir", 0xA31D2D);
        addOperator(22, "Tevel", 0xA31D2D);
        addOperator(23, "Galim", 0x16708A);
        addOperator(24, "Golan Regional Council", 0x4A5055);
        addOperator(25, "Electra Afikim", 0x00707A);
        addOperator(31, "Dan BaDarom", 0x2A66A8);
        addOperator(32, "Dan Be'er Sheva", 0x2A66A8);
        addOperator(33, "Cable Express", 0xA31D2D);
        addOperator(34, "Tnufa", 0xA8481F);
        addOperator(35, "Beit Shemesh Express", 0x6B7A00);
        addOperator(37, "Extra", 0x7B2D8E);
        addOperator(38, "Extra Jerusalem", 0x7B2D8E);
        addOperator(39, "Dan Netivim", 0x1F5FBF);
        addOperator(40, "United Tours", 0x4A5055);
        addOperator(91, "Metro Kav taxis", 0x4A5055);
        addOperator(97, "Odelia taxis", 0x4A5055);
        addOperator(135, "Derech Egged", 0x0A7A3C);
    }

    static String operatorName(Timetable timetable, int route) {
        int agency = timetable.routeAgency[route];
        String english = ENGLISH_NAMES.get(timetable.agencyId[agency]);
        return hebrew || english == null ? timetable.text(timetable.agencyName[agency]) : english;
    }

    static int operatorColor(Timetable timetable, int route) {
        int type = timetable.routeType[route];
        if (type == 0) {
            return 0xFFA31D2D;
        }
        Integer color = COLORS.get(timetable.agencyId[timetable.routeAgency[route]]);
        return color == null ? 0xFF4A5055 : color;
    }

    /** The number on the front of the bus, or the kind of vehicle if it has none. */
    static String lineName(Timetable timetable, int route) {
        String shortName = timetable.text(timetable.routeShortName[route]);
        if (shortName.length() > 0) {
            return shortName;
        }
        return vehicleKind(timetable, route);
    }

    /** The operator, with the kind of vehicle if it isn't a bus. */
    static String lineDescription(Timetable timetable, int route) {
        String operator = operatorName(timetable, route);
        String kind = timetable.routeType[route] == 3 ? "" : vehicleKind(timetable, route);
        return kind.length() == 0 || kind.equals("Train") || kind.equals(operator) ? operator : kind + ", " + operator;
    }

    static String vehicleKind(Timetable timetable, int route) {
        switch (timetable.routeType[route]) {
            case 0:
                return "Light rail";
            case 2:
                return "Train";
            case 5:
            case 6:
                return timetable.agencyId[timetable.routeAgency[route]] == 20 ? "Carmelit" : "Cable car";
            case 7:
                return "Carmelit";
            case 8:
                return "Shared taxi";
            case 715:
                return "On request";
            default:
                return "Bus";
        }
    }

    /**
     * For example "Shilo Junction (60499)". A non-breaking space keeps the code on the same
     * line.
     */
    static String stopWithCode(Timetable timetable, int stop) {
        return stopWithCode(stopName(timetable, stop), timetable.stopCode[stop]);
    }

    static String stopWithCode(String name, int code) {
        String mark = "";
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) >= 0x590 && name.charAt(i) < 0x700) {
                mark = "\u200E";
                break;
                // Keeps the brackets the right way round after a Hebrew name.
            }
        }
        return name + mark + CODE_PREFIX + code + ")" + mark;
    }

    static String stopName(Timetable timetable, int stop) {
        int english = timetable.stopNameEn[stop];
        return spaceSlashes(timetable.text(hebrew || english < 0 ? timetable.stopName[stop] : english));
    }

    private static String spaceSlashes(String name) {
        return name.replace("/", " / ").replace("  ", " ").trim();
    }

    static String cityName(Timetable timetable, int stop) {
        int city = timetable.stopCity[stop];
        if (city < 0) {
            return "";
        }
        return timetable.text(
                hebrew || timetable.cityNameEn[city] < 0 ? timetable.cityName[city] : timetable.cityNameEn[city]);
    }

    /** The city a route goes to, or the last stop's name if it stays within one city. */
    static String destination(Timetable timetable, int pattern) {
        return endName(
                timetable,
                timetable.stopAt(pattern, timetable.patternLength(pattern) - 1),
                timetable.stopAt(pattern, 0));
    }

    static String origin(Timetable timetable, int pattern) {
        return endName(
                timetable,
                timetable.stopAt(pattern, 0),
                timetable.stopAt(pattern, timetable.patternLength(pattern) - 1));
    }

    private static String endName(Timetable timetable, int stop, int other) {
        String city = cityName(timetable, stop);
        if (city.length() == 0 || timetable.stopCity[stop] == timetable.stopCity[other]) {
            return stopName(timetable, stop);
        }
        return city;
    }

    /**
     * Normalizes text for search: lower case, no punctuation, and Hebrew final letters replaced.
     */
    static String normalize(String value) {
        StringBuilder result = new StringBuilder(value.length());
        boolean gap = false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character == '"'
                    || character == '\''
                    || character == '\u05F3'
                    || character == '\u05F4'
                    || character == '\u2019'
                    || character == '`') {
                continue;
            }
            if (character >= '\u0591' && character <= '\u05C7') {
                continue;
            }
            if (!Character.isLetterOrDigit(character)) {
                gap = result.length() > 0;
                continue;
            }
            if (gap) {
                result.append(' ');
                gap = false;
            }
            switch (character) {
                case 'ך':
                    character = 'כ';
                    break;
                case 'ם':
                    character = 'מ';
                    break;
                case 'ן':
                    character = 'נ';
                    break;
                case 'ף':
                    character = 'פ';
                    break;
                case 'ץ':
                    character = 'צ';
                    break;
                default:
                    character = Character.toLowerCase(character);
            }
            result.append(character);
        }
        return result.toString();
    }

    /** A rough phonetic key, so that "Rehovoth" finds "Rehovot". */
    static String soundOf(String plain) {
        String simplified = plain.replace("ts", "z")
                .replace("tz", "z")
                .replace("ch", "h")
                .replace("kh", "h")
                .replace("ck", "k")
                .replace("ph", "f")
                .replace('q', 'k')
                .replace('c', 'k')
                .replace('w', 'v')
                .replace("sh", "S")
                .replace("th", "t");
        StringBuilder result = new StringBuilder();
        char last = 0;
        boolean start = true;
        for (int i = 0; i < simplified.length(); i++) {
            char character = simplified.charAt(i);
            if (character == ' ') {
                result.append(character);
                start = true;
                last = 0;
                continue;
            }
            boolean vowel = "aeiouy".indexOf(character) >= 0;
            if (vowel && !start) {
                last = 0;
                continue;
            }
            if (vowel) {
                character = 'a';
            }
            if (character == 'h' && !start && i + 1 >= simplified.length()) {
                continue;
            }
            if (character != last) {
                result.append(character);
            }
            last = character;
            start = false;
        }
        return result.toString();
    }

    static String shortDayName(int weekday) {
        return weekday == 6 ? "Sat" : dayName(weekday).substring(0, 3);
    }

    static String dayName(int weekday) {
        return new String[] {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Shabbat"}[weekday];
    }

    static String formatDate(int day, int today) {
        if (day == today) {
            return "Today";
        }
        if (day == today + 1) {
            return "Tomorrow";
        }
        int[] ymd = IsraelTime.yearMonthDay(day);
        return shortDayName(IsraelTime.weekday(day))
                + " "
                + ymd[2]
                + " "
                + new String[] {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"}
                        [ymd[1] - 1];
    }

    /** For example "Sun to Thu", "Mon, Wed" or "every day". */
    static String formatWeekdays(int[] days) {
        boolean[] isIn = new boolean[8];
        int count = 0;
        for (int day : days) {
            int weekday = IsraelTime.weekday(day);
            count += isIn[weekday] ? 0 : 1;
            isIn[weekday] = true;
        }
        if (count == 7) {
            return "every day";
        }
        StringBuilder text = new StringBuilder();
        for (int first = 0; first < 7; first++) {
            if (!isIn[first]) {
                continue;
            }
            int last = first;
            while (isIn[last + 1]) {
                last++;
            }
            // Two in a row read better apart.
            String name = shortDayName(first) + (last > first + 1 ? " to " + shortDayName(last) : "");
            text.append(text.length() == 0 ? "" : ", ").append(name);
            if (last > first + 1) {
                first = last;
            }
        }
        return text.toString();
    }

    static String formatMinutes(long secs) {
        long minutes = Math.round(secs / 60.0);
        if (minutes < 60) {
            return minutes + " min";
        }
        return minutes / 60 + " h" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " min");
    }

    static String describeDelay(long secs) {
        long minutes = Math.round(secs / 60.0);
        return minutes == 0 ? "on time" : minutes > 0 ? minutes + " min late" : -minutes + " min early";
    }

    static String formatDistance(int metres) {
        return metres < 1000
                ? Math.max(10, Math.round(metres / 10f) * 10) + " m"
                : String.format(Locale.US, "%.1f km", metres / 1000.0);
    }
}
