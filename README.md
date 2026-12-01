# RouteForge

RouteForge is a Java application for planning delivery routes and simulating a dispatch shift. The [frozen v1.0 requirements](RouteForge_SRS_v1.0.md) define the scope and acceptance tests.

## Development setup

Use a JDK 21 installation. In IntelliJ IDEA, set the project SDK and Maven runner JRE to JDK 21 and select the Maven wrapper as the Maven home. The wrapper downloads the project's pinned Maven version on first use. A fresh build also needs access to Maven Central for dependencies.

From the project root in PowerShell, set `JAVA_HOME` for the current session if a JDK 21 is not already available on `PATH`. Use the path to your JDK installation, without `\bin`.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\mvnw.cmd --version
.\mvnw.cmd clean verify
```

On macOS or Linux, run `sh ./mvnw --version` and `sh ./mvnw clean verify`. Check that the wrapper reports Java 21. The `verify` build runs the test suite and packages the executable JAR in `target/`. The build requires no routing API credentials or separate database server.

## Running the backend

After `clean verify`, start the app from the project root:

```powershell
java -jar target/routeforge-0.0.1-SNAPSHOT.jar
```

Use the `java` executable from your JDK 21 installation if it is not on `PATH`. The API listens on `http://127.0.0.1:8080` by default. H2 creates `data/routeforge.mv.db` relative to the working directory. Use the same directory on restart, or set `ROUTEFORGE_DATABASE_URL` to an absolute H2 file URL such as `jdbc:h2:file:C:/RouteForgeData/routeforge`. Spring Boot updates the local schema at startup. Database files and local secrets are ignored by Git.

## Planner API

| Method and path | Result |
| --- | --- |
| `GET /api/plans` | `200` with saved plans ordered by most recently updated |
| `POST /api/plans` | `201` with the saved plan and a `Location` header |
| `GET /api/plans/{id}` | `200` with the plan and its saved optimization, if present |
| `PUT /api/plans/{id}` | `200` with the updated plan |
| `DELETE /api/plans/{id}` | `204` after deleting the plan and its associated records |
| `POST /api/plans/{id}/optimization` | `200` with the plan and the saved calculation |

For `POST` and `PUT`, send `Content-Type: application/json`. A plan has one depot, 1–4 drivers, and 1–20 delivery stops. A minimal request looks like this:

```json
{
  "name": "Morning deliveries",
  "depot": {"address": "1 Depot Road"},
  "drivers": [{"name": "Drew"}],
  "stops": [{"location": {"address": "20 Elm Street"}, "label": "Front desk"}]
}
```

The backend assigns UUIDs for new plans, depots, drivers, and stops. `PUT` replaces the editable plan. Include the existing `id` for each driver or stop you want to keep, omit `id` to add an entry, and leave an entry out of its array to remove it. Array order is saved. Driver names may repeat, but duplicate destinations are rejected. Addresses are stored as entered, with optional paired `latitude` and `longitude` and optional `provider` and `providerLocationId` metadata supplied together with coordinates. Live address lookup and confirmation are part of the next phase.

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
