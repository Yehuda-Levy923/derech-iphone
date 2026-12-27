package com.derech.app;

/** Describes places to hitchhike from. */
final class TrempViews {
    static String minutes(long seconds) {
        return seconds / 60 + " min";
    }

    private static String title(Tremp.Offer offer, long now) {
        if (offer.insteadOfLeg < 0) {
            return "Get to a junction by bus, and a tremp within " + minutes(offer.window()) + " beats the buses";
        }
        long from = Math.max(now, offer.from);
        return "Catch a tremp within " + minutes(Math.max(60, offer.until - from)) + " and you beat the bus";
    }

    private static String noRideText(Timetable timetable, Tremp.Offer offer, Trip trip) {
        if (offer.insteadOfLeg >= 0) {
            Trip.Leg leg = offer.insteadOfLeg < trip.legs.size() ? trip.legs.get(offer.insteadOfLeg) : null;
            return leg == null || leg.walk
                    ? "No ride? Your bus still comes."
                    : "No ride? The "
                            + Names.lineName(timetable, timetable.routeOf(leg.line))
                            + " still comes at "
                            + IsraelTime.formatTime(leg.from)
                            + ".";
        }
        long later = offer.fallbackArrival() - offer.busArrival;
        return "No ride by then? You'd arrive "
                + IsraelTime.formatTime(offer.fallbackArrival())
                + (later >= 60 ? ", " + Names.formatMinutes(later) + " later than by bus." : ", no later than by bus.");
    }

    private static String afterRideText(Timetable timetable, Tremp.Offer offer) {
        if (offer.onward == null) {
            long remaining = offer.bestArrival - offer.from - offer.driveSeconds;
            return remaining < 60 ? null : "Walk " + Names.formatMinutes(remaining);
        }
        StringBuilder text = new StringBuilder();
        for (Trip.Leg leg : offer.onward.legs) {
            if (leg.walk && (leg.metres < 15 || leg.seconds() < 20)) {
                continue;
            }
            text.append(text.length() == 0 ? "" : ", ")
                    .append(
                            leg.walk
                                    ? "walk " + Names.formatMinutes(Math.max(60, leg.seconds()))
                                    : Names.lineName(timetable, timetable.routeOf(leg.line))
                                            + " at "
                                            + IsraelTime.formatTime(leg.from));
        }
        return text.length() == 0 ? null : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static Json fact(String label, String text) {
        return Json.object().put("label", label).put("text", text);
    }

    static Json offer(
            Timetable timetable, Tremp.Offer offer, Trip trip, double[] ends, String name, long now) {
        String noRide = noRideText(timetable, offer, trip);
        String stop = Names.stopWithCode(timetable, offer.stop) + ", " + Names.cityName(timetable, offer.stop);
        String from = IsraelTime.formatTime(offer.from);
        String until = IsraelTime.formatTime(offer.until);
        double lat = timetable.stopLat[offer.stop] / 1e6;
        double lon = timetable.stopLon[offer.stop] / 1e6;
        String after = afterRideText(timetable, offer);
        Json facts = Json.array()
                .add(fact(
                        "Stand at",
                        stop
                                + (offer.insteadOfLeg < 0
                                        ? ", there at " + from + " by bus"
                                        : offer.walkSeconds >= 60
                                                ? ", "
                                                        + Names.formatMinutes(offer.walkSeconds)
                                                        + " walk from your bus's stop"
                                                : ", where your bus stops")))
                .add(fact("Try from", from + " to " + until + ". After that, take the bus"))
                .add(fact(
                        "Ask for",
                        Names.stopWithCode(timetable, offer.dropStop)
                                + ", "
                                + Names.cityName(timetable, offer.dropStop)
                                + ", about "
                                + Names.formatMinutes(offer.driveSeconds)
                                + " by car. It's on the way of the "
                                + Names.lineName(timetable, timetable.routeOf(offer.line))));
        if (after != null) {
            facts.add(fact("Then", after));
        }
        facts.add(fact(
                        "At best",
                        "You're there at "
                                + IsraelTime.formatTime(offer.bestArrival)
                                + ", if a car stops at once. By bus it's "
                                + IsraelTime.formatTime(offer.busArrival)))
                .add(fact("If none stops", noRide.replaceFirst("^No ride[^?]*\\? ", "")));
        Json json = Json.object()
                .put("title", title(offer, now))
                .put("stopName", Names.stopName(timetable, offer.stop))
                .put(
                        "text",
                        "At "
                                + Names.stopWithCode(timetable, offer.stop)
                                + ", "
                                + from
                                + " to "
                                + until
                                + ". Up to "
                                + Names.formatMinutes(offer.busArrival - offer.bestArrival)
                                + " sooner. "
                                + noRide)
                .put("facts", facts)
                .put(
                        "share",
                        "I'm waiting for a ride at "
                                + stop
                                + ", from "
                                + from
                                + ", on the way to "
                                + name
                                + ". https://www.google.com/maps/search/?api=1&query="
                                + lat
                                + ","
                                + lon);
        if (offer.wayToPickup != null) {
            json.put(
                    "way",
                    TripViews.open(
                                    offer.wayToPickup,
                                    new double[] {ends[0], ends[1], lat, lon},
                                    Names.stopWithCode(timetable, offer.stop))
                            .id);
        }
        return json;
    }
}
