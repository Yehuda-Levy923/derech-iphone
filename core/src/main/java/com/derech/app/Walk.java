package com.derech.app;

/** How far a stop is on foot. */
final class Walk {
    final int metres;
    // From the straight line, because the real way isn't known.
    final boolean isGuess;

    private Walk(int metres, boolean isGuess) {
        this.metres = metres;
        this.isGuess = isGuess;
    }

    /** From a point, as latitude and longitude, to a stop. Null if the point is. */
    static Walk to(Timetable timetable, double[] from, int stop) {
        if (from == null) {
            return null;
        }
        DoorWalks door = DoorWalks.around(from);
        int real = door == null ? DoorWalks.UNKNOWN : door.metresTo(timetable.stopCode[stop]);
        if (real != DoorWalks.UNKNOWN) {
            return new Walk(real, false);
        }
        double straight = Math.hypot(
                timetable.stopX[stop] - Timetable.toX(from[1]), timetable.stopY[stop] - Timetable.toY(from[0]));
        return new Walk((int) (straight * Planner.DETOUR), true);
    }

    /** From one stop to another. */
    static Walk between(Timetable timetable, int stop, int other) {
        Footpaths.Path path = Footpaths.get(timetable, stop, other);
        if (path != null && path.metres >= 0) {
            return new Walk(path.metres, false);
        }
        double straight = Math.hypot(
                timetable.stopX[stop] - timetable.stopX[other], timetable.stopY[stop] - timetable.stopY[other]);
        return new Walk((int) (straight * Planner.DETOUR), stop != other);
    }
}
