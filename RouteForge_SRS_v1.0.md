# RouteForge — Software Requirements Specification

**Version:** v1.0 FROZEN  
**Date:** November 10, 2026  
**Project type:** Java-based, browser-accessible dispatch planning and simulation portfolio application  
**Target delivery:** approximately four weeks of focused project work  
**Status:** Approved and frozen on December 1, 2026. Changes require a documented trade-off.

## 1. Product definition

RouteForge is a single-dispatcher application for planning geographically realistic delivery routes across a small fleet and optionally simulating a delivery shift. The same Java route-optimization engine powers both modes.

**Mode A — Route Planner:** Enter an actual depot and delivery addresses, assign a small group of drivers, optimize their routes using road-network estimates, inspect results on a map, and save a plan. No random events occur.

**Mode B — Dispatch Simulation:** Start from a route plan, run a time-accelerated shift with synthetic driver movement and delivery completion, and make dispatch decisions when rare simulated traffic, vehicle failures, or staff absences occur.

**Design goals:** An average user should understand the core workflow without knowing routing algorithms; the result should be credible as a *small-business prototype*, not represented as production dispatch software. Optimization logic is implemented in Java, not outsourced to a provider's fleet-optimization endpoint.

### 1.1 Release boundaries (hard limits)

| Constraint | v1.0 decision |
|---|---|
| User | One local dispatcher/operator; no accounts or roles |
| Fleet | 1–4 named drivers in Planner; 2–4 in Simulation |
| Delivery stops | 1–20 in Planner; Simulation requires at least one stop per initially assigned driver |
| Depot | Exactly one shared starting/ending depot |
| Route shape | Driving only; each active driver starts and returns to the depot |
| Geographical scope | A single reasonably compact city/metro area per plan; provider must find usable driving routes |
| Stop detail | Address and optional short label; fixed 3 simulated minutes of service per stop |
| Vehicle capabilities | Identical, unlimited-capacity vehicles; no load, weight, volume, or skills constraints |
| Dispatch controls | Manual reoptimization after disruptions; no real dispatch to phones |
| Traffic | Synthetic delay applied to selected planned road-network travel legs, NOT live traffic |
| Time | Simulated shift clock; no customer delivery windows or enforced work shifts |
| Persistence | Save Planner plans locally; simulation runs do not need to resume after closing the app |
| Target | A locally runnable web app with professional desktop-browser UX; public hosting is optional after v1 |

## 2. User and core workflows

**Primary user:** A nontechnical dispatcher or small-business owner. There are no separate driver logins in v1. Driver positions, availability, progress, and incidents in Simulation are synthetic.

**Planner workflow:** New plan → name plan → enter depot → add/edit stops → add drivers → validate addresses → optimize → examine colored routes and route metrics → save/reopen plan.

**Simulation workflow:** Open or create valid plan → start simulated shift → monitor drivers and clock → pause/speed up if desired → respond to incident if one occurs → reoptimize remaining work → finish shift → view summary → optionally restart the scenario.

## 3. Functional requirements

The following are **Must Have** for v1.0 unless expressly designated otherwise. IDs remain stable for testing and issues.

### A. Application navigation and usability

- **FR-001** The application shall expose exactly two primary modes: Route Planner and Dispatch Simulation.
- **FR-002** The navigation shall clearly indicate the current mode and route/shift title.
- **FR-003** The main experience shall use a persistent map area plus understandable driver, stop, and action panels; no algorithm knowledge is required to use it.
- **FR-004** Actions that modify or discard a plan or interrupt an active simulation shall provide an appropriate confirmation when data would be lost.
- **FR-005** Empty states and errors shall tell the user what to do next, rather than showing blank screens or stack traces.

### B. Plan creation, drivers, and stops

- **FR-006** A dispatcher shall be able to create a plan with a required name and exactly one depot address.
- **FR-007** A dispatcher shall be able to add, edit, or remove delivery stops, each with an address and optional label.
- **FR-008** A dispatcher shall be able to create, rename, and remove drivers within the applicable mode limits; driver names are not required to be globally unique but must have unique internal IDs.
- **FR-009** The application shall assign a distinct, consistent visual color and written label to each active driver.
- **FR-010** The user shall be able to inspect all stops and drivers before optimization.
- **FR-011** The app shall reject empty addresses, an unresolvable depot, unresolvable stops, or an unsupported stop/driver count with actionable messages.
- **FR-012** The app shall prevent starting Simulation unless at least two drivers exist and the number of valid stops is at least the number of drivers.
- **FR-013** The app shall permit a plan to be edited before a simulation starts; an active simulation operates on a snapshot and cannot be altered by editing the source plan.
- **FR-014** The interface shall show whether a plan is ready for optimization or which prerequisites remain unresolved.

### C. Addresses, maps, and routing data

- **FR-015** Depot and stop addresses shall be geocoded to latitude/longitude through a configured address-search provider when the user submits them.
- **FR-016** Users shall review and accept the returned address/location before adding it to a plan; silent matches shall not be treated as certain.
- **FR-017** The application shall display the depot and all validated stops on an interactive, pan-and-zoom street map.
- **FR-018** A provider shall supply directed road-network travel-time and distance estimates between relevant locations; straight-line distances must not be substituted without an explicit error state.
- **FR-019** The app shall draw calculated driver route geometries that follow roads, with distinguishable route colors and numbered stop markers.
- **FR-020** Map selections and the ordered stop list shall identify the same driver and destination.
- **FR-021** The map shall show any required data-provider and map attribution.
- **FR-022** API errors, timeouts, rate limits, invalid keys, and unreachable destinations shall be surfaced without presenting invented route metrics.
- **FR-023** The app shall avoid unnecessary API calls by reusing travel matrices/geometry within a plan or simulation when permitted by the provider's terms.

### D. Assignment and optimization engine

- **FR-024** All assignment, sequencing, and reoptimization decisions shall be computed in application-owned Java code; external APIs provide geography and travel-cost data only.
- **FR-025** The optimizer shall support one to four active vehicles using a shared depot, with each assigned route returning to that depot.
- **FR-026** Each pending stop shall be assigned to exactly one available driver; no stop is omitted or assigned twice.
- **FR-027** The initial assignment shall use a documented deterministic greedy strategy that considers projected route workloads and travel times.
- **FR-028** Each driver's stop sequence shall be constructed using a Nearest Neighbor heuristic over **road travel time**, not Euclidean distance.
- **FR-029** Each driver's sequence shall then be locally improved with 2-opt using directed road travel costs and complete route-time recalculation for candidate swaps.
- **FR-030** The primary multi-driver objective shall be reducing estimated **latest driver completion time** (makespan); the secondary objective shall be reducing total drive time. Service time is included in completion estimates.
- **FR-031** A clearly defined initial-order baseline shall be computed for comparison using the same drivers, same stops, same depot, and same travel-cost snapshot. If the heuristic result scores worse than the baseline on the stated objectives, retain the baseline as the proposed plan.
- **FR-032** The application shall present solutions as heuristic estimates and must not claim a globally optimal result.
- **FR-033** All assignments and routes shall be reproducible for the same route data, travel-cost matrix, settings, and deterministic tie-breaking rules.
- **FR-034** The optimizer shall refuse to report success if any necessary origin/destination pair is unroutable or if a valid complete assignment is impossible.
- **FR-035** Optimization shall return an explicit route for every active driver, an ordered stop list, driving distance, drive duration, service duration, and estimated finish time.

For the Planner baseline (FR-031), distribute stops in saved input order, round-robin across drivers in saved order. Keep each driver's assigned stops in that order. Compare makespan first and total drive time second, using the same directed costs for both results.

For the initial heuristic (FR-027–FR-033), consider stops by descending depot round-trip drive time and assign each to the driver with the lowest projected completion time, including service and the depot return. Give each driver at least one stop when enough stops exist. Resolve ties consistently using saved input order and internal IDs. Apply Nearest Neighbor and directed 2-opt to each driver's assigned stops.

The v1 optimizer requires a complete directed matrix for the participating locations (FR-034), including each driver's origin for the work being optimized. An unroutable required pair yields an explicit error.

### E. Route Planner mode

- **FR-036** Planner mode shall offer a clear **Optimize Routes** action only when inputs are valid.
- **FR-037** The result view shall show every driver's stops in order and the corresponding line on the map.
- **FR-038** The result view shall show total fleet driving distance, total driving time, and latest estimated completion time.
- **FR-039** The result view shall show baseline versus proposed values and their absolute/percentage differences; negative or zero changes shall be displayed honestly.
- **FR-040** The dispatcher shall be able to revise inputs and optimize again without recreating the whole plan.
- **FR-041** The dispatcher shall be able to save the plan locally and reopen it with its validated locations, drivers, and most recently computed route order.
- **FR-042** The app shall provide one bundled sample plan (e.g. 3 drivers, 12 stops in one city) for a first-time demonstration; any network-dependent operations remain visibly dependent on the provider.

When there are fewer stops than drivers, the Planner returns an explicit empty route with zero work for each unassigned driver. Simulation still requires at least one initially assigned stop per driver (FR-012, FR-043).

Save the route order, estimated metrics, and result metadata together (FR-041). Changes to optimization inputs invalidate the result for the edited plan. Reopening identifies saved estimates as such.

### F. Dispatch Simulation mode

- **FR-043** Simulation shall begin from a valid snapshot of a plan and its optimized route assignments.
- **FR-044** Starting a simulation shall initialize a simulated clock, driver statuses, pending stops, event schedule, and immutable shift-start route baseline.
- **FR-045** The user shall be able to start, pause, resume, and change between 1×, 5×, and 20× time acceleration.
- **FR-046** The UI shall visibly label all driver positions and progress as **simulated**, not live GPS.
- **FR-047** Drivers shall advance through their planned road geometry according to estimated travel durations, then spend three simulated minutes servicing each stop.
- **FR-048** A stop shall only become completed when its driver finishes the simulated service time.
- **FR-049** Driver states shall include Ready, En Route, Servicing, Unavailable, and Finished, and be displayed consistently.
- **FR-050** The app shall display current simulated time, per-driver next stop, completed/remaining deliveries, and estimated remaining work.
- **FR-051** Drivers shall return to the depot after their final delivery and become Finished only after the return leg completes.
- **FR-052** The simulator shall pause when an incident requires a dispatch decision, show an incident alert, and allow the dispatcher to invoke reoptimization.
- **FR-053** Reoptimization shall preserve completed stops and assign only uncommitted remaining work. At an incident pause, drivers retain their simulated location and progress. An available driver at a route boundary starts from the location already reached, including the depot if still there. An available driver with an underway leg or service retains that commitment and resumes it when the shift continues. Reoptimization begins that driver's subsequent work at the next eligible boundary and includes the time needed to finish the committed work in its forecast. A delivery committed to a driver remains assigned to that driver and becomes complete only when service ends.
- **FR-054** Reoptimization shall not alter already completed delivery records or elapsed simulated time.
- **FR-055** If no available driver can complete remaining work, the simulation shall enter a clearly labeled **Cannot Continue** state rather than silently dropping stops.
- **FR-056** When all remaining work and return-to-depot legs finish, the shift shall end and present a summary.
- **FR-057** Restarting the simulation from the original plan shall reset all progress. A new random shift may have different incidents; internal tests may fix a seed for repeatability.

### G. Incident engine and dispatch response

- **FR-058** Random incidents shall be enabled **only** in Simulation, not Planner.
- **FR-059** Each shift shall independently roll at most one automatic incident of each type: traffic (30%), sick driver (3%), and flat tire (2%). These are configurable design defaults, not real-world statistics.
- **FR-060** A sick-driver incident, when rolled, shall occur **before departure**, mark one driver unavailable, and require remaining assignments to be reviewed/reoptimized before the shift proceeds.
- **FR-061** A flat-tire incident, when rolled, shall occur **only at a completed-stop boundary** with remaining stops; that driver becomes unavailable for the rest of the shift and its unfinished work becomes unassigned.
- **FR-062** A traffic incident, when rolled, shall occur **before an upcoming leg**, apply a clearly labeled synthetic slowdown of 1.5×–2.5× to an affected directed origin-to-destination travel cost, and adjust forecasts accordingly.
- **FR-063** The app shall not portray simulated traffic as verified traffic or claim that a real road has closed.
- **FR-064** Each incident shall display its type, affected driver or leg, event time, operational effect, and the response expected from the dispatcher.
- **FR-065** During an incident, the dispatcher shall be able to review the proposed remaining-work reoptimization before applying it.
- **FR-066** For traffic, the dispatcher may keep the current route or apply the proposed reroute; for driver unavailability, the user must reassign valid remaining work or acknowledge **Cannot Continue**.
- **FR-067** Applying a reroute shall replace only future route segments, maintaining the state and simulated location at the incident boundary.
- **FR-068** Every incident and reoptimization decision shall be recorded in a chronological simulation log.
- **FR-069** A clearly labeled **Test Incident** control shall allow manual injection of the three existing incident types in Simulation; manually injected incidents are not counted toward random probabilities.
- **FR-070** For random testing, a seed-controlled event scheduler shall produce repeatable event sequences, with skipped events explained when no valid trigger point exists.

The traffic multiplier affects future travel time for the identified directed pair for the rest of the shift (FR-062). Distance and road geometry stay the same for that pair. A reroute may change which stops a driver visits or in what order. Compare the current future routes with the proposal, where the current routes are still feasible, using the same incident-adjusted costs, simulated state, and committed work (FR-065–FR-067).

Manual test incidents obey the same eligibility and boundary rules as automatic incidents (FR-069). Queue the event for an eligible boundary and explain when no valid trigger is possible. A sick-driver test remains pre-departure only.

### H. Reporting and persistence

- **FR-071** Each driver's display shall report stops completed, remaining stops, and estimated time to finish.
- **FR-072** The shift summary shall show deliveries completed/total, total simulated fleet distance, total simulated drive time, overall elapsed shift time, and incident counts.
- **FR-073** The shift summary shall list reoptimization actions and indicate any incomplete deliveries or a blocked shift.
- **FR-074** The UI shall distinguish measured road-network estimates, calculated optimization output, and simulated outcomes.
- **FR-075** Planner plans shall persist to a local application database across process restarts.
- **FR-076** User-entered data shall be validated at input boundaries and before persistence; corrupted or incomplete saved plans shall fail safely with a useful message.
- **FR-077** A README shall explain installation, obtaining/configuring API credentials, running the app, using both modes, known limitations, and whether data is simulated.
- **FR-078** The repository shall include a concise architecture description and screenshots or a short demo capture showing both modes and a forced disruption.

## 4. Explicit business and simulation rules

- **BR-01:** A delivery is a single visit to one validated location. Same-address duplicate deliveries are not supported in v1.
  Compare normalized accepted addresses and provider location identifiers where available. Reject confirmed duplicates. Coordinate proximity alone is insufficient to reject distinct addresses.
- **BR-02:** A fleet plan has one shared depot; all drivers start and end there. No individual home bases.
- **BR-03:** All drivers are interchangeable. There are no vehicle size, load, skill, or driver-hour constraints.
- **BR-04:** Every stop has a constant three-minute service duration; no per-stop edit.
- **BR-05:** Route travel costs are **directed**: A→B may differ from B→A; 2-opt must respect this.
- **BR-06:** The primary objective is estimated last-driver finish time, with total drive time as secondary. Routes are heuristic, not exact VRP solutions.
- **BR-07:** Planner optimization uses a fixed data snapshot; Simulation may adjust future travel costs for synthetic incidents.
- **BR-08:** The event clock advances only while running and never advances while paused, including while an incident is being resolved.
- **BR-09:** Random incident probabilities apply once **per shift**, not every minute or route leg; therefore many runs will have no incidents. If independent, chance of no random incident is approximately **66.5%** (0.70 × 0.97 × 0.98).
- **BR-10:** Incidents are raised only at route boundaries for v1. No mid-road failure, towing, repair, GPS correction, or road closure detection.
- **BR-11:** Reoptimization affects only incomplete stops and active drivers; a driver made Unavailable cannot receive new work.
- **BR-12:** On incident review, the simulator remains paused until the dispatcher resolves the alert or marks the shift unable to continue.
- **BR-13:** A finished shift cannot be edited. Start a new shift from the saved plan for another run.
- **BR-14:** Simulation outcomes represent model assumptions, not actual fleet ETA promises or safety-critical instructions.

## 5. Nonfunctional requirements

- **NFR-01 — Platform:** Runs as a Java 21+ Spring Boot application accessible in a current desktop browser on localhost; external public deployment not required.
- **NFR-02 — Architecture:** Separate domain models, routing-provider adapters, optimizer services, simulation/event services, persistence, API controllers, and presentation code.
- **NFR-03 — Core language:** Fleet assignment, optimization, event scheduling, and simulation state transitions shall be implemented in Java; JavaScript handles browser UI and map rendering.
- **NFR-04 — Mapping technology:** Use a stable Leaflet release and an OSM-compatible tile source, obeying provider attribution and usage policies.
- **NFR-05 — Routing providers:** Use a configurable hosted geocoding/directions/matrix service (candidate: openrouteservice); no external fleet-optimization API.
- **NFR-06 — Secrets:** API keys are stored in local environment/configuration files outside source control; `.env`/local secrets are ignored by Git.
- **NFR-07 — Persistence:** Use an embedded H2 file database through standard Spring persistence patterns; no database server installation needed.
- **NFR-08 — Responsiveness:** The interface is optimized for desktop screens (1280 px and wider), remains usable at 1024 px, and requires no native mobile app.
- **NFR-09 — Accessibility:** Text labels accompany colors/icons; interactive controls have keyboard access and visible focus; standard form controls have accessible labels and readable contrast.
- **NFR-10 — Performance:** On a developer-class computer, the in-memory optimization step for 20 stops/4 drivers should complete within 3 seconds after the travel matrix has been fetched. API latency is measured separately.
- **NFR-11 — Simulation fluidity:** At 1×, 5×, and 20× speeds, the UI shall remain responsive and simulated clock progression shall be monotonic.
- **NFR-12 — Reliability:** Failed provider requests shall not corrupt saved plans or terminate the entire application; no fabricated map geometry or metrics as fallback.
- **NFR-13 — Testability:** Unit-test optimization invariants, incident eligibility, deterministic random seeds, and simulation state transitions; use mocked provider data for repeatable tests.
- **NFR-14 — Integration tests:** Validate plan storage/retrieval and at least one end-to-end scenario for each mode with controlled routing responses.
- **NFR-15 — Documentation:** GitHub README provides a <15-minute local setup path for a reader with the required Java tooling and provider credentials.
- **NFR-16 — Transparency:** The UI and documentation distinguish real geographic road data from all simulated progress, delays, and incidents.

## 6. Suggested implementation choices (frozen defaults)

| Layer | Choice | Reason |
|---|---|---|
| Runtime/backend | Java 21 + Spring Boot | Demonstrates OO design and keeps core logic in Java |
| Browser client | HTML, CSS, plain JavaScript | Sleek interface without adding an entire second application framework |
| Map | Leaflet stable release | Interactive markers, polylines, map controls |
| Geocoding / travel costs / road geometry | openrouteservice or equivalent provider behind Java adapter | Real addresses, matrices, driving routes; allows replacement if API quota/terms require |
| DB | H2 in file mode | Simple single-user local persistence |
| Tests | Spring Boot-managed JUnit Jupiter + Spring Boot testing support | Algorithm and state-machine tests |
| Build | Maven | Repeatable run/build/test workflow |
| Hosting | `localhost` first | Avoids deployment and account-management scope |

**Provider feasibility note:** A 21-location (depot + 20 stops) all-pairs matrix contains 441 directed entries. Published openrouteservice hosted matrix restrictions currently allow up to 3,500 origin/destination combinations per request for standard matrix calls, but actual plan quotas, options, rate limits, and direction-geometry requests still need verification against the configured account. Do not rely on hosted optimization services or assume live traffic availability. See provider references in §11.

## 7. Minimum data model (conceptual)

- **RoutePlan:** ID, name, depot, list of stops, list of drivers, timestamps, last proposed assignment/sequence.
- **Location:** display address, latitude, longitude, geocoder/provider metadata needed for validation.
- **DeliveryStop:** ID, route-plan ID, location, optional label.
- **Driver:** ID, route-plan ID, display name, visual style.
- **DriverRoute:** driver ID, ordered stop IDs, origin, destination depot, estimated metrics, drawable road geometry.
- **TravelMatrixSnapshot:** location IDs, directed distances/durations, retrieval metadata.
- **SimulationShift:** copy of plan/assignment, simulated clock, status, driver states, completed-stop IDs, initial baseline, event seed.
- **Incident:** type, simulated time, affected driver/leg, severity, state, dispatcher decision.
- **SimulationLogEntry:** timestamp, event or decision, human-readable description.

In-memory simulation state need not be persisted/recovered across app restarts in v1. Database persistence is limited to Planner plans and their saved route results.

## 8. Acceptance tests (definition of done)

- **AT-01 — Basic planning:** Given one depot, 3 drivers and 12 valid addresses, the user can optimize and view three colored road-following driver routes, all 12 stops assigned exactly once, and the drivers returning to the depot.
- **AT-02 — Address validation:** When an invalid or ambiguous address is entered, the user receives an actionable correction/confirmation prompt. No fake coordinate is used.
- **AT-03 — Actual routing:** Estimates are retrieved from the configured provider's driving matrix, not straight-line calculations; road geometry shown matches the returned directions.
- **AT-04 — No duplicates/missing:** For 20 test stops across 4 drivers, the final assignment contains exactly the original unique stop IDs and no repeats.
- **AT-05 — Objective transparency:** Baseline and optimized metrics use the same costs; the selected proposal is not worse than baseline under the documented makespan-then-total-drive objective.
- **AT-06 — Determinism:** With identical stop/driver data and matrix, repeated optimization yields identical output.
- **AT-07 — Save/reopen:** A plan and saved route order are unchanged after app restart and reopen.
- **AT-08 — Clean run:** When no incident is scheduled, Simulation completes all stops and return legs and produces a correct shift summary.
- **AT-09 — Clock:** Pause freezes progression; resume continues; 5×/20× accelerate the synthetic clock without skipping stop completion or events.
- **AT-10 — Sick driver:** A forced pre-shift call-out marks that driver unavailable and prompts assignment of remaining stops only to available drivers.
- **AT-11 — Flat tire:** A forced failure after a stop preserves earlier completions and redistributes the driver's pending stops; no completed stop is reassigned.
- **AT-12 — Traffic:** A forced traffic delay increases the identified leg's synthetic travel cost, visibly updates estimates, and offers keep-route versus apply-reroute.
- **AT-13 — Incident log:** Incident, dispatcher choice, and route change appear in a correctly ordered shift log.
- **AT-14 — Randomness:** Fixed seeds reproduce identical scheduled events. Across a large deterministic test sample, configured event rates are statistically plausible; no test requires an incident to appear in a single random run.
- **AT-15 — No drivers:** If all usable drivers are unavailable with outstanding stops, the shift visibly enters Cannot Continue with undelivered stops reported.
- **AT-16 — Provider failure:** Simulated timeout/rate limit does not crash the app, erase a saved plan, or substitute incorrect metrics.
- **AT-17 — Accessibility:** All primary planning and simulation controls can be reached with keyboard; driver identity is not communicated by color alone.
- **AT-18 — Portfolio demo:** A clean checkout runs from documented instructions, and a reviewer can complete both workflows with the bundled sample plan and a manually injected incident.

## 9. Explicitly out of scope (feature-creep protection)

The following are **not v1.0 requirements** and should not be implemented unless a documented scope trade-off removes equivalent work:

1. Mobile driver application, logins, accounts, roles, permissions, or authentication.
2. Live GPS, real driver tracking, real-time vehicle telemetry, driver messaging, or actual dispatch to drivers.
3. Multi-depot routing, more than four drivers, more than 20 stops, or cross-country optimization.
4. Vehicle capacity, weight/volume limits, time windows, priority orders, vehicle types, fuel costs, breaks, payroll, or staffing schedules.
5. Live traffic feeds, road closures, predictive weather, road accidents, or weather incidents.
6. More random incident types than traffic, pre-shift sickness, and flat tires.
7. Repairs, towing, replacement vehicles, mid-road breakdown handling, or real-world accident/safety workflows.
8. Multiple shifts running concurrently, replaying/saving an in-progress shift, or long-term analytics dashboards.
9. Customer notifications, tracking pages, receipts, inventory, order management, payments, or invoicing.
10. User-configurable event probabilities, event editor, level progression, scores, leaderboards, or gamification.
11. Machine learning, chatbots, generative AI, exact mathematical VRP solvers, or provider-side route optimization.
12. CSV bulk import, PDF exports, mobile navigation handoff, customizable themes, and advanced data export.
13. Automatic cloud deployment, multi-user synchronization, offline tile downloads, or production SLA guarantees.
14. Unlimited per-stop manual route rearranging during simulation; incidents are handled through the proposed reoptimization decision.

## 10. Development sequence and change control

### Four-week implementation sequence

| Week | Deliverable | Gate |
|---|---|---|
| 1 | Domain model, Java optimization engine on mocked matrices, tests, basic Spring Boot app, plan CRUD | Stop IDs assigned once; deterministic optimizer tests pass |
| 2 | Geocoding, real road matrix and geometry, Leaflet planning UI, saved plans | Functional Planner demonstration with realistic mapped route |
| 3 | Simulation clock, driver progress, event scheduler, reoptimization state machine, manual injection | Clean and disrupted shifts pass tests |
| 4 | Visual polish, error handling, sample data, README, integration tests, demo capture | Acceptance tests pass; no unresolved data-loss defects |

### Scope-control rule

This document is **v1.0 FROZEN**. A newly imagined feature goes into `BACKLOG.md`, not directly into v1.0. The only exceptions are a defect preventing an acceptance test or a necessary provider compatibility fix. For any scope change, record: **requested change → user benefit → time/cost → which existing requirement is removed or simplified → acceptance impact**. Do not silently expand the schedule.

### Release readiness

v1.0 is complete only when: core Planner workflow works with real addresses, the Java optimizer supplies valid routes, Simulation can finish a clean shift, all three disruptions can be manually tested, reoptimization preserves completed work, failures are handled, saved plans survive restart, and setup/testing/demo documentation is present.

## 11. External references and implementation caveats

- Leaflet documentation: https://leafletjs.com/ — interactive markers, polylines, and map controls; prefer stable rather than a prerelease.
- openrouteservice endpoints: https://giscience.github.io/openrouteservice/api-reference/endpoints/ — directions, matrix, and hosted geocoding. Do not use their hosted optimization service for application logic.
- openrouteservice hosted limits: https://giscience.github.io/openrouteservice/hosted-api-restrictions — hosted matrix and directions restrictions; account quotas can also apply.
- OpenStreetMap tile policy: https://operations.osmfoundation.org/policies/tiles/ — attribution, rate-limit-friendly usage, no bulk/offline tile download.

**Note:** This is an implementation-oriented portfolio specification, not a guarantee of production fleet-routing accuracy. The selected geocoding/routing provider and account limits should be checked during week 1 and changed via the provider adapter if needed, without expanding the product feature set.
