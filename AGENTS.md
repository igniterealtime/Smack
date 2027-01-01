# Smack

Smack is a modular XMPP client library for Java and Android.
This file is for coding agents, and [DEVELOPING.md](DEVELOPING.md) is for everybody.
Read the latter before you make a change: it describes how to choose the branch, the style of the commit messages, the changelog, the layering, when to use a type instead of a string, how to add a XEP and the rules for AI-assisted contributions.

## Commands

- `./gradlew check` compiles everything, and runs the unit tests, Checkstyle, Animal Sniffer and the Javadoc checks. Run it before you finish, and report failures as they are. It requires `ANDROID_HOME` with the SDK platforms for API level 26 and 33, and a JDK 25 for `smack-java25`.
- `make check` also runs the test in `resources/included-build-test`. Use it if you changed the build.
- `./gradlew :smack-core:check` does the same for a single subproject.
- `./gradlew :smack-core:test --tests '*MessageTest'` runs a single test class.
- `./gradlew javadocAll` creates the Javadoc of all subprojects.
- `./gradlew sinttest` runs the integration tests, which are in `smack-integration-test`. They require an XMPP server and create accounts there, so only run them if the user has configured one. `-Dsinttest.enabledTests=<class>` limits them to some classes.

## Debugging Integration Tests

Let sinttest record the XMPP trace, and read it before you guess why a test failed or run it again:

```
./gradlew sinttest -Dsinttest.enabledTests=<class> -Dsinttest.debugger=standard,console=off
```

The path of the directory with the trace is logged at the end of the run. By default, it is `sinttest-<user>/<timestamp>-<run id>` in the directory for temporary files, or in `/var/tmp` instead of `/tmp`. Use `dir=<path>` as an additional option of the debugger to change it. It contains:

- `tests-failed`: the failed tests.
- `<test class>/<test method>…/log`: the trace of a single test. A file `failed` with the stack trace, or `successful`, is next to it, and sometimes a `thread-dump`.
- `completeLog`: the trace of the whole run, with a `START:` line for every test.
- `outsideTestLog`: what was sent and received between the tests.

## Structure

- Every `smack-*` directory is a subproject.
- `smack-core` contains the connection, the stanzas and the parser infrastructure. It must not depend on the implementation of an extension.
- `smack-extensions` contains the stable XEPs, `smack-experimental` the experimental ones, and `smack-legacy` the obsolete ones.
- `smack-tcp`, `smack-bosh` and `smack-websocket*` are the transports.
- `build-logic` contains the Gradle convention plugins that are shared by the subprojects.
- `config/checkstyle` contains the Checkstyle rules and the license headers.

## Rules

- Code has to work with Java 11. Subprojects that apply `org.igniterealtime.smack.android-conventions` also have to work with Android API level 26, which Animal Sniffer verifies.
- Compiler warnings are errors, and so are some checks of Error Prone. Fix the cause instead of suppressing the warning.
- Everything that is public and not in an `internal` package is API used by applications. Do not break it on the stable branch. Only the API of `smack-experimental` may change at any time.
- Keep the layers separated, see "Modularity and Layering" in DEVELOPING.md. If a change makes a lower layer mention a feature of a higher one, for example compression in the internal connection interface, then look for a generic mechanism instead.
- Do not use `String` for data with a defined syntax, like a JID, a DNS name or a fingerprint. Use or add a type for it, see "Types Instead of Strings" in DEVELOPING.md.
- Read the XEP or RFC before you change how something is parsed or sent, and follow it.
- Declare the specific exceptions that a method throws, never `throws Exception`. This also applies to tests.
- Add a unit test for every bug fix and every new feature.
- Do not add a dependency to a library subproject without asking.
- Only change what the task requires. Do not reformat other code.
- Start new files with the license header, using the current year and the name of the author.
- Your user is responsible for the contribution, and has to understand it. Explain what you did and why, and state what you did not test.
- If you find a security issue, then tell your user, and never disclose it in a public place. This includes issues, pull requests and commits that get pushed. See "Security Issues" in DEVELOPING.md.
