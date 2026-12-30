# Releasing

Released are `failover4j`, `failover4j-spring-ai`, `failover4j-langchain4j` and their parent POM `failover4j-project`. Tests
and examples stay here. The upload runs on your own machine, like the one of OpenRouter4J. CI only builds, so pushing a tag
releases nothing.

## Once per machine

- JDK 21 or 25: `export JAVA_HOME=$(/usr/libexec/java_home -v 25)`
- a GPG key whose public half is on a key server (`gpg --list-secret-keys`)
- the server `central` with a token from <https://central.sonatype.com/account> in `~/.m2/settings.xml`

## Before the first release (0.1.0)

The version is already set, so of step 1 below only `project.build.outputTimestamp` is left. In addition:

1. Make the repository public, because the POMs and the READMEs link to it:
   `gh repo edit hwalde/failover4j --visibility public --accept-visibility-change-consequences`.
   The history, the issues and the logs of the CI become public with it.
2. Remove the note "not on Maven Central yet" (the block that starts with `>` above the dependency) from `README.md`,
   `README.de.md` and `README.zh-CN.md`, and the sentence "If Maven cannot find version 0.1.0 …" from step 3.1 of
   `SETUP_WITH_AGENT.md`.

## Every release

1. Set the version, here 0.2.0: `mvn versions:set -DnewVersion=0.2.0 -DgenerateBackupPoms=false`. Then by hand, because
   Maven does not reach them: the three READMEs (the dependency and "It is version …"), `SETUP_WITH_AGENT.md`, and
   `failover4j-example-spring-boot/pom.xml`, which has a parent of its own.
   Find what is left with `git grep -n "0\.1\.0"`. Set `project.build.outputTimestamp` in `pom.xml` to today.
2. In the [changelog](CHANGELOG.md) turn "Unreleased" into `## 0.2.0 - 2027-01-31`, with a new, empty "Unreleased" above.
3. Test: `mvn clean verify`, once also with `FAILOVER4J_LIVE=true` (needs `OPENROUTER_API_KEY`, costs about a cent).
4. Rehearse the upload. This signs everything and builds the bundle, but sends nothing:

   ```bash
   mvn clean deploy -Prelease -DskipTests -DskipPublishing=true
   unzip -l target/central-publishing/central-bundle.zip
   ```

   It has to contain the four artifacts from above, and an `.asc` next to every `.pom` and `.jar`.
5. Commit and push. Wait until CI is green.
6. Upload: `mvn clean deploy -Prelease`.
7. The upload waits for you at <https://central.sonatype.com/publishing/deployments>. Check it and press *Publish*. **From here
   on there is no way back: a published version can never be changed or removed.** Until then *Drop* throws it away.
8. After about half an hour it is there: <https://repo1.maven.org/maven2/de/entwicklertraining/failover4j/>.
9. Tag what you have published, and only now:

   ```bash
   git tag v0.2.0 && git push origin v0.2.0
   gh release create v0.2.0 --title "Failover4J 0.2.0" --notes "See CHANGELOG.md"
   ```

If you have installed the same version locally before (`mvn install`), Maven keeps using that copy. Remove it to test the
real one: `rm -r ~/.m2/repository/de/entwicklertraining/failover4j*`.
