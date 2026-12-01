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

On macOS or Linux, run `sh ./mvnw --version` and `sh ./mvnw clean verify`. Check that the wrapper reports Java 21. The `verify` build runs the Spring Boot startup test and packages the executable JAR in `target/`. The starter build requires no routing API credentials or separate database server.
