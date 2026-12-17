# AGENTS.md - jUPnP Development Guide

## Purpose and Instruction Scope

These instructions apply throughout the repository unless a more specific `AGENTS.md` applies to the files being changed.

Before modifying code, inspect the surrounding implementation, existing tests, and applicable documentation.
Follow the established patterns unless there is a concrete reason to deviate.

## Repository Overview

jUPnP is a UPnP/DLNA library for Java, forked from Cling.
It is not a standalone product: applications such as openHAB embed it as a plain Java library, as JPMS modules, as OSGi bundles, or in an Android app.
A change therefore has to work in all these environments, and for applications that are not part of this repository.

| Path                                             | Contents                                                                   | Java | Android |
| ------------------------------------------------ | -------------------------------------------------------------------------- | ---- | ------- |
| `bundles/org.jupnp`                              | Core: device model, registry, control point, SSDP/SOAP/GENA, transport SPI | 11   | Yes     |
| `bundles/org.jupnp.support`                      | UPnP AV, DLNA, IGD and other service support                               | 11   | Yes     |
| `bundles/org.jupnp.android`                      | Android service, configuration and router                                  | 11   | Yes     |
| `bundles/org.jupnp.transport.javax.servlet`      | Generic `javax.servlet` transport support                                  | 11   | Yes     |
| `bundles/org.jupnp.transport.jetty9`             | Jetty 9.4 transport, also used on Android                                  | 11   | Yes     |
| `bundles/org.jupnp.transport.jetty12`            | Jetty 12 transport without servlets                                        | 17   | No      |
| `bundles/org.jupnp.transport.jakarta.servlet`    | Generic `jakarta.servlet` transport support                                | 17   | No      |
| `bundles/org.jupnp.transport.javax.httpservice`  | Bridge to the classic OSGi `HttpService`                                   | 11   | No      |
| `bundles/org.jupnp.transport.jakarta.whiteboard` | Bridge to the OSGi Jakarta HTTP Whiteboard                                 | 17   | No      |
| `bundles/org.jupnp.osgi`                         | OSGi UPnP Device Service support                                           | 11   | No      |
| `bom/`                                           | BOMs, `bom/jupnp` is the published one                                     |      |         |
| `itests/`                                        | OSGi and JPMS integration tests                                            |      |         |
| `tools/org.jupnp.tool`                           | Command line tool                                                          | 17   | No      |
| `website/`                                       | Documentation published on <https://www.jupnp.org>                         |      |         |

### References

Inspect the relevant document rather than relying on remembered or inferred conventions.

- Build instructions: `README.md`
- Contribution and maintenance release guidelines: `CONTRIBUTING.md`
- Reporting vulnerabilities: `SECURITY.md`
- User documentation: `website/docs/`

## Library Design

### Scope

- Make the smallest coherent change that solves the problem and avoid unrelated refactoring or cleanup.
- Keep jUPnP lean: consider whether a feature can be implemented on top of jUPnP instead of in it.
- Reuse existing utilities and extension points instead of introducing parallel ones.
- Verify assumptions about UPnP, SSDP, SOAP and GENA against the UPnP specifications rather than relying on memory.

### Public API and Compatibility

- All `org.jupnp.*` packages are exported to OSGi and JPMS consumers, so every `public` type is API, as are the `protected` members of classes that can be extended.
  Absence of usages in this repository does not mean that something is unused.
- Use the narrowest visibility possible for new code and do not make something `public` only for a test.
- Preserve source, binary and behavioral compatibility unless the change intentionally breaks it.
  Describe intentional breaking changes and the required migration in the pull request and the documentation.
- Applications implement and extend types such as `UpnpServiceConfiguration`, `RegistryListener`, `DefaultUpnpServiceConfiguration` and `RouterImpl`.
  Add new interface methods as `default` methods that preserve the existing behavior.
- Make new behavior configurable through `UpnpServiceConfiguration` or the configuration of a transport, with a safe default, rather than through new system properties.
  Check whether `OSGiUpnpServiceConfiguration` and `AndroidUpnpServiceConfiguration` need the option too.

### Being a Good Guest

- Do not change JVM-wide state, exit the JVM, write to the console, or configure logging from library code.
- Use the executors of the `UpnpServiceConfiguration` instead of creating threads where possible.
  Name other threads, make them daemon threads, and stop them on shutdown.
- Release sockets, threads and listeners on shutdown, also when startup failed halfway.
  Applications start and stop jUPnP repeatedly in one JVM, for example when the network changes.
- Do not call listeners, executors or other application code while holding a lock.
- Report failures to the application with the existing callbacks and exceptions, do not only log them.

### Dependencies

- Core only depends on the SLF4J API, the OSGi APIs are optional.
  Do not add Jetty, servlet or other dependencies to core, each dependency becomes one of every application.
- Never depend on an SLF4J provider outside of tests and `tools/`.
- Keep HTTP implementations in the `org.jupnp.transport.*` bundles, behind the SPI in `org.jupnp.transport.spi`.
- Transports are discovered with `ServiceLoader` (`META-INF/services`) in plain Java and with Declarative Services in OSGi.
  Keep both working when changing how a transport is created.

### Parallel Implementations

Check whether a change to one of these also applies to its counterpart:

- The Jetty 9 and Jetty 12 transports
- The `javax.servlet` and `jakarta.servlet` bundles
- The DOM, SAX and `Recovering*` descriptor binders in `org.jupnp.binding.xml`
- `DefaultUpnpServiceConfiguration`, `OSGiUpnpServiceConfiguration` and `AndroidUpnpServiceConfiguration`

## Java and Android Compatibility

### Java Version

- **Target:** Java 11, except for the bundles that require Java 17 in the table above.
- Java 11 bundles can't use records, text blocks, switch expressions, pattern matching, or APIs added after Java 11.
- The Java 17 modules are only part of the build when it runs on Java 17 or newer.

### Android

jUPnP 4.x supports Android 8.0 (API level 26) and newer.
This applies to the bundles marked in the table above.

Compiling for Java 11 does **not** guarantee this: Android added many Java 9 to 11 APIs much later.
Nothing in the build detects the difference, the code fails with a `NoSuchMethodError` or `NoClassDefFoundError` on the device.

- Before using a JDK class or method that the bundle does not use yet, check "Added in API level" in the [Android API reference](https://developer.android.com/reference/packages).
  Check the exact overload, because overloads of a method can have different API levels.
- An API newer than level 26 can only be used when D8 backports it by default.
  Do not rely on core library desugaring, which applications have to enable themselves.
- Add a short comment when an older API is used for Android, otherwise it is likely to be modernized again.

Backported by D8, so these can be used: `List.of`, `Set.of`, `Map.of` and their `copyOf`, `Objects.requireNonNullElse`, `Optional.isEmpty`, `Predicate.not`, and `String.isBlank`, `strip` and `repeat`.

| Not available on API level 26                                                                                                               | Use instead                                 |
| ------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------- |
| `URLEncoder.encode` and `URLDecoder.decode` with a `Charset`                                                                                | The overloads with the name of the charset  |
| `Matcher.appendReplacement` and `appendTail` with a `StringBuilder`                                                                         | The overloads with a `StringBuffer`         |
| `InputStream.readAllBytes`                                                                                                                  | `org.jupnp.util.io.IO.readAllBytes`         |
| `InputStream.transferTo`                                                                                                                    | A loop with a buffer                        |
| `Field.canAccess`                                                                                                                           | `org.jupnp.util.Reflections.canAccessField` |
| `String.lines`, `ProcessHandle`, `StackWalker`                                                                                              | Java 8 APIs                                 |
| `java.net.http`, `com.sun.net.httpserver`, `java.lang.management`, `javax.naming`, `javax.imageio`, and most of `java.awt` and `java.beans` | Keep out of code that is used on Android    |

Android also behaves differently at runtime:

- The XML factories and parsers do not support many of the features and attributes that the JDK supports.
  Handle the exceptions for unsupported options, without weakening the protection where they are supported.
- R8 removes and renames classes and members that are only used with reflection.
  Avoid looking them up by name, or add a rule to `proguard-rules.pro` of `org.jupnp.support` for the classes of that bundle, and of `org.jupnp.android` for all others.
- `AndroidUpnpServiceImpl` starts jUPnP on the main thread, where Android does not allow network I/O such as connecting, sending or resolving host names.
- `org.jupnp.android` is compiled with the API of Android 4.1 (`android.version` in the root `pom.xml`), so newer Android APIs are not available to it.

State in the pull request when a change that affects Android was not tested on a device or emulator.

## Network Input and Security

Everything received from the network is untrusted: datagrams, HTTP messages, descriptors, events, and the URLs in them.

- Parse XML with the existing parsers, or use `XmlParserSecurity` and its rejecting entity resolver.
- Bound everything a remote peer controls, such as sizes, counts, nesting depth, queues and waiting time.
  Do not remove or raise existing limits without a reason.
- Do not connect to URLs or resolve host names from received messages without the existing checks.
- Bound and sanitize received text before adding it to logs and exception messages, for example with `ModelUtil.toDiagnosticString`.
- Report vulnerabilities as described in `SECURITY.md`.
  Do not disclose an unpublished vulnerability in issues, pull requests, commit messages, code comments or tests.

Many devices do not comply with the UPnP specifications, and applications depend on jUPnP accepting them:

- Do not make parsing or validation stricter without considering which devices are no longer found or usable.
- Ignore an invalid optional value rather than rejecting the complete device.
- Document a workaround with a `TODO: UPNP VIOLATION:` comment which names the device, and keep existing ones.
- Report violations with `SpecificationViolationReporter`, so applications can disable these messages.
- Send messages that comply with the specifications, unless a workaround requires otherwise.

## Coding Conventions

### Logging

- Use parameterized SLF4J logging instead of string concatenation.
- Devices that disappear, time out or send invalid data are normal.
  Do not log this at `warn` or `error` for each message, a single device must not be able to flood the log of an application.

### Documentation and Comments

- Document the contract of public API with Javadoc, including `null`, threading and failure behavior.
  Null annotations are not used.
- The build fails on Javadoc warnings.
- Explain non-obvious intent, protocol behavior and compatibility requirements in comments, do not restate the code.
- Preserve existing `@author` tags.
  Only use the real name of a human contributor in new ones, not of an AI tool, and do not guess it.

### Formatting

- Run `./mvnw spotless:apply` to format Java code and sort POM files.
  Spotless only runs on Java 17 or newer.
- New Java files require the license header in `licenses/cddl/header.txt`, add it with `./mvnw license:format`.
- Use one sentence per line in the Markdown files of the website.

## Testing and Validation

Behavioral changes require tests that fail without the change.

- Use JUnit 5.
  There is no mocking library, use the classes in `org.jupnp.mock` or small hand-written implementations.
- Tests run on slow build machines, and on Linux, macOS and Windows.
  Synchronize on events instead of sleeping, and bound waiting with a timeout.
- Do not depend on the network configuration of the host or on devices in its network, and use ephemeral ports.
- **The tests in `bundles/org.jupnp` only run when a class in `org.jupnp.suite` selects their package.**
  Add new packages to a suite, and check that the new tests are listed in the build output.
- Use the integration tests in `itests/` for OSGi wiring, Declarative Services and JPMS.

Useful commands, run from the repository root:

```bash
# Run specific tests
./mvnw test -pl :org.jupnp -am -Dtest=URIUtilTest -Dsurefire.failIfNoSpecifiedTests=false

# Build and test a bundle and the modules it depends on
./mvnw clean verify -pl :org.jupnp.transport.jetty9 -am

# Full build, including the integration tests
./mvnw clean verify

# Update the runbundles of the integration tests after changing dependencies
./mvnw clean install -DwithResolver

# Build the website
cd website && yarn install --immutable && yarn build
```

Use Java 17 or newer to build all modules.
CI builds with Java 11 and newer versions, and fails when the build changes files in the repository.

### Changing Modules and Dependencies

- Manage versions in the root `pom.xml`.
- Check the BOMs in `bom/`, the `bnd.bnd` files and the `*.bndrun` files in `itests/` when changing dependencies.
- Add a new published bundle to `bundles/pom.xml` and `bom/jupnp/pom.xml`.

### Documentation

- Update `website/docs/` when changing features, configuration or requirements.
- Only change `website/versioned_docs/` to correct the documentation of that released version.

### Before Considering a Change Complete

1. Review the complete diff and remove unrelated changes.
1. Run Spotless and the relevant tests.
1. Check the impact on public API, OSGi, JPMS and Android.
1. Check the parallel implementations and the documentation.
1. Only claim that a test, build or check passed when it actually ran successfully, and mention what was not verified.

## Commits and Pull Requests

- Follow `CONTRIBUTING.md` and `.github/pull_request_template.md`.
- Always target `main`, maintainers cherry-pick fixes to maintenance branches.
- Use a short, capitalized, imperative commit summary of at most 50 characters.
- Include tests and documentation in the same commit as the change.
- Sign off commits with the real name and email address of the contributor, for example with `git commit -s`.
  Do not use an AI identity and do not guess the identity of the contributor.
- Keep the title and description of a pull request consistent with its current diff.
