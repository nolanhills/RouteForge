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
2. Choose **Start**. The virtual clock starts at `00:00:00`. Choose 1×, 5×, 10×, 30×, or 60× to control elapsed simulation time. Pause freezes the clock and drivers, and Resume continues from the same point. Reset restores the loaded assignments, places drivers at the depot, clears the log, and sets the speed to 1×.
3. Use driver cards, fleet delivery progress, and the event log to follow the shift. Each delivery completes after three simulated minutes of service. The shift summary appears after the last driver returns to the depot.

Java runs the simulation from an immutable copy of the proposed assignments and applies elapsed time when the browser requests state. Each run shares one virtual clock across all drivers and uses a deterministic event order. The browser renders Java's positions on Leaflet and preserves the map view during state updates. A tab can hold its own run. Runs are kept in memory, released when leaving Dispatch, and expire after 30 minutes without requests if cleanup on exit fails.

Dispatch uses the routing provider at load time to prepare road geometry. The saved plan stores aggregate travel estimates for each driver. When the original per-leg matrix costs are available in memory, Dispatch can use them. Otherwise it apportions those saved totals according to the directions provider's leg estimates. This preserves the planned driving and distance totals while estimating when each driver reaches intermediate stops. No routing requests are made as the clock advances. All displayed movement, service, and shift outcomes are simulated. Phase 4 runs the saved assignments without disruptions.

### Manual Phase 4 verification

1. In Planner, create **Pittsburgh lunch deliveries** with one driver. Search for **Whole Foods Market, East Liberty, Pittsburgh** as the depot. Add **Bakery Square, Pittsburgh**, **Carnegie Library of Pittsburgh, East Liberty**, and **The Frick Pittsburgh** as stops. Confirm each intended location, optimize, and record the proposed stop order, distance, and latest finish.
2. Load the plan in Dispatch and compare the route color and stop order to Planner. Start at 1× or 5×. Zoom in and pan to check that the driver follows the road bends. Leave the viewport panned for several updates, then use **Fit map** to show the routes again.
3. Pause during a driving leg and check that the clock and marker hold. Select 10×, resume, and check that movement accelerates. Reset while paused or running. Check that all progress and log entries clear and that the speed returns to 1×.
4. Start again and use 30× or 60× to observe service, delivery completion, the depot return, and the final shift summary. The log should show three simulated minutes between arrival and completion at each stop. Fleet delivery progress can reach 100% before the final depot return. Check the summary's completed deliveries, elapsed time, drive time, service time, and distance against the plan and event log.
5. Save and optimize a separate Pittsburgh plan with two or more drivers and multiple stops. Load it in Dispatch and verify that assigned drivers move under the same clock and may arrive, service, or return independently. To check an unassigned driver, use a separate plan with more drivers than deliveries. The unassigned driver should remain at the depot and finish with zero deliveries.
6. Return to Planner and reopen the original **Pittsburgh lunch deliveries** plan. Compare its assignments, estimates, and save timestamp with the values recorded before Dispatch. Reopen Dispatch and load the plan again to check that it starts as a fresh run.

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
