This is a Kotlin Multiplatform project targeting Android, Web, Desktop (JVM).

### Build and Run Android Application

To build and run the development version of the Android app, use the run configuration from the run widget
in your IDE’s toolbar or build it directly from the terminal:
- on macOS/Linux
  ```shell
  ./gradlew :demo:assembleDebug
  ```
- on Windows
  ```shell
  .\gradlew.bat :demo:assembleDebug
  ```

### Build and Run Desktop (JVM) Application

To build and run the development version of the desktop app, use the run configuration from the run widget
in your IDE’s toolbar or run it directly from the terminal:
- on macOS/Linux
  ```shell
  ./gradlew :demo:run
  ```
- on Windows
  ```shell
  .\gradlew.bat :demo:run
  ```

### Build and Run Web Application

To build and run the development version of the web app, use the run configuration from the run widget
in your IDE's toolbar or run it directly from the terminal:
- for the Wasm target (faster, modern browsers):
  - on macOS/Linux
    ```shell
    ./gradlew :demo:wasmJsBrowserDevelopmentRun
    ```
  - on Windows
    ```shell
    .\gradlew.bat :demo:wasmJsBrowserDevelopmentRun
    ```

### Publish to Maven Local

You can find the version numbers in "ksyn/src/commonMain/kotlin/com/softsynth/ksyn/KSyn.kt".
The Gradle build reads them from there.
If you are just using KSyn then do not change these numbers.

```
./gradlew :ksyn:publishToMavenLocal
./gradlew :ksyn-compose:publishToMavenLocal
```
---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html),
[Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform/#compose-multiplatform),
[Kotlin/Wasm](https://kotl.in/wasm/)…

We would appreciate your feedback on Compose/Web and Kotlin/Wasm in the public Slack channel [#compose-web](https://slack-chats.kotlinlang.org/c/compose-web).
If you face any issues, please report them on [YouTrack](https://youtrack.jetbrains.com/newIssue?project=CMP).
