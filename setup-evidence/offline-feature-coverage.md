# Offline running features

Reviewed December 2, 2026. The tester requests standard and subscription features that can run without additional infrastructure costs or third-party APIs. Running comes first. Other sports belong on the roadmap. The tester explicitly approved offering opt-in storage of precise tracks on the S23. Recording starts off. Scope is local development. Distribution and live service changes require their own release authority.

## Feature coverage for runners

| Strava capability | Stride equivalent and data dependency |
| --- | --- |
| Recording, splits and live stats | Existing GPS distance, active time, current pace, average pace, pause, resume, screen-off tracking, offline spoken kilometer splits. Add saved splits, pace analysis and personal best efforts from measured distance and time. |
| Training log and cumulative stats | Browse finished workouts by week, month and year. Compare like portions of consecutive periods. Distance and duration work for older runs. |
| Custom goals and challenges | Personal distance, time and frequency targets for a week, month or year. Existing weekly quest and postcards reward progress. Personal goals work locally. Shared group standings need other participants' results. |
| Manual activity, activity journal, gear | Record a missed run, edit local notes and perceived effort, associate shoes and inspect distance by pair. An explicit loop label supports comparing known routes with older runs. |
| Personal records and workout analysis | Derive best efforts from ordered measured distance and active time, label pauses/gaps and incomplete coverage. A run total cannot establish the fastest kilometer inside it. |
| Routes, personal heatmaps and matched runs | New opt-in tracks provide geometry for an offline personal trail map, trace following, off-route distance and comparison of repeated routes. Downloaded GPX files and locally stored routes can supply geometry without map tiles. |
| Custom segments and live segments | A personal split or marked section can be compared with the runner's own historical efforts. Community segment definitions, popularity and rankings require shared data. |
| Relative effort, fitness, fatigue and freshness | Runner-entered effort × active minutes can supply a transparent training-load estimate and longer-term trends. Never imply that it reproduces Strava's proprietary score. Existing Versa heart rate is ephemeral. |
| Elevation, grade-adjusted pace, custom zones | Device elevation requires accuracy checks, smoothing and gap handling. Pace zones can use local pacing targets. Historical heart-rate zones would require a separately authorized change to the ephemeral heart-rate design. |
| Training plans, workout suggestions and predictions | Offline templates and bounded rules can use goals and recent completed workouts. Show confidence and data minimums for any pace or finish-time estimates. Compare predictions against subsequent runs. |
| Route planning and offline downloads | Track overlays and imported routes work offline. A routable street/trail map and turn directions need a licensed on-device map and routing data, plus a size and update plan. Suggested routes based on public popularity need a shared dataset. |
| Standard activity utilities | Local search/filter, titles, photos via Android's picker, gear, private-by-default workouts, share sheets and local file export are possible. Editing a track needs defined recalculation rules for splits, efforts and goals. |
| Auto-pause, screen settings, audio and sensors | Auto-pause and audio/display preferences can use local Android facilities. Test stoplights, GPS drift, slow walkers and manual pause before enabling movement detection by default. Direct BLE sensor support needs consent and device testing. |
| Yearly review, personal challenges and trophies | Summaries, local challenges, skill games, illustrated awards and runner-controlled sharing can use saved workouts. The expedition adds a three-scene reward paid for by active time. |
| Community, safety and commercial features | Public feed, clubs, global heatmaps, live Beacon delivery, public leaderboards and real-time group challenges need shared data or delivery. Manual sharing can use Android's share sheet. Weather history needs either a provider or a runner entry. Partner perks, editorial subscriptions and human support are services. |
| Later sports | Cycling, swimming and other sports need separate movement filters, gear, units and record definitions. Cycling power analysis also needs meter data. Keep these out of running records. |

The inventory is a development scope, not a claim of full feature parity. Update delivered rows against build evidence in SESSION.md. Strava’s standard recording flow and subscription catalog are the comparison sources. [Standard recording](https://support.strava.com/en-us/articles/15402137-how-do-i-record-an-activity-on-strava) · [Subscription catalog](https://support.strava.com/en-us/articles/15402044-what-features-are-included-in-a-strava-subscription) · [Training log](https://support.strava.com/en-us/articles/15402077-training-log)

## Local 0.18 implementation

| Where in Stride | What the runner can use |
| --- | --- |
| Trail | Personal distance, time and run-count targets. A calendar with selected run days, active-minute targets and scheduled duration. A three-scene illustrated expedition calibrated to previous runs. |
| History | Search by text, date or tag. Compare training by week, month or year. Enter a manual run or export a summary CSV through the Android file picker. |
| History → Training details | Shoe mileage, four weeks of perceived-exertion load with coverage counts, and personal distance records. Race estimates show their reference effort, model and limitations. |
| Run recap | Journal, shoe, loop, effort, optional photo, activity title and tag. One locally calculated observation when the saved history supports it. Kilometer or mile splits and time by personal pace zone require measured samples from new runs. Share a text summary using Android. |
| History → Routes | Offline track outlines, personal coverage, matched routes, GPS-based ascent, flat-equivalent pace, private segment comparison, GPX files and user-entered courses. Grade adjustment uses the published Minetti running cost curve for continuous measured blocks. It is a Stride estimate. [Original study, equation in Figure 3](https://runscribe.com/wp-content/uploads/power/Minetti2002.pdf) |
| Settings → Training | Opt in to saving precise coordinates locally, auto-pause and keeping the display awake. Erase saved tracks independently of workout summaries. Imported courses are managed separately. |

Remaining for field validation: outdoor GPS accuracy, battery use over a full run, auto-pause with real stoplights, segment triggers on parallel paths, import of runner-supplied map data and verification of the installed S23 update. Advanced plan coaching, broad map coverage, direct sensors and multisport analysis are separate product work. Strap-based live heart rate and Google Health's synced workout records require different integrations.

The tester explicitly deferred Android Health Connect after reviewing the option to read heart rate for the saved run's time window. Future scope would need a permission request on the handset. Current Fitbit readings keep their existing ephemeral behavior. No personal health records were accessed during this development work.
