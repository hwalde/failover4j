# Releasing

1. Set the version: `mvn versions:set -DnewVersion=0.2.0 -DgenerateBackupPoms=false`. Update it in the three READMEs and
   in `failover4j-example-spring-boot/pom.xml`, which has a parent of its own.
2. Move "Unreleased" in the [changelog](CHANGELOG.md) under the new version.
3. `mvn -T 4 verify`, once also with `FAILOVER4J_LIVE=true`.
4. Commit, tag `v0.2.0`, push both.
5. `mvn -Prelease deploy` signs and uploads `failover4j`, `failover4j-spring-ai` and `failover4j-langchain4j`. It needs a
   GPG key and the server `central` in `~/.m2/settings.xml`.
6. The upload waits for you at <https://central.sonatype.com/publishing/deployments>. Check it and press *Publish*. A
   published version can never be changed or removed.

**Before the first release:** make the repository public, because the POMs link to it. Remove the note "not on Maven Central
yet" from the three READMEs and step 3.1 of `SETUP_WITH_AGENT.md`.
