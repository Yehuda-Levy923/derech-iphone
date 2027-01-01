package com.derech.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.teavm.jso.JSExport;
import org.teavm.jso.typedarrays.Int8Array;

/** What the page can ask for. Every answer is JSON. */
public final class Engine {
    private static Timetable timetable;
    private static Lines lines;
    private static Search search;
    private static BestTimeSearch bestTimeSearch;
    // The one whose results are on the page. The next may still be working.
    private static BestTimeSearch shownBestTime;
    private static TimeChoice timeChoice;
    private static RangeChoice rangeChoice;
    private static DoorWalks.Round doorRound;

    public static void main(String[] args) {}

    /**
     * Takes in a file.
     *
     * @param about what it belongs to: the time of a snapshot, stop codes or a walk
     */
    @JSExport
    public static String use(String kind, String about, Int8Array data) {
        try {
            byte[] bytes = data.copyToJavaArray();
            switch (kind) {
                case "timetable":
                    useTimetable(bytes);
                    break;
                case "fares":
                    timetable.fares = PriceList.load(bytes).of(timetable);
                    break;
                case "delays":
                    Live.usualDelays = UsualDelays.load(bytes);
                    break;
                case "paths":
                    Footpaths.load(bytes);
                    Footpaths.apply(timetable);
                    break;
                case "positions":
                    Live.usePositions(timetable, about, bytes);
                    break;
                case "arrivals":
                    Live.useArrivals(new Args("{\"codes\":[" + about + "]}").numbers("codes"), bytes);
                    break;
                case "path":
                    Footpaths.add(timetable, about, bytes);
                    break;
                case "doors":
                    DoorWalks.load(bytes);
                    Footpaths.forgetDoors();
                    break;
                case "doorWalks":
                    doorRound.take(bytes);
                    break;
                default:
                    throw new IOException("unknown file " + kind);
            }
            return Json.object().put("ok", true).toString();
        } catch (IOException | RuntimeException e) {
            return failure(kind, e);
        }
    }

    private static void useTimetable(byte[] bytes) throws IOException {
        Timetable loaded = Timetable.read(ByteBuffer.wrap(bytes));
        lines = new Lines(loaded);
        timetable = loaded;
        search = null;
        bestTimeSearch = null;
        shownBestTime = null;
        TripViews.clear();
        RoadViews.clear();
        Live.reset();
    }

    /** What the app has learned, to keep for next time: usual delays, walking paths or walks around places. */
    @JSExport
    public static Int8Array keep(String kind) {
        try {
            return Int8Array.copyFromJavaArray(
                    kind.equals("delays")
                            ? Live.usualDelays.save()
                            : kind.equals("doors") ? DoorWalks.save() : Footpaths.save());
        } catch (IOException e) {
            return null;
        }
    }

    @JSExport
    public static String ask(String question, String json) {
        try {
            Json answer = answer(question, new Args(json));
            return answer == null ? "null" : answer.toString();
        } catch (IOException | RuntimeException e) {
            return failure(question, e);
        }
    }

    private static String failure(String what, Exception e) {
        return Json.object().put("error", what + ": " + e).toString();
    }

    private static Json numbers(List<Integer> values) {
        Json json = Json.array();
        for (int value : values) {
            json.add(value);
        }
        return json;
    }

    private static Json answer(String question, Args args) throws IOException {
        double[] here = args.point("here");
        String query = args.text("query");
        BrowseViews browse = new BrowseViews(timetable, lines);
        switch (question) {
            case "settings":
                Settings.read(args);
                return null;
            case "problem":
                Live.problem = args.text("text").length() == 0 ? null : args.text("text");
                return null;
            case "prepare":
                lines.prepareSearch();
                return null;
            case "walksChanged":
                Footpaths.apply(timetable);
                return null;
            case "measureWalks":
                doorRound = new DoorWalks.Round(timetable, Settings.maxWalk, args.points("places"));
                return null;
            case "nextWalks":
                return Json.object().put("points", points(doorRound.next()));
            case "tooManyWalks":
                return Json.object().put("again", doorRound.askForLess());
            case "about":
                return Json.object()
                        .put("today", IsraelTime.dayOf(Live.now()))
                        .put("firstDay", Names.formatDate(timetable.baseDay + 1, -9))
                        .put("trips", timetable.tripStart.length)
                        .put("lastDay", Names.formatDate(timetable.lastDay(), -9))
                        .put("daysLeft", timetable.lastDay() - IsraelTime.dayOf(Live.now()))
                        .put("live", Live.feed() != null)
                        .put("delays", Live.usualDelays.size);
            case "places":
                return browse.places(query, here, args.is("buses"));
            case "starred":
                return browse.starred(args.texts("ids"), here);
            case "lines":
                return browse.lines(query, here, args.texts("stars"));
            case "stops":
                return browse.stops(query, here, args.texts("stars"));
            case "stopOnMap":
                return browse.mapStop(args.number("stop", 0), here);
            case "stopByCode":
                return Json.object().put("stop", browse.stopByCode(args.number("code", 0)));
            case "stop":
                return browse.stop(
                        args.number("stop", 0),
                        args.number("day", 0),
                        args.numbers("lines"),
                        args.number("max", 40),
                        here);
            case "line":
                return browse.line(
                        args.text("key"),
                        args.number("pattern", -1),
                        args.number("way", 0),
                        args.number("stop", -1),
                        args.number("day", 0));
            case "run":
                return browse.run(
                        args.number("line", 0),
                        args.number("trip", 0),
                        args.number("day", 0),
                        args.number("position", 0));
            case "busLines":
                return browse.nextBusLines(
                        query, args.number("stop", -1), here, args.texts("kept"), args.texts("recent"));
            case "busStops":
                return browse.nextBusStops(query, here);
            case "lineStops":
                return browse.lineStops(args.text("key"), query, args.number("way", 0), here);
            case "nextTimes":
                return browse.nextTimes(
                        args.text("key"), args.number("stop", -1), args.number("way", -1), args.text("id"), here);
            case "area":
                return MapViews.area(timetable, args.point("box"), args.is("stops"), args.is("buses"));
            case "pattern":
                return MapViews.pattern(
                        timetable,
                        args.number("pattern", 0),
                        args.number("trip", -1),
                        args.number("day", 0),
                        Live.now());
            case "time":
                return time(args);
            case "range":
                return range(args);
            default:
                return answerAboutTrips(question, args, here);
        }
    }

    private static Json points(List<double[]> places) {
        if (places == null) {
            return null;
        }
        Json points = Json.array();
        for (double[] place : places) {
            points.add(Json.array().add(place[0]).add(place[1]));
        }
        return points;
    }

    private static Json answerAboutTrips(String question, Args args, double[] here) throws IOException {
        RoadViews road = new RoadViews(timetable, lines);
        TripViews.Open open = TripViews.byId(args.number("trip", 0));
        switch (question) {
            case "search":
                search = new Search(timetable, args, args.is("again") ? search : null);
                search.run(false);
                return searchState();
            case "searchAgain":
                search.run(args.is("walks"));
                return searchState();
            case "addCheapest":
                return Json.object().put("more", search.addCheapest());
            case "bestTime":
                return Json.object().put("more", search.findBestTime());
            case "bestDeparture":
                TimeRange wanted = RangeSearch.rangeOf(args);
                if (wanted.isSeveralDays()) {
                    wanted = wanted.inComingWeek(Live.now(), timetable.lastDay());
                }
                bestTimeSearch = wanted.isSeveralDays()
                        ? new AcrossDaysSearch(timetable, args, wanted)
                        : new RangeSearch(timetable, args, wanted);
                return null;
            case "moreDepartures":
                return Json.object()
                        .put("more", bestTimeSearch.step())
                        .put("percent", (int) (100 * bestTimeSearch.progress()))
                        .put("text", bestTimeSearch.progressText());
            case "rangeResults":
                shownBestTime = bestTimeSearch;
                return shownBestTime.view(args.number("shown", -1)).put("walks", walks(shownBestTime.unknownWalks()));
            case "otherTime":
                return shownBestTime.view(args.number("shown", -1));
            case "isRangeCurrent":
                return Json.object().put("current", bestTimeSearch.isUpToDate());
            case "compare":
                search.compare(args.number("aim", 0));
                return null;
            case "changeAim":
                search = new Search(timetable, args, search);
                search.useKnown();
                return searchState();
            case "findTremps":
                search.findTremps();
                return null;
            case "results":
                return search.view(args.is("finished"));
            case "runs":
                return road.runs(args.text("query"), args);
            case "wayOn":
                TripViews.Open on =
                        road.wayOn(args.number("index", 0), here, args.point("to"), args.text("name"));
                return on == null ? null : Json.object().put("trip", on.id);
            case "pickBus":
                return road.pickBus(args.number("index", 0));
            case "rideBus":
                Trip.Leg bus = Ride.current == null ? null : Ride.current.bus();
                return bus == null ? null : road.keepBus(bus, Ride.current.isMidway());
            case "lift":
                return road.lift(args);
            case "liftTremps":
                return road.liftTremps();
            case "lastWayHome":
                return road.lastWayHome(args.point("from"), args.point("home"), args.text("name"));
            case "openTrip":
                TripCodec.SavedTrip saved = TripCodec.decode(timetable, args.text("saved"));
                return saved == null
                        ? null
                        : Json.object().put("trip", TripViews.open(saved.trip, saved.ends, saved.name).id);
            case "resumeRide":
                return Json.object().put("ok", Ride.restore(timetable, args.text("saved")));
            default:
                return open == null ? answerAboutRide(question, args) : answerAboutTrip(question, args, open);
        }
    }

    private static Json searchState() {
        return Json.object()
                .put("codes", numbers(search.stopCodes()))
                .put("walks", walks(search.unknownWalks()));
    }

    static Json walks(List<Footpaths.Unknown> unknown) {
        Json walks = Json.array();
        for (Footpaths.Unknown walk : unknown) {
            walks.add(Json.object()
                    .put("about", walk.about)
                    .put("from", Json.array().add(walk.from[0]).add(walk.from[1]))
                    .put("to", Json.array().add(walk.to[0]).add(walk.to[1])));
        }
        return walks;
    }

    /** The wheels for choosing a range, starting with the page's last one or the next four hours. */
    private static Json range(Args args) {
        long now = Live.now();
        if (args.has("at")) {
            long at = Math.max(now, args.time("at"));
            int second = IsraelTime.secondOfDay(at);
            TimeRange wanted = RangeSearch.rangeOf(args);
            int[] days = args.has("days") ? wanted.days : new int[] {IsraelTime.dayOf(at)};
            wanted = args.has("end")
                    ? new TimeRange(days, wanted.from, wanted.to)
                    : new TimeRange(days, second, second + 4 * 3600);
            rangeChoice = new RangeChoice(now, timetable.lastDay(), wanted, args.number("weekdays", 0));
        } else if (args.has("isSeveralDays")) {
            rangeChoice.selectSeveralDays(args.is("isSeveralDays"));
        } else if (args.has("togglePicked")) {
            rangeChoice.togglePicked(args.number("togglePicked", 0));
        } else if (args.has("pickDay")) {
            rangeChoice.selectDay(args.number("pickDay", 0));
        } else if (args.has("pickFrom")) {
            rangeChoice.selectFrom(args.number("pickFrom", 0));
        } else {
            rangeChoice.to = args.number("pickTo", 0);
        }
        String[] dayNames = rangeChoice.dayNames();
        String dayName = dayNames[rangeChoice.day];
        Json week = Json.array();
        for (int i = 0; i < rangeChoice.week.length; i++) {
            int day = rangeChoice.week[i];
            week.add(Json.object()
                    .put("name", Names.shortDayName(IsraelTime.weekday(day)))
                    .put("date", IsraelTime.yearMonthDay(day)[2])
                    .put("isPicked", rangeChoice.isPicked[i]));
        }
        return Json.object()
                .put("isSeveralDays", rangeChoice.isSeveralDays)
                .put("week", week)
                .put("days", texts(dayNames))
                .put("day", rangeChoice.day)
                .put("starts", texts(rangeChoice.startNames()))
                .put("start", rangeChoice.from)
                .put("ends", texts(rangeChoice.endNames()))
                .put("end", rangeChoice.to)
                .put("range", RangeSearch.describe(rangeChoice.selected()))
                .put("anyTime", RangeSearch.describe(TimeRange.anyTime(rangeChoice.selectedDays())))
                .put("anyTimeName", "Any time "
                        + (rangeChoice.isSeveralDays
                                ? "on those days"
                                : rangeChoice.day < 2 ? dayName.toLowerCase() : dayName));
    }

    private static Json answerAboutTrip(String question, Args args, TripViews.Open open) {
        switch (question) {
            case "trip":
                List<Integer> codes = new ArrayList<>();
                TripViews.addCodes(timetable, open.trip, codes, true, Live.now());
                return TripViews.trip(timetable, lines, open, Live.now())
                        .put("codes", numbers(codes))
                        .put("walks", walks(Footpaths.unknownWalks(timetable, List.of(open.trip), open.ends, true, 8)))
                        .put("saved", TripCodec.encode(timetable, open.trip, open.name, open.ends));
            case "ifMissed":
                return Json.object()
                        .put(
                                "changed",
                                TripViews.loadAlternative(timetable, open, args.number("leg", 0), Live.now()));
            case "onward":
                return TripViews.onward(timetable, open, Live.now());
            case "share":
                return Json.object().put("text", TripViews.share(timetable, open));
            case "startRide":
                Ride.start(timetable, open, args.is("aboard"));
                return ride();
            default:
                return answerAboutRide(question, args);
        }
    }

    private static Json answerAboutRide(String question, Args args) {
        Ride ride = Ride.current;
        if (ride == null) {
            return null;
        }
        ride.locate(args);
        switch (question) {
            case "ride":
                break;
            case "rideNews":
                ride.refresh();
                break;
            case "ridePlaces":
                return Json.object().put("places", points(ride.placesToMeasure(args.is("isLost"))));
            case "boarded":
                ride.boarded();
                break;
            case "missed":
                ride.missed();
                ride.refresh();
                break;
            case "gotOff":
                ride.left();
                break;
            case "gotIn":
                ride.gotIn();
                break;
            case "gotOut":
                ride.gotOut();
                break;
            case "goWithoutCar":
                ride.goWithoutCar();
                break;
            case "takeBetterWay":
                ride.takeBetterWay();
                break;
            case "endRide":
                Ride.current = null;
                return null;
            default:
                throw new IllegalArgumentException("unknown question");
        }
        return ride();
    }

    private static Json ride() {
        Ride ride = Ride.current;
        ride.check();
        return ride.view().put("codes", numbers(ride.stopCodes()));
    }

    /** The time picker: opened at a time, or after one of its wheels moved. */
    private static Json time(Args args) {
        long now = Live.now();
        if (args.has("at")) {
            timeChoice = new TimeChoice(now, timetable.lastDay(), args.time("at"));
        } else if (args.has("day")) {
            timeChoice.selectDay(args.number("day", 0));
        } else if (args.has("hour")) {
            timeChoice.selectHour(args.number("hour", 0));
        } else if (args.has("minute")) {
            timeChoice.minute = args.number("minute", 0);
        }
        long at = timeChoice.selected();
        String when = IsraelTime.formatDayAndTime(at, now);
        int days = IsraelTime.dayOf(at) - IsraelTime.dayOf(now);
        return Json.object()
                .put("days", texts(timeChoice.dayNames()))
                .put("day", timeChoice.day)
                .put("hours", texts(timeChoice.hourNames()))
                .put("hour", timeChoice.hour)
                .put("minutes", texts(timeChoice.minuteNames()))
                .put("minute", timeChoice.minute)
                .put("at", at)
                .put("when", when.startsWith("To") ? "t" + when.substring(1) : when)
                .put("name", when)
                .put("in", days < 2 ? "in " + Names.formatMinutes(Math.max(60, at - now)) : "in " + days + " days")
                .put("warning", ServiceGaps.warningFor(timetable, at));
    }

    private static Json texts(String[] texts) {
        Json json = Json.array();
        for (String text : texts) {
            json.add(text);
        }
        return json;
    }
}
