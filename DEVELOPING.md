# Building Smack

## Linux

Building Smack is as simple as

```
git clone git@github.com:igniterealtime/Smack.git
cd Smack
gradle assemble
```

## Mac

Smack requires a case-sensitive file system in order to build. Unfortunately, the macOS operating system is case-insensitive by default.
To get around this, you can create a case-sensitive disk image to work from.

1. Launch Disk Utility (Applications > Utilities)
2. Click the +, or go to Edit > Add APFS Volume
3. Give it a name, e.g. "Smack"
4. Change the format to "APFS (Case-sensitive)"
5. Click Add

It'll auto-mount into /Volumes, e.g. /Volumes/Smack

```bash
cd /Volumes/Smack
git clone git@github.com:igniterealtime/Smack.git
cd Smack
gradle assemble
```

## Windows

Smack requires a case-sensitive file system in order to build. Unfortunately, Windows NTFS is case-insensitive by default.
To get around this, you can set specific folders as case-sensitive (requires Windows 10 v1803 or higher).

In an Administrator console:

```batch
fsutil.exe file SetCaseSensitiveInfo C:\git\Smack enable
cd \git\Smack
git clone git@github.com:igniterealtime/Smack.git
cd Smack
gradle assemble
```

# Using Smack as an Included Build

Another Gradle build can use a checkout of Smack instead of the published artifacts.
Add the checkout as [included build](https://docs.gradle.org/current/userguide/composite_builds.html) to its `settings.gradle`:

```groovy
includeBuild('/path/to/smack')
```

Gradle then replaces all `org.igniterealtime.smack` dependencies with the projects of the checkout, and ignores the requested version.

- Smack is compiled by the Gradle version and the JDK of the including build, and compiler warnings are errors. A JDK which is newer than the ones used by Smack's CI may therefore fail to compile Smack.
- `smack-java25` requires a JDK 25, and the `smack-android*` projects require `ANDROID_HOME`, but only if they are used.
- The configuration cache is supported. However, some dependencies of Smack are version ranges, hence Gradle discards the cache entry when the resolved versions expire, which is after 24 hours by default.

An example is in `resources/included-build-test`.

# Choosing the Branch

Consider whether your change should go into `master` or into the stable branch before you start, and base your work on that branch.
The stable branch is the branch with the highest version number, for example `4.5`.

- **Stable branch**: bug fixes, and other changes with a low risk, that do not break the API.
- **`master`**: everything else, for example new features, changes that break the API, new dependencies, and fixes for code that only exists on `master`.

The stable branch is regularly merged into `master`.
Therefore, open only one pull request, and select the branch as its base on GitHub, which proposes `master` by default.
If you are not sure, then use `master`, and mention in the pull request that the change may also be suitable for the stable branch.

# Commit Messages

```
[core] Reset the reply timeout when reconnecting

Describe the problem first: what happens without this change, and under
which circumstances. Then describe how the change solves it, and why it
was solved this way, unless this is obvious.

Fixes SMACK-123.
```

- Start the subject with the affected component in brackets. This is usually the name of the subproject without `smack-`, for example `[core]` or `[tcp]`, or the feature, for example `[muc]` or `[caps]`. Use `[sinttest]` for the integration tests, and `[build-logic]` or `[build]` for the build. `git log --oneline -- <path>` shows what others used.
- Write the subject in the imperative mood, start it with a capital letter, and omit the period at its end.
- Aim for a subject of at most 50 characters, and do not exceed 72. Wrap the body at 72 characters.
- Separate the subject from the body by an empty line. The body may be omitted if the subject says everything.
- Explain the *why*. The diff already shows what was changed.
- Mention the Jira issue at the end of the body, for example `Fixes SMACK-123.`, and not in the subject.
- Name the section if the change is based on a specification, for example `XEP-0198 § 5`.
- Give credit with trailers like `Reported-by:` or `Co-authored-by:`.

Every commit should contain one logical change, and has to compile and pass the tests on its own.
Do not mix changes of the behavior with refactoring or formatting.
Squash corrections of your own commits, for example after a review, into the commits they belong to.

# AI-Assisted Contributions

You may use AI tools for your contribution, but it is *your* contribution, and you are responsible for it.

- Review everything that you submit. You have to understand it, and be able to explain and defend it in the review.
- Verify that a bug is real, and that your change fixes it, ideally with a test. State what you could not test.
- You may disclose the usage of AI in the pull request.

Contributions whose author can not answer questions about them may be closed without a detailed review.

# Security Issues

Report security issues to [security@igniterealtime.org](mailto:security@igniterealtime.org).
Do not open a public issue, forum thread or pull request for them, and do not discuss them in the public chat room.

# Changelog

Do not edit `CHANGELOG.md` directly.
Instead, add a changelog fragment to `CHANGELOG.d` if your change is relevant for the users of Smack, as described in [CHANGELOG.d/README.md](CHANGELOG.d/README.md).
The fragments are collected into `CHANGELOG.md` by [towncrier](https://towncrier.readthedocs.io) when a release is made.

# IDE Config

### Eclipse

Import IDE settings from `./resources/eclipse/` to configure proper ordering of imports and correct formatting that should pass the CheckStyle rules.

### IntelliJ IDEA

Import Java Code Style settings from `./resources/intellij/smack_formatter.xml` to configure import optimisation and code formatting to pass the CheckStyle rules when building or submitting PRs.

_We've noticed, at time of writing, that IntelliJ often requires a restart when applying new rules - no amount of OK/Apply will do the trick._

# Adding Support for a XEP

- Choose the subproject: `smack-extensions`, or `smack-experimental` if the XEP is experimental or its API is likely to change.
- Use a package below `org.jivesoftware.smackx` that is named after the short name of the XEP.
- Register the providers in the `*.providers` file of the subproject, and managers that have to be initialized at startup in its `*.xml` file. Both are in `src/main/resources`.
- Add the XEP to `resources/smack.doap`, with the subproject as note and the version of the XEP that you implemented. Also update the version there if you adapt the code to a newer version of a XEP.
- Add unit tests, ideally with the examples of the XEP, and an integration test if the feature involves the server or another client.
- Add a changelog fragment, see above.

# Modularity and Layering

Smack is modular: applications only use the subprojects they need, and an extension or a transport can be replaced or left out.
This only works if the layers stay separated, so please avoid layering violations.

- Dependencies point in one direction: extensions and transports depend on `smack-core`, but `smack-core` must not know a particular extension or transport.
- A lower layer offers a generic mechanism, and does not know the feature that uses it. Name and document the mechanism after what it does, and not after its first user.
- A feature asks for the capability it needs, and not for the implementation that happens to provide it.
- If a feature needs something from a lower layer, then add a generic hook there instead of a special case for this feature.

For example, stream compression in the modular connection is a filter for the data that is sent and received.
The compression module adds it with `ModularXmppClientToServerConnectionInternal.addXmppInputOutputFilter()`.
If it has to know whether compression is possible with the active transport, then the internal connection interface should tell whether the transport *supports filters*, and not whether it *supports compression*.
The transport then does not need to know that compression exists, and any other filter can use the same method.

There is older code in Smack that does not follow these rules. Do not take it as an example.

# Types Instead of Strings

Data with a defined syntax or meaning gets its own type, even if it can be represented as a string.
For example, use `Jid` of jXMPP for XMPP addresses, `DnsName` and `DnsLabel` of MiniDNS for DNS names, and `OpenPgpFingerprint` for the fingerprints of OpenPGP keys.
The compiler then finds swapped arguments, the syntax is only checked in one place, and everybody who gets such an object knows that it is valid.

- Use `String` for free text, like the body of a message, and for input that was not parsed yet. Parse the input as early as possible, for example in the `ExtensionElementProvider`, and use the type from there on.
- Look for an existing type first. Do not use one of a library that is only needed by a particular implementation, as otherwise the API requires this library, too.
- The type is immutable, and its factory method, for example `from(String)`, refuses invalid data.
- `toString()` returns the canonical representation, and `equals()` and `hashCode()` are consistent with it. Two different things are not equal, even if they have the same string representation, for example the fingerprints of different versions of OpenPGP keys.
- The type is `Serializable` if it is used in stanzas or extension elements, and `Comparable` if it has an order.
- If there may be further formats in the future, then use an abstract supertype with a subclass for each format, like `OpenPgpFingerprint` and `OpenPgpV4Fingerprint`. Use the supertype where the format does not matter, and the subclass where a specification requires a particular format.

There is older code in Smack that uses strings for such data. Do not take it as an example.

# Smack Providers

Providers are responsible for parsing the XMPP XML stream into new Java objects.

## Provider Design

Assume you want to parse the following stanza extension element

```xml
<myExtension attrFoo='fourthyTwo'>
  <myElement>Foo is greater then Bar</myElement>
  <myInfo alpha='true' delta='-1337'/>
</myExtension>
```

then the related provider would look like this

```java
public MyExtension parse(XmlPullParser parser, int initialDepth) {
  MyElement myElement = null;
  MyInfo myInfo = null;
  String attrFoo = parser.getAttributeValue("", "attrFoo");

  // Main parsing loop, use a loop label instead of "boolean done"
  outerloop: while(true) {
    // Make sure to have already parse all attributes of the outermost element,
    // i.e. 'attrFoo' of 'myExtension' in this example. Then advance the parser
    XmlPullParser.Event event = parser.next();

    // Use switch/case of int instead of a if/else-if cascade
    switch (event) {
    case START_ELEMENT:
      // Determine the name of the element which start tag we are seeing
      String name = parser.getName();
      // We can use switch/case of Strings since Java7, make use of its advantages
      // and collect the values of the sub elements. If the sub elements are more
      // complex then those of this example, consider creating extra *private static*
      // parsing methods for them.
      switch(name) {
      case "myElement":
        // You should only use XmlPullParser.nextText() when the element is
        // required to have a text.
        myElement = new MyElement(parser.nextText());
        break;
      case "myInfo";
        // Use ParserUtils to parse Java primitives
        boolenan alpha = ParserUtils.getBooleanAttribute(parser, "alpha");
        int delta = ParserUtils.getIntegerAttribute(parser, "delta");
        myInfo = new MyInfo(alpha, delta);
        break;
      }
      break;
    case END_ELEMENT:
      // The abort condition with the break labeled loop statement
      if (parser.getDepth() == initialDepth) {
        break outerloop;
      }
      break;
    default:
      // Catch all for incomplete switch (MissingCasesInEnumSwitch) statement.
      break;
    }
  }

  // Create the actual class at the very end, design the classes as immutable as possible
  return new MyExtension(attrFoo, myElement, myInfo);
}
```

## Common Pitfalls

Use a `long` instead of `int` when the XML schema says `xs:unsignedInt`, because Java's `int` range is to small for this XML numeric data type.

# Stanzas
## General Rules

All classes which subclass `TopLevelStreamElement` and `ExtensionElement` must either

1. be immutable (and ideally provide a Builder)
2. implement `TypedCloneable`

and must be `Serializable`.
The reason that it must be either 1. or 2. is that it makes no sense to clone an inmutable instance.
The preferred option is 1.

Note that there is legacy code in Smack which does not follow these rules. Patches are welcome.

## ExtensionElement

Extension elements are XML elements that are used in various parts and levels of stanzas.

## The static `from(Stanza)` Method

Every ExtensionElement class must have a static `from()` method that retrieves that extension for a given Stanza (if any).

Sample Code

```java
public static RSMSet from(Stanza) {
  return packet.getExtension(ELEMENT, NAMESPACE);
}
```

Sometimes certain ExtensionElement's are only found in one stanza type, in that case, specify the parameter type. For example `public static CarbonExtension getFrom(Message)`.
