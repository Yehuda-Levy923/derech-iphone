# Derech for iPhone

A free bus app for Israel with no ads: buses, trains and light rail, with live times and prices. It's the iPhone version of [Derech for Android](https://github.com/Yehuda-Levy923/derech).

**[Open Derech](https://yehuda-levy923.github.io/derech-iphone/)**

## Install

You need an iPhone with iOS 16.4 or newer. There's no App Store and no account.

1. Open the link above in Safari.
2. Tap Share, the square with an arrow. On some iPhones it's under ⋯
3. Tap Add to Home Screen, then Add.
4. Open Derech from its new icon. The first time it gets the timetable (12 MB).

It updates itself, and gets each night's new timetable when you open it.

## התקנה

<div dir="rtl">

צריך אייפון עם iOS 16.4 ומעלה. בלי App Store ובלי חשבון.

1. פותחים את הקישור למעלה ב-Safari.
2. לוחצים על ״שיתוף״, הריבוע עם החץ. בחלק מהגרסאות הוא נמצא תחת ⋯
3. לוחצים על ״הוספה למסך הבית״ ואז על ״הוספה״.
4. פותחים את Derech מהסמל החדש. בפעם הראשונה היא מורידה את לוח הזמנים (12 מגה).

היא מתעדכנת לבד, ומקבלת את לוח הזמנים החדש של כל לילה כשפותחים אותה.

</div>

## Features

- Finds the fastest route with any number of changes, leaving now, leaving later or arriving by a time.
- Finds the best time to leave between two times or in a whole day, or one that suits several days, and says when waiting a little makes the trip shorter.
- Uses the real way on foot to the first stop and from the last one, and says so when a walk is only a guess.
- Says what each route costs, with free changes and discounts counted.
- One tap switches between the fastest, cheapest and easiest route, the fewest changes, the least walking and the lowest chance of missing a bus.
- Follows your ride and tells you when to leave, when the bus is coming and when to get off. If you miss a change, it finds a new route.
- When someone can drive you part of the way, finds where to get into their car and where to get out. That also works when you're on a bus already, and it says where a tremp could help. Derech then follows the whole trip and says when the driver should set off.
- Shows live buses on a map, and the next departures at any stop.
- Finds the last way home before Shabbat, holidays and the end of the day.

Routes are calculated on the phone. There is no account and no tracking. To measure walks, the start and destination are sent to the walking server below. You can turn that off in the settings.

It's a web app, so some things the Android version does aren't possible: alerts only work while Derech is open with the screen on, there's no vibration and no widget, and trains often show timetable times only.

## Building

You need Java 17, Maven and Node 22.

```sh
cd core && mvn package && cd ..       # the route search, with its tests
mkdir -p data
java -cp core/target/classes com.derech.app.Download data/feed.zip
java -cp core/target/classes com.derech.app.BuildTimetable data/feed.zip data
node build.mjs data                   # makes dist/, ready to serve
node test/smoke.mjs                   # finds a real trip with it
```

- `core` is the Android app's route search in Java. [TeaVM](https://teavm.org) compiles it to WebAssembly, and to JavaScript for iPhones older than iOS 18.2. `Engine` lists everything the pages can ask it.
- `web` holds the pages. `engine/worker.js` runs the route search and downloads what it needs.
- `relay` passes the feed of bus positions on, because web pages aren't allowed to read it directly. Its address goes in `web/js/config.js`. Without one, Derech shows timetable times only.
- `.github/workflows/publish.yml` builds everything and puts it online after each change and every night.

## Data

- Timetable: [Ministry of Transport](https://gtfs.mot.gov.il/), with [Mobility Database](https://mobilitydatabase.org) as a backup
- Prices: the Ministry's fare files, checked against its [price list](https://bus.gov.il/FaresDistance)
- Live positions: [Open Bus](https://open-bus-siri-requester.hasadna.org.il/) by Hasadna
- Walks: the [OpenStreetMap routing server](https://routing.openstreetmap.de) run by FOSSGIS
- Addresses: [Photon](https://photon.komoot.io) by komoot
- Maps: © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors

Derech is not an official app.
