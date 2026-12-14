# RouteForge

RouteForge is a local route planner and dispatch simulator for small delivery fleets. Confirm places or addresses, optimize routes with the Java engine, compare estimated workloads, and simulate a shift from a saved plan. The [frozen v1.0 requirements](RouteForge_SRS_v1.0.md) describe the full release.

## Development setup

Use a JDK 21 installation. In IntelliJ IDEA, set the project SDK and Maven runner JRE to JDK 21 and select the Maven wrapper as the Maven home. The wrapper downloads the project's pinned Maven version on first use. A fresh build also needs access to Maven Central for dependencies.

From the project root in PowerShell, set `JAVA_HOME` for the current session if a JDK 21 is not already available on `PATH`. Use the path to your JDK installation, without `\bin`.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\mvnw.cmd --version
.\mvnw.cmd clean verify
```

On macOS or Linux, run `sh ./mvnw --version` and `sh ./mvnw clean verify`. Check that the wrapper reports Java 21. The `verify` build runs the test suite and packages the executable JAR in `target/`. The build requires no routing API credentials or separate database server.

Run the JavaScript tests with `node --test src/test/js/*.test.mjs`. With Playwright available to Node and Chrome installed, run `node --test src/test/browser/workspaces.fixture.mjs` for the browser fixture. Set `ROUTEFORGE_PLAYWRIGHT_MODULE` to the module path if Playwright is installed outside the project, or `ROUTEFORGE_BROWSER_CHANNEL` to use another installed Chromium channel. The fixture serves the workspace assets locally and supplies fixed API responses and road positions.

## Running the Planner

Create an API key in your [HeiGIT account](https://account.heigit.org/). Set it in the environment that launches Spring Boot. For example, from the project root in PowerShell after `clean verify`:

```powershell
$env:ROUTEFORGE_ORS_API_KEY = 'your-heigit-api-key'
& "$env:JAVA_HOME\bin\java.exe" -jar target/routeforge-0.0.1-SNAPSHOT.jar
```

If Java 21 is on your `PATH`, use `java -jar target/routeforge-0.0.1-SNAPSHOT.jar`. For an IntelliJ run configuration, set `ROUTEFORGE_ORS_API_KEY` in **Environment variables**. Open [the local Planner](http://127.0.0.1:8080/). The app opens and saved plans are available without a key. Address lookup, road costs, and route drawing require a working key and internet access. Tiles also require internet access.

H2 creates `data/routeforge.mv.db` relative to the working directory. Use the same working directory on restart, or set `ROUTEFORGE_DATABASE_URL` to an absolute H2 file URL such as `jdbc:h2:file:C:/RouteForgeData/routeforge`. Database files and local secrets are ignored by Git.

RouteForge uses the current [HeiGIT endpoint](https://ask.openrouteservice.org/t/deprecating-api-openrouteservice-org-in-favour-of-api-heigit-org/7912). The key stays on the server. The adapter requests address candidates, an all-pairs driving matrix, and a driving line for each proposed driver route. Java selects the assignments and stop order. By default, reopening a plan uses its saved estimates and requests fresh geometry for the saved order. If your service terms allow it, pass `--routeforge.geography.reuse-provider-responses=true` when starting the app to enable short-lived in-memory reuse of identical matrix and directions requests. Raw matrix and geometry responses are kept out of the database. The map shows the routing and [OpenStreetMap tile](https://operations.osmfoundation.org/policies/tiles/) attribution.

## Using the Planner

1. Choose **New plan**, enter a name, and search for the depot by business, institution, landmark, or street address. Select a match and choose **Use this location**. The empty map starts in Johnstown, Pennsylvania. Searches without a confirmed depot favor that area while still allowing explicit locations elsewhere. Include a campus, city, or postal code to narrow ambiguous searches.
2. Add 1–4 drivers and 1–20 delivery stops. With a confirmed depot, stop searches default to a 25-mile radius. Choose 5, 10, 25, or 50 miles, and compare the result locations and approximate straight-line distances from the depot before confirming each match. If the intended destination is missing, use **Search without radius** to repeat the query. **Load sample** supplies a Boston plan with addresses ready to look up and confirm.
3. Choose **Optimize routes**. The app saves valid edits, requests driving costs, runs the optimizer, and draws the proposed routes. Select a driver to inspect the sequence and use **Route results** to compare the baseline and proposal.
4. Use **Save plan** for edits and **Saved plans** to reopen a plan. A routing edit clears the current estimate until you optimize again. A name or label edit preserves the estimate.

Search returns up to five relevant matches from the HeiGIT-hosted Pelias geocoder. Name searches prioritize venue records. Numbered street searches start with the original text and can try a structured lookup or a normalized spelling when the first response has no exact match. The radius limits stop searches. The default Johnstown focus and **Search without radius** influence ranking without imposing a geographic cutoff. [HeiGIT geocoder documentation](https://giscience.github.io/openrouteservice/api-reference/endpoints/geocoder/) · [Pelias search and ranking](https://github.com/pelias/documentation/blob/master/search.md)

Coverage and street details depend on the provider's index. A result marked **Approximate address** can be a provider estimate, and **Unverified address** has incomplete match evidence. A road or locality alone cannot confirm a numbered address. If a verified street address is missing, try the name of the building or business and confirm it only if the returned location is the intended destination. Venue points may mark the premises generally, so check the intended entrance where that matters. [Pelias result quality](https://github.com/pelias/documentation/blob/master/result_quality.md)

Driving costs are road-network estimates. Fleet distance and driving time sum the driver routes. Latest finish is the time until the last driver is expected back at the depot, including three minutes of service per delivery. The proposal is a heuristic estimate. The comparison uses the same matrix for both route sets.

## Using Dispatch

1. Open **Dispatch** in the workspace navigation, choose **Load optimized plan**, and select a plan. Dispatch prepares the proposed routes and their road geometry. Start becomes available when the plan is ready. If routing setup or road data is unavailable, correct the problem and load the plan again.
2. Choose an **Incident preset** before starting. **Realistic** is the default (1× base probabilities). **Incident-free** disables disruptions (0×). **Challenging** doubles their probabilities (2×), and **Stress test** quadruples them (4×). Probabilities are capped at 100%.
3. Dispatch displays a generated **Active seed**. To replay a known shift on the same route snapshot, paste its seed into **Seed override** and select **Apply** or **Start**. **New seed** generates a different seed. Once the shift starts, the settings are locked until Reset.
4. Choose **Start**. The virtual clock starts at `00:00:00`. Choose 1×, 5×, 10×, 30×, or 60× to control elapsed simulation time. Pause freezes the clock and drivers, and Resume continues from the same point. Reset restores the loaded assignments, clears progress and incidents, and sets the speed to 1×. It retains the incident settings and seed for replay.
5. Use the map, driver cards, incident center, and event log to follow the shift. Each delivery completes after exactly three simulated minutes of service. Open **Manage assignments** on a driver or the unassigned queue to pause the shift, choose an action, and preview its estimated effect. After confirming or canceling, use **Resume** to continue.
6. When the remaining work needs an operator decision, Dispatch pauses in **Intervention required**. Recover by assigning the outstanding deliveries to eligible drivers, or use **End shift** to retain the current results. The final summary reports delivery completion and fleet recovery separately.

Java keeps an immutable copy of the proposed assignments and an independent operational assignment for each delivery. It advances one virtual clock across all drivers when the browser requests state. The browser renders Java's positions on Leaflet and preserves the map view during state updates. A tab can hold its own run. Runs are kept in memory, released when leaving Dispatch, and expire after 30 minutes without requests if cleanup on exit fails.

Dispatch uses the routing provider at load time to prepare road geometry. The saved plan stores aggregate travel estimates for each driver. When the original per-leg matrix costs are available in memory, Dispatch can use them. Otherwise it apportions those saved totals according to the directions provider's leg estimates. This preserves the planned driving and distance totals while estimating when each driver reaches intermediate stops. No routing requests are made as the clock advances. All displayed movement, service, and shift outcomes are simulated.

### Phase 5.1 incident rules

These simulation settings supersede the incident schedules and defaults in the frozen v1.0 requirements for Phase 5.1. The rates are balancing assumptions.

| Incident | Base probability | Simulated effect |
| --- | --- | --- |
| Traffic congestion | 15% per travel leg | 3–15 minutes of slower movement on the existing route |
| Road closure | 2% per travel leg | 10–30 minutes stopped at a temporary obstruction on the existing route |
| Flat tire | 1% per assigned driver per shift | 20–45 minutes stopped before travel resumes |
| Driver called in sick | 2% per assigned driver per shift | Unavailable before departure and for the full shift |
| Vehicle breakdown | 0.5% per assigned driver per shift | Unavailable from the time of breakdown through the end of the shift |

Each positive-duration travel leg, including the depot return, has one congestion roll and one road closure roll. When both are selected, the closure takes precedence. Sick drivers and drivers without deliveries generate no travel incidents. Each selected flat tire or breakdown is placed at a seeded point in the driver's nominal driving time. The event follows that point along the route through earlier delays and falls outside service. If a flat tire and a breakdown share the same point, the breakdown takes precedence. Future incidents stay private until they occur. Temporary incidents resolve automatically, and unavailable drivers retain their remaining assignments.

`IncidentConfig` defines and validates the individual probabilities and inclusive duration ranges. The Dispatch interface offers preset selection, and Java callers can supply individual rules. The summary preserves the planned metrics and reports actual elapsed shift time separately from cumulative temporary delay in driver-minutes. Concurrent delays contribute to the cumulative total for each affected driver. A shift with an unavailable driver may end before the planned finish, so a completion difference is only shown for a complete shift.

### Phase 5.2 assignment and incident rules

The dispatcher reviews the outstanding stops and explicitly chooses the action and receiver. A receiving driver's existing stop order stays in place, including service already underway. The selected stops follow that work in selection order, before the return to the depot. A reviewed preview uses road costs for the proposed remaining legs and keeps those legs for confirmation. A changed operation requires a new preview. The clock stays paused after confirmation or cancellation. Completed deliveries keep the ID of the driver who performed them. A driver who has finished a route can receive more work and leave the depot again.

Route changes preserve the traveled section of any replaced leg and start the next section from the vehicle's current point or the location where service is underway. Active traffic and immobilization carry into the revised route. Acknowledgment marks an incident as read while its operational consequences continue. Removing an actively disrupted driver records the incident as **Interrupted** and counts the delay incurred up to removal. The incident history records the operational impact ending at removal. Road closures simulate a temporary obstruction. Routing requests use the normal road network.

The shift retains the original sickness, flat tire, and breakdown draws for drivers with a starting assignment. Initially idle drivers skip these driver-level draws and can receive per-leg traffic and closure incidents when dispatched. A pending flat tire or breakdown keeps its remaining nominal driving-time offset when the remaining route changes. If the new route ends before that offset, the remainder is carried forward to a later dispatch during the same shift. Untouched travel edges keep their scheduled events. Removed edges lose their queued congestion or closure, and each newly created eligible edge samples those incidents from the shift seed, driver ID, origin coordinates, and destination ID. A replacement first leg that already carries an active disruption keeps that incident. Scheduled incidents stay private until they occur. Preview requests, cancellations, and polling do not affect these draws.

ETAs include currently known delays and service time. A fleet estimate is unavailable while any delivery lacks an eligible driver. The routing provider can snap road geometry to nearby roads. The simulation joins rerouted geometry to the live vehicle position and rejects routes whose provider waypoints are outside the supported snapping tolerance. Actual distance uses the route provider's leg distances, prorated along the traveled fraction of partial legs. The final summary compares those results with the saved plan and shows elapsed time differences when deliveries and fleet recovery both complete. It counts concurrent incident delays in driver-minutes and keeps the delivery and fleet outcomes separate.

### Manual Phase 4 verification

1. In Planner, create **Pittsburgh lunch deliveries** with one driver. Search for **Whole Foods Market, East Liberty, Pittsburgh** as the depot. Add **Bakery Square, Pittsburgh**, **Carnegie Library of Pittsburgh, East Liberty**, and **The Frick Pittsburgh** as stops. Confirm each intended location, optimize, and record the proposed stop order, distance, and latest finish.
2. Load the plan in Dispatch and compare the route color and stop order to Planner. Choose **Incident-free**, then start at 1× or 5×. Zoom in and pan to check that the driver follows the road bends. Leave the viewport panned for several updates, then use **Fit map** to show the routes again.
3. Pause during a driving leg and check that the clock and marker hold. Select 10×, resume, and check that movement accelerates. Reset while paused or running. Check that all progress and log entries clear and that the speed returns to 1×.
4. Start again and use 30× or 60× to observe service, delivery completion, the depot return, and the final shift summary. The log should show three simulated minutes between arrival and completion at each stop. Fleet delivery progress can reach 100% before the final depot return. Check the summary's completed deliveries, elapsed time, drive time, service time, and distance against the plan and event log.
5. Save and optimize a separate Pittsburgh plan with two or more drivers and multiple stops. Load it in Dispatch and verify that assigned drivers move under the same clock and may arrive, service, or return independently. To check an unassigned driver, use a separate plan with more drivers than deliveries. The unassigned driver should remain at the depot and finish with zero deliveries.
6. Return to Planner and reopen the original **Pittsburgh lunch deliveries** plan. Compare its assignments, estimates, and save timestamp with the values recorded before Dispatch. Reopen Dispatch and load the plan again to check that it starts as a fresh run.

### Manual Phase 5.1 verification in Brave

1. Start RouteForge with the usual routing configuration, open `http://127.0.0.1:8080/dispatch` in Brave, and load an optimized plan. Complete the incident-free run above. Verify zero incidents and undelivered stops, a zero completion difference, the original latest finish, and depot returns for all assigned drivers.
2. Load a plan with two or more assigned drivers and several positive-duration legs. Choose **Realistic** and start. Check that the drivers advance independently, the incident controls lock, and the summary displays the preset and seed. A realistic run can finish without incidents.
3. Reset, choose **Stress test**, and use a plan with at least eight stops to make multiple disruptions likely. Start at 5× or 10× to observe incident notifications, card and marker changes, incident counts, and recovery ETAs. If the run has fewer than two incidents, reset and select **New seed** before starting. Record the seed and the incident types, drivers, occurrence times, and final summary.
4. Reset and replay the same loaded plan with that preset and seed. Run at a different speed, pause during travel or a delay, then resume. Compare incident occurrence times, delivery outcomes, and elapsed shift time with the previous run. The incident schedule and summary should match.
5. For guaranteed individual incidents, restart the app with the development switch below, reload the plan in Brave, and set **Seed override** to `571`. **Force incident (development)** applies the chosen type to every eligible driver or leg. Select **Traffic congestion**, then start and verify that drivers move continuously, ETAs increase, and service still takes three simulated minutes. Reset and repeat with **Road closure** and **Flat tire** separately. Verify that affected markers hold position until the recovery time and then move again. Each incident should have one notification and matching occurrence and recovery entries in the log.
6. Reset and force **Driver called in sick**. Verify immediate unavailability at the depot, with no ETA or depot-return event for affected drivers. End the shift to see the incomplete delivery outcome. Reset and force **Vehicle breakdown**. Verify that affected drivers stop on a travel leg, keep any completed deliveries, and never appear in the depot return count. A breakdown on a return leg can leave zero undelivered stops and an incomplete fleet recovery outcome.
7. Reopen the original plan in Planner and compare its assignments, travel metrics, latest finish, and save timestamp with the original values.

To enable the development selector, add the following argument to the normal Java launch command. In IntelliJ, use **Program arguments** for the same switch. The switch defaults to false.

```powershell
& "$env:JAVA_HOME\bin\java.exe" -jar target/routeforge-0.0.1-SNAPSHOT.jar --routeforge.dispatch.development-incidents=true
```

### Manual Phase 5.2 acceptance in Brave

1. Launch with a working routing provider and the development switch above. Open [Dispatch](http://127.0.0.1:8080/dispatch) in Brave. Prepare and optimize a plan with three drivers and a mix of nearby and farther stops. Use enough stops for multiple drivers to have an assigned route and for at least one driver to have several stops. Record the saved assignments, planned fleet finish, driving distance, and the saved plan's `updatedAt` from `GET /api/plans/{id}` in Brave's Network panel. Reset and reconfigure incident settings between scenarios. Use **Incident-free** as the base preset when forcing an incident for a single **Affected driver**, and use 1× or 5× while positioning vehicles for an intervention.
2. For each confirmed change, check the clock, map center and zoom, driver positions, assignment details, and event log. The preview shows the current and revised workload and finish estimates, driving distance and duration deltas, and a revised fleet estimate. Wait several wall-clock seconds while reviewing the preview and after closing it. Virtual time should stay frozen until you select **Resume**. Keep the same loaded plan and record the seed when replaying a scenario.

#### A. Sick driver and manual redistribution

1. Force **Driver called in sick** for a driver with several deliveries and start. Verify the driver's marker remains at the depot, with no departure or estimated finish. Acknowledge the incident and verify its status still indicates unavailability, with a separate acknowledgment in incident history and the event log.
2. Open the affected assignments from the incident center. Select one outstanding stop and choose an available driver. Preview and confirm. Transfer the remaining stops to a second available driver using **Select all**, then preview and confirm. Check that existing receiver work keeps its order and that selected deliveries appear before the depot return in the order shown in the preview.
3. Resume and complete the shift. Each moved stop should have exactly one delivery completion, owned by its final driver. The summary should report all deliveries completed and the sick driver unavailable, with no return event for that driver.

#### B. Vehicle breakdown after delivery service

1. Force **Vehicle breakdown** for a driver with a short first leg and longer later legs. Start with seed `571`. If the breakdown precedes all service or falls on the depot return, reset and use **New seed** until it follows a `DELIVERY_COMPLETED` event and the driver still has outstanding deliveries. Record that seed. Choose a second driver who is moving when you pause. If the receiver is servicing a stop, wait for that service to finish before pausing to check the moving-route case.
2. Record the broken vehicle's position and the receiving vehicle's position. Preview and confirm a transfer of the outstanding work. Verify completed deliveries stay attributed to the broken-down driver, the receiving path continues from the vehicle's frozen position, and the broken vehicle stays at the same point after Resume. If the receiver is on a depot return, its revised path should divert from that point into the newly assigned work.
3. Finish the shift. Verify the final result shows the completed deliveries, the actual traveled distance including the partial breakdown leg, and the broken-down vehicle as unavailable with no depot return.

#### C. Temporary disruption and active service

1. Force **Flat tire**. While the incident is active, acknowledge it, then transfer some of the stopped driver's outstanding work. Verify the incident's expected recovery time and vehicle position survive confirmation. Resume and verify it resolves at that time. Repeat with **Road closure** if desired. The road closure is a simulated temporary stop.
2. Repeat a transfer into a driver who is actively servicing a delivery. Verify the stop currently in service is protected and that the receiver completes it at its original service completion time before starting the revised remainder. Verify the assignments manager also prevents moving that stop away or removing its driver during service.

#### D. Incident-free workload balancing and queue

1. Select **Incident-free**, start, and open a moving driver's assignments. Move two outstanding deliveries to an available driver using an order you can identify. Check the proposed workload and ETA changes before confirming. Verify ownership and marker color, the resulting geometry, the driver markers, and the map viewport after confirmation. The other routes should keep their existing geometry.
2. Unassign a delivery and confirm it appears in the queue with a distinct map marker and still counts as unfinished. Assign it from the queue and confirm the empty queue collapses. For a returned driver, verify that assigning work produces a redispatch event and a new route from the depot.
3. Once the first driver's active service has ended, remove them from service. Verify the confirmation describes where their outstanding work goes, those deliveries enter the queue, and the card shows the removal. Recover the queued work and finish. Compare the original and actual metrics, reassignment operations, and unique reassigned deliveries in the summary. A delivery transferred repeatedly counts once in the unique total.

#### E. Intervention-required recovery and termination

1. Force sickness for one assigned driver, then allow the healthy drivers to finish their original routes. Check **Intervention required**, the frozen clock, and outstanding counts. Assign the sick driver's remaining work to a returned driver and confirm. Check the shift becomes ready to resume, with the same clock, incident history, and earlier deliveries and returns still present. Resume and verify the later completion and new depot return.
2. Load a plan in which all drivers have deliveries. Force sickness for all eligible drivers and start. Verify the status explains that the current fleet has no eligible receiver. End the shift and confirm that the summary still includes those outstanding deliveries, their original owners, and the unavailable fleet.

#### F. Invalid, canceled, stale, and failed previews

1. Try to select a completed stop and a stop in service, use the source driver as receiver, or select a permanently unavailable receiver. Check the interface excludes invalid choices. For server checks, open Brave DevTools **Network**, copy an intervention preview request as `fetch`, and resubmit it to the local app with invalid delivery IDs, duplicate IDs, or an incompatible receiver. Check the error and verify the existing assignments, driver positions, and event log are intact.
2. Generate a valid preview and cancel it. Compare ownership, geometry, and the event log with the pre-preview state. Commit a valid preview, then resend the same confirm request from DevTools. Check for HTTP `409` and one set of intervention events. To check stale revisions independently, generate another preview, copy its ID and revision from the response, and make a different valid change from the paused workspace. Send the old `{previewId, revision}` to `POST /api/dispatch/simulations/{id}/interventions/confirm`. Verify HTTP `409` and that only the newer change took effect.
3. For a server-side routing error, launch the app with a controllable local routing proxy as described below. Load a road-routed plan, start, and pause while a driver is visibly mid-leg. Switch the proxy to failure mode, then preview moving that driver's en-route delivery so the revised route needs an uncached origin–destination pair. Check the routing error, the disabled confirmation, and unchanged assignments, clock, and map. Restore the proxy and retry the preview. The clock should remain paused until you resume it.

To exercise the server's routing error with the live routing provider, run this temporary proxy from a separate PowerShell terminal. It forwards requests to the configured production provider while accepting toggle requests only on loopback.

```powershell
@'
const http = require('node:http');
const https = require('node:https');
let failing = false;
http.createServer((request, response) => {
    if (request.url === '/__fail' || request.url === '/__restore') {
        failing = request.url === '/__fail';
        response.writeHead(204).end();
        return;
    }
    if (failing) {
        response.writeHead(503).end('Acceptance test routing error');
        return;
    }
    const headers = {...request.headers, host: 'api.heigit.org'};
    const upstream = https.request({hostname: 'api.heigit.org', path: request.url, method: request.method, headers}, result => {
        response.writeHead(result.statusCode, result.headers);
        result.pipe(response);
    });
    upstream.on('error', error => {
        if (response.headersSent) response.destroy(error);
        else response.writeHead(502).end('Routing provider unreachable');
    });
    request.pipe(upstream);
}).listen(9091, '127.0.0.1');
'@ | node -
```

Launch RouteForge from its usual terminal with `--routeforge.ors.base-url=http://127.0.0.1:9091` and your existing routing key. After loading the plan, open `http://127.0.0.1:9091/__fail` in a separate tab to enable the failure. Use `http://127.0.0.1:9091/__restore` to restore routing. After testing, restart RouteForge with its normal provider URL and stop the proxy with Ctrl+C.

#### G. Saved-plan preservation

1. After completing a modified shift, reopen the original plan in Planner. Compare its assignments, stop order, planned driving metrics, fleet finish, and saved timestamp with the values recorded during setup.
2. Load the plan again in Dispatch. Verify the work matches the original assignments, elapsed time is zero, and the operational history is empty.

### Phase 5.3 dynamic reoptimization

**Reoptimize** freezes an active shift and offers two modes. **Recover outstanding work** inserts deliveries from unavailable drivers and the unassigned queue while retaining healthy drivers' assignments and relative stop order. **Reoptimize remaining fleet** can move and reorder future stops. Both modes preserve deliveries in service and account for the observed positions, remaining service, and active delays. Returned drivers can take new work.

Java compares the current routes with greedy recovery and, in fleet mode, greedy assignment, directed nearest-neighbor ordering, and bounded insertion, relocation, swap, and directed 2-opt improvements. It prioritizes delivery coverage, projected fleet finish, nominal remaining driving time, then distance. Stable IDs resolve ties between candidates, and the current routes win a tie on operational metrics. The search supports the Planner limits of 20 deliveries and four drivers, with at most 16,000 evaluated candidates and eight local improvement passes. This is a heuristic search. A more extensive search could find additional improvements or reach work the bounded search cannot place.

The router reuses current leg remainders and valid cached costs. OpenRouteService batches missing directed costs in one rectangular request of at most 25 origins by 21 destinations at the supported plan size. Only the selected recommendation requests new directions, with at most 24 legs before geometry reuse. The existing provider cache setting controls response reuse. Unreachable edges remain unavailable. A matrix or selected-route failure leaves the shift paused and shows the routing error. Projections only use incidents already observed in the shift.

Approval installs the validated geometry and assignments in memory. Recommendations expire after five minutes and are invalidated by a newer preview or a revision change. The chronological log and final summary retain each approval's before-and-after projections. The summary shows actual elapsed time, driving, service and distance alongside the original plan estimates, and reports observed incident delay separately. Recovery counts use unique delivery IDs, and projected improvements only compare equivalent coverage.

### Manual Phase 5.3 acceptance in Brave

Launch with a working routing provider and `--routeforge.dispatch.development-incidents=true`. Open [Dispatch](http://127.0.0.1:8080/dispatch). Save and optimize a plan with several clustered and outlying deliveries and three assigned drivers. Record the saved assignments, original fleet metrics and saved `updatedAt` through `GET /api/plans/{id}`. Use **Incident-free** as the base preset for a single forced **Affected driver**. Reset between runs and record the seed when replaying.

1. **Sick driver and depot redispatch.** Force **Driver called in sick** for a driver with assigned stops. Start and use **Recover work**. Verify the proposed coverage increases and healthy routes retain their stop order around any inserted stops. Review the dashed routes with **Inspect on map**. Approve, check ownership and marker colors, then select **Resume**. Repeat after letting the healthy drivers finish their routes. Confirm a returned driver can recover work from the depot during **Intervention required**.
2. **Mid-shift breakdown.** Force **Vehicle breakdown**. Use a driver with a short first leg and longer later legs. Try seed `571`, or choose another seed until the breakdown follows a completed delivery and leaves outstanding stops. Pause while a healthy receiver is mid-leg. Recover work and verify the proposed line starts at the receiver's frozen position. Approve and confirm the broken vehicle, completed stops and traveled roads stay in place. Resume and check the recovered stops complete exactly once.
3. **Healthy fleet and the queue.** Start incident-free. Use the existing assignment tools to concentrate several deliveries on one driver or move a stop into the unassigned queue. Select **Reoptimize remaining fleet**, generate a recommendation and inspect the current and proposed stop order, ownership, ETAs, remaining road distance and driving time. Approve an improvement and verify the map viewport is preserved. A queue recovery should show the recovered delivery before any fleet comparison.
4. **Temporary disruptions.** Force **Flat tire** or **Road closure** on one driver. While the incident is active, choose its reoptimization action. If the first recommendation has no improvement, repeat with a more imbalanced plan or a longer affected route. Approve a recommendation affecting the disrupted driver and check their location, incident and recovery time. Resume and check the hold clears at the same virtual time. A driver already servicing a stop should finish service on the original schedule.
5. **Rejection, no improvement and failure.** Reject an improving recommendation. Check the dashed lines disappear, the clock remains frozen and routes and event history retain their prior state. Try **Recover outstanding work** with a healthy, fully assigned fleet and confirm the no-improvement state has no approval action. Use the Phase 5.2 local routing proxy to fail an uncached matrix or directions request. Check the visible routing error, unchanged work and explicit **Resume**. To verify invalidation, generate a newer preview or wait five minutes, then resend the old confirmation from Brave DevTools and check HTTP `409`.
6. **Unrecoverable shift.** Force sickness for all drivers in a plan where every driver has work. Verify the recovery preview reports unserviceable work without offering approval. End the shift and check that both the undelivered work and incomplete fleet outcome are reported.
7. **Report and saved plan.** Finish an improved shift and review the chronological approval details, manual and optimization counts, unique deliveries recovered, and separate delivery and fleet outcomes. Check that coverage changes do not show time savings. Compare the original estimates with actual elapsed time, driving, service, distance and incident delay. Reopen the original plan in Planner and verify the assignments, metrics and saved `updatedAt` still match.

### Manual Phase 6.1 acceptance in Brave

Open [Dispatch](http://127.0.0.1:8080/dispatch) in Brave and load an optimized plan with at least two assigned drivers. Use the Phase 5.3 setup for forced incidents and recovery previews.

1. Drag the map/sidebar divider and both sidebar dividers. Check that each panel retains usable space and scrolls independently. Tab to each divider, use the arrow keys and `Home` / `End`, then reload Dispatch and check that your sizes persist. Select **Reset layout** and verify that the defaults return. Narrow the browser until the map and sidebar stack, then widen it and check your desktop sizes again.
2. Start a shift and resize while the clock advances. Check that the map stays at its current center and zoom, then use **Fit map**. Expand one driver card and verify that the other cards stay compact. Check that actionable incidents appear first and that acknowledgments and assignment actions are available. Scroll back in the Event Log and confirm new entries leave your position alone. Scroll to the latest entry and confirm the log follows subsequent events.
3. Generate an improving recovery recommendation and select **Inspect on map**. Resize the workspace and check that the dashed routes and current viewport persist. Approve, resume, and verify the completed report puts the Shift Summary above a bounded map. Scroll through the full incident and event histories, and compare the planned and actual metrics, incident delay, approval details, recovered deliveries, and fleet outcome. Reset the simulation and verify that your workspace sizes return.
4. Finish an incident-free shift and check that both deliveries and fleet recovery are complete. Reset, force a driver with deliveries to become unavailable, and end the shift with work outstanding. Verify that the summary reports incomplete deliveries and the fleet recovery outcome, with the final map, drivers, and full histories available.

## Dispatch intervention API

The following paths are relative to `/api/dispatch/simulations/{simulationId}`. Use the operational `revision` from the latest snapshot after pausing. A shift waiting for intervention is already frozen.

| Method and path | Request and result |
| --- | --- |
| `POST /commands` | `PAUSE` freezes a running session. `ACKNOWLEDGE_INCIDENT` takes `incidentId` and `revision`. `END_SHIFT` takes `revision`. `RESUME` continues a paused session. The response is the updated snapshot. |
| `POST /interventions/preview` | Provide `action`, `revision`, `sourceDriverId`, `receivingDriverId`, and `deliveryIds` as applicable. The response contains the affected deliveries, driver and fleet estimates, warnings, and the preview `id`. |
| `POST /interventions/optimization` | Provide `revision` and `mode` (`RECOVER_OUTSTANDING` or `REOPTIMIZE_FLEET`) while paused or intervention is required. The response includes both projections, driver orders, warnings, and a preview `id` when the search finds an improvement. |
| `POST /interventions/confirm` | Provide `previewId` and `revision` to apply the prepared route changes and receive the new snapshot. |
| `POST /interventions/cancel` | Provide `previewId` and `revision` to discard the prepared change and receive the paused snapshot. |

Use `REASSIGN` with the delivery IDs in transfer order. Use `REASSIGN_ALL` with a source driver and an empty delivery selection to keep source order. Omit `sourceDriverId` when assigning from the queue. Use `UNASSIGN` for selected deliveries, and `REMOVE_DRIVER` with a source driver and no delivery selection. Both actions omit the receiver. Invalid command inputs return `400`. Unavailable or expired sessions return `404`. Stale revisions, consumed or superseded previews, and commands that conflict with the current lifecycle return `409`. Routing provider failures use the provider error response and leave assignments intact.

## Planner API

| Method and path | Result |
| --- | --- |
| `GET /api/plans` | `200` with saved plans ordered by most recently updated |
| `POST /api/plans` | `201` with the saved plan and a `Location` header |
| `GET /api/plans/{id}` | `200` with the plan and its saved optimization, if present |
| `PUT /api/plans/{id}` | `200` with the updated plan |
| `DELETE /api/plans/{id}` | `204` after deleting the plan and its associated records |
| `GET /api/geography/status` | `200` with backend configuration status and provider attribution |
| `GET /api/geography/addresses?q=…` | `200` with place or address candidates, or an empty array when no match is found |
| `POST /api/geography/confirm` | `200` with the selected location in the existing address format for a `{"candidateId":"…"}` request |
| `POST /api/plans/{id}/provider-optimization` | `200` with the saved plan and road geometry for a `{"routingRevision":0}` request |
| `GET /api/plans/{id}/geometry?routingRevision=…&calculatedAt=…` | `200` with road geometry for the saved proposed routes. The optional `calculatedAt` identifies the exact saved result. |
| `POST /api/plans/{id}/optimization` | `200` with a calculation using an explicitly supplied matrix for development or offline fixtures |

For nearby searches, supply `latitude` and `longitude` together and optionally set `radiusMiles` to `5`, `10`, `25`, or `50`. With coordinates and no radius the provider can prioritize nearby matches without filtering by distance. Without coordinates it uses Johnstown as a ranking preference. Candidates include `candidateId` and `location`, plus `name`, `details`, `straightLineDistanceMeters`, `kind`, and `quality` when available. Confirmation returns the same location object used by existing plans.

For `POST` and `PUT`, send `Content-Type: application/json`. A plan has one depot, 1–4 drivers, and 1–20 delivery stops. A minimal request looks like this:

```json
{
  "name": "Morning deliveries",
  "depot": {"address": "1 Depot Road"},
  "drivers": [{"name": "Drew"}],
  "stops": [{"location": {"address": "20 Elm Street"}, "label": "Front desk"}]
}
```

The backend assigns UUIDs for new plans, depots, drivers, and stops. `PUT` replaces the editable plan. Include the existing `id` for each driver or stop you want to keep, omit `id` to add an entry, and leave an entry out of its array to remove it. Array order is saved. Driver names may repeat, but duplicate destinations are rejected. The browser uses the confirmed address object from the geography endpoint for live routing. Address-only requests still work with the supplied-matrix endpoint.

Create or fetch a plan to obtain its `routingRevision`, `depotId`, and stop IDs before supplying a matrix. In this one-stop example, replace the placeholder UUIDs with the saved IDs. The numbers are test data:

```json
{
  "routingRevision": 0,
  "matrixSource": "Local test fixture",
  "matrixRetrievedAt": "2026-12-01T15:00:00Z",
  "locationIds": ["<depotId>", "<stopId>"],
  "costs": [
    [{"driveMillis": 0, "distanceMeters": 0}, {"driveMillis": 60000, "distanceMeters": 500}],
    [{"driveMillis": 120000, "distanceMeters": 850}, {"driveMillis": 0, "distanceMeters": 0}]
  ]
}
```

Rows are origins and columns are destinations, both in `locationIds` order. Supply every directed pair using nonnegative whole milliseconds and meters. `matrixRetrievedAt` is optional. The server calculates and saves the baseline and heuristic route sets with their driver assignments, ordered stop IDs, metrics, and source metadata. The response includes `proposed` and `usesBaseline` so clients can display the chosen estimate. Route durations, including `finishMillis`, are measured from Planner departure.

Edits to addresses, location data, membership, or input order advance `routingRevision` and clear `optimization`. Renames and label changes preserve it. An optimization request for an older revision returns `409`; reload the plan and submit estimates for the new inputs. Invalid input returns `400`, and a missing plan returns `404`. Errors have a `code` and human-readable `detail`; field validation errors also include an `errors` array.
