package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * Finds one time to leave the house that is good on several days. Someone who leaves then takes the best trip within
 * the next hour, and each day counts the time from leaving until arriving.
 *
 * <p>It works in short steps, so that a new search never has to wait for it to finish.
 */
final class BestAcrossDays {
    /** Someone who has to wait longer than this for the first bus should leave at another time. */
    private static final int LONGEST_WAIT = 3600;
    // As in BestDeparture, but each look is made on every day.
    private static final int LOOKS_PER_PART = 2;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    private static final int CHEAP_LOOK_SECONDS = 3600;
    private static final int MOST_LOOKING_MILLIS = 10000;

    /** A time to leave, and how it does on each day. */
    static final class Choice {
        /** Since midnight. */
        int second;
        /** From leaving until arriving, on the days that have a trip then. */
        long averageSeconds;

        final List<Day> days = new ArrayList<>();

        /** The days with no trip at this time. */
        int[] missedDays() {
            int[] missed = new int[days.size()];
            int count = 0;
            for (Day day : days) {
                if (day.trip == null) {
                    missed[count++] = day.day;
                }
            }
            return Arrays.copyOf(missed, count);
        }
    }

    static final class Day {
        int day;
        /** Null if there is none within an hour. */
        Trip trip;
        /** From the time of the choice until arriving. */
        long seconds;
        /** The best trip of that day in the whole range, or null if there is none. */
        Trip best;
    }

    /** A trip on one day, with what the comparison needs to know of it. */
    private static final class Option {
        Trip trip;
        int second;
        double score;
        int price;
    }

    /** What leaving at one time comes to over all the days. */
    private static final class Total {
        int second;
        int daysCovered;
        double score;
        int price;
        Option[] picks;
    }

    /** Where to look for the chosen kind of route: around a trip, or from a time on if there is none. */
    private static final class Look {
        final int index;
        final Trip trip;
        final int second;

        Look(int index, Trip trip, int second) {
            this.index = index;
            this.trip = trip;
            this.second = second;
        }
    }

    final TimeRange range;
    /** The best time, followed by the best ones in other parts of the range, soonest first. */
    final List<Choice> choices = new ArrayList<>();
    /** How long the fastest trips in the range usually take, in seconds. */
    long usualSeconds;

    private final int aim;
    private final List<DepartureSearch> searches = new ArrayList<>();
    private int daysSearched;
    // For each day, soonest first.
    private final List<List<Option>> options = new ArrayList<>();

    private final List<Look> looks = new ArrayList<>();
    private int mostLooks;
    private DepartureSearch looking;
    private boolean isFindingCheapHours;
    private long lookingSince;

    private List<Total> totals;
    private Contest contest;
    private Total best;
    private int part = -1;

    private DepartureSearch.Contest dayContest;
    private int daysCompared;

    /**
     * @param planner for the kind of route the user chose
     */
    BestAcrossDays(Timetable timetable, Planner planner, Planner.Options options, double[] ends, TimeRange range) {
        this.range = range;
        aim = options.aim;
        for (int day : range.days) {
            TimeRange onDay = range.onDay(day);
            searches.add(new DepartureSearch(
                    timetable, planner.forDay(day), options, ends, onDay.start(), onDay.end()));
        }
    }

    /**
     * Does the next part of the work. Answers whether there is more. If nothing leaves in the range on any of the
     * days, there are no choices.
     */
    boolean step() {
        if (daysSearched < searches.size()) {
            if (searches.get(daysSearched).findFastest()) {
                return true;
            }
            daysSearched++;
            return daysSearched < searches.size() || startComparing();
        }
        if (totals == null) {
            look();
            return true;
        }
        if (contest != null) {
            if (!contest.step()) {
                addWinner();
                nextPart();
            }
            return true;
        }
        return compareTripsOfDay();
    }

    /** The day it is searching, from 1. */
    int dayNumber() {
        return Math.min(daysSearched + 1, searches.size());
    }

    /** About how much of the work is done, from 0 to 1. */
    double progress() {
        double share = aim == Planner.FAST ? 0.9 : 0.4;
        if (daysSearched < searches.size()) {
            return share * (daysSearched + searches.get(daysSearched).progress()) / searches.size();
        }
        if (totals != null) {
            return 0.9;
        }
        double looked = mostLooks == 0 ? 0 : 1 - (double) looks.size() / mostLooks;
        // The cheapest is looked for twice.
        double half = aim == Planner.CHEAP ? (looked + (isFindingCheapHours ? 0 : 1)) / 2 : looked;
        return share + (0.9 - share) * half;
    }

    /** Which choice leaves at this time, or the best one if none does. */
    int indexOf(int second) {
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).second == second) {
                return i;
            }
        }
        return 0;
    }

    /** Answers false if there is nothing to compare. */
    private boolean startComparing() {
        List<Long> lengths = new ArrayList<>();
        for (DepartureSearch search : searches) {
            for (Trip trip : search.candidates) {
                lengths.add(trip.seconds());
            }
        }
        if (lengths.isEmpty()) {
            return false;
        }
        Collections.sort(lengths);
        usualSeconds = lengths.get(lengths.size() / 2);
        loadOptions();
        if (aim == Planner.FAST) {
            compare();
            return true;
        }
        lookingSince = System.currentTimeMillis();
        if (aim == Planner.CHEAP) {
            isFindingCheapHours = true;
            chooseHoursToLookAt();
        } else {
            chooseTimesToLookAt();
        }
        return true;
    }

    private void compare() {
        totals = totals();
        contest = new Contest(totals);
    }

    private void addWinner() {
        Total winner = contest.winner();
        if (best == null) {
            best = winner;
            choices.add(describe(winner));
            return;
        }
        boolean isAsCheap = aim != Planner.CHEAP || averagePrice(winner) <= averagePrice(best);
        Choice choice = describe(winner);
        if (isAsCheap && choice.averageSeconds <= 2 * choices.get(0).averageSeconds + 1800) {
            choices.add(choice);
        }
    }

    /** Goes on to the next part of the range in which anything leaves, if there is one. */
    private void nextPart() {
        contest = null;
        while (contest == null && ++part < TimeRange.MOST_PARTS) {
            List<Total> inPart = new ArrayList<>();
            for (Total total : totals) {
                if (range.partOf(total.second) == part) {
                    inPart.add(total);
                }
            }
            if (!inPart.isEmpty() && part != range.partOf(best.second)) {
                contest = new Contest(inPart);
            }
        }
    }

    private static int averagePrice(Total total) {
        return total.price / total.daysCovered;
    }

    private void loadOptions() {
        options.clear();
        for (int i = 0; i < range.days.length; i++) {
            DepartureSearch search = searches.get(i);
            List<Option> onDay = new ArrayList<>();
            for (Trip trip : search.candidates) {
                Option option = new Option();
                option.trip = trip;
                option.second = TimeRange.secondOn(range.days[i], trip.departure());
                option.score = search.lowestScore(trip);
                option.price = aim == Planner.CHEAP ? search.priceOf(trip) : 0;
                onDay.add(option);
            }
            Collections.sort(onDay, (a, b) -> Integer.compare(a.second, b.second));
            options.add(onDay);
        }
    }

    /** The other kinds take longer to find, so looks for them only around the most promising times. */
    private void look() {
        if (looking != null) {
            looking.look();
            looking = looking.isLooking() ? looking : null;
            return;
        }
        int most = isFindingCheapHours ? MOST_LOOKING_MILLIS / 2 : MOST_LOOKING_MILLIS;
        if (!looks.isEmpty() && System.currentTimeMillis() - lookingSince < most) {
            Look look = looks.remove(0);
            DepartureSearch search = searches.get(look.index);
            if (look.trip == null) {
                search.lookFrom(TimeRange.at(range.days[look.index], look.second));
            } else {
                search.lookAround(look.trip);
            }
            looking = search.isLooking() ? search : null;
            return;
        }
        looks.clear();
        loadOptions();
        if (isFindingCheapHours) {
            isFindingCheapHours = false;
            chooseTimesToLookAt();
        } else {
            compare();
        }
    }

    private void chooseTimesToLookAt() {
        int looksInAll = 0;
        int[] looksInPart = new int[TimeRange.MOST_PARTS];
        for (Total total : totals()) {
            int in = range.partOf(total.second);
            if (aim == Planner.CHEAP ? looksInAll >= LOOKS_FOR_CHEAPEST : looksInPart[in] >= LOOKS_PER_PART) {
                continue;
            }
            looksInAll++;
            looksInPart[in]++;
            for (int i = 0; i < total.picks.length; i++) {
                if (total.picks[i] != null) {
                    looks.add(new Look(i, aim == Planner.CHEAP ? null : total.picks[i].trip, total.second));
                }
            }
        }
        mostLooks = looks.size();
    }

    /** The fastest trips don't show when it's cheap, so searches all the hours of one day first. */
    private void chooseHoursToLookAt() {
        int index = 0;
        while (options.get(index).isEmpty()) {
            index++;
        }
        // Every other look first, in case there is no time for all of them.
        for (int start : new int[] {0, CHEAP_LOOK_SECONDS}) {
            for (int second = range.from + start; second < range.to; second += 2 * CHEAP_LOOK_SECONDS) {
                looks.add(new Look(index, null, second));
            }
        }
        mostLooks = looks.size();
    }

    /** Every time at which something leaves on one of the days, the most promising first. */
    private List<Total> totals() {
        TreeSet<Integer> seconds = new TreeSet<>();
        for (List<Option> onDay : options) {
            for (Option option : onDay) {
                seconds.add(option.second);
            }
        }
        List<Total> all = new ArrayList<>();
        for (int second : seconds) {
            Total total = new Total();
            total.second = second;
            total.picks = new Option[options.size()];
            addUp(total);
            all.add(total);
        }
        Collections.sort(all, BestAcrossDays::compare);
        return all;
    }

    /** A time that suits more of the days comes first, then the lower price if that matters, then the shorter time. */
    private static int compare(Total a, Total b) {
        if (a.daysCovered != b.daysCovered) {
            return b.daysCovered - a.daysCovered;
        }
        return a.price != b.price ? Integer.compare(a.price, b.price) : Double.compare(a.score, b.score);
    }

    /** Picks the best trip of each day for someone who leaves at this time. */
    private void addUp(Total total) {
        total.daysCovered = 0;
        total.score = 0;
        total.price = 0;
        for (int i = 0; i < total.picks.length; i++) {
            Option pick = null;
            for (Option option : options.get(i)) {
                if (option.second > total.second + LONGEST_WAIT) {
                    break;
                }
                if (option.second >= total.second
                        && (pick == null
                                || option.price < pick.price
                                || option.price == pick.price
                                        && option.second + option.score < pick.second + pick.score)) {
                    pick = option;
                }
            }
            total.picks[i] = pick;
            if (pick != null) {
                total.daysCovered++;
                total.score += pick.second - total.second + pick.score;
                total.price += pick.price;
            }
        }
    }

    /** Finds the best of some times. The risk is only worked out for those that could win, one trip at a time. */
    private final class Contest {
        private final List<Total> sorted;
        private final List<Total> likely = new ArrayList<>();
        private Total lowest;
        private boolean isAssessing;

        Contest(List<Total> totals) {
            sorted = new ArrayList<>(totals);
            // Some may have been compared before, which changes their score.
            Collections.sort(sorted, BestAcrossDays::compare);
        }

        /** Answers whether there is more to do. */
        boolean step() {
            while (likely.size() < sorted.size()) {
                Total total = sorted.get(likely.size());
                // Once its risks are being worked out it may fall behind, but the next ones could still win.
                if (!isAssessing && lowest != null && !isAboutAsGood(total, lowest) && compare(total, lowest) > 0) {
                    return false;
                }
                isAssessing = assessRisk(total);
                if (isAssessing) {
                    return true;
                }
                if (lowest == null || compare(total, lowest) < 0) {
                    lowest = total;
                }
                likely.add(total);
            }
            return false;
        }

        Total winner() {
            Total winner = lowest;
            for (Total total : likely) {
                if (isAboutAsGood(total, lowest) && total.second < winner.second) {
                    winner = total;
                }
            }
            return winner;
        }
    }

    private static boolean isAboutAsGood(Total total, Total lowest) {
        return total.daysCovered == lowest.daysCovered
                && total.price == lowest.price
                && total.score <= lowest.score + DepartureSearch.SAME * total.daysCovered;
    }

    /**
     * Works out the risk of one day's trip. Another trip can turn out better that day because of it. Answers false if
     * there was none left to work out.
     */
    private boolean assessRisk(Total total) {
        addUp(total);
        for (int i = 0; i < total.picks.length; i++) {
            Option pick = total.picks[i];
            if (pick != null && searches.get(i).assessRisks(pick.trip)) {
                pick.score = searches.get(i).lowestScore(pick.trip);
                return true;
            }
        }
        return false;
    }

    private Choice describe(Total total) {
        Choice choice = new Choice();
        choice.second = total.second;
        long seconds = 0;
        for (int i = 0; i < total.picks.length; i++) {
            Day day = new Day();
            day.day = range.days[i];
            if (total.picks[i] != null) {
                day.trip = total.picks[i].trip;
                day.seconds = day.trip.arrival() - TimeRange.at(day.day, total.second);
                seconds += day.seconds;
            }
            choice.days.add(day);
        }
        choice.averageSeconds = seconds / total.daysCovered;
        return choice;
    }

    /** Finds the best trip of each day, to say where another time is much better. Answers whether there is more. */
    private boolean compareTripsOfDay() {
        if (daysCompared == searches.size()) {
            return false;
        }
        DepartureSearch search = searches.get(daysCompared);
        if (dayContest == null && !search.candidates.isEmpty()) {
            dayContest = search.new Contest(search.candidates);
        }
        if (dayContest != null && dayContest.step()) {
            return true;
        }
        for (Choice choice : choices) {
            choice.days.get(daysCompared).best = dayContest == null ? null : dayContest.winner();
        }
        dayContest = null;
        daysCompared++;
        return true;
    }
}
