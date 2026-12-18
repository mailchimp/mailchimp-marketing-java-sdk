#!/usr/bin/env bash
# Build the SDK, publish it to a local Maven repository the way the release
# publishes it to Maven Central, have this separate Gradle project depend on
# that exact version, and run the integration tests against the live API.
#
# Required environment variables:
#   MAILCHIMP_MARKETING_INTEGRATION_TEST_TOKEN  API token for the test account
#   MAILCHIMP_MARKETING_INTEGRATION_TEST_EMAIL  An address on a real domain; tests add +tags to it
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(dirname "$here")"
repo="$here/build/m2"

: "${MAILCHIMP_MARKETING_INTEGRATION_TEST_TOKEN:?MAILCHIMP_MARKETING_INTEGRATION_TEST_TOKEN must be set}"
: "${MAILCHIMP_MARKETING_INTEGRATION_TEST_EMAIL:?MAILCHIMP_MARKETING_INTEGRATION_TEST_EMAIL must be set}"

rm -rf "$here/build" "$here/.gradle"

# Publish to a Maven repository inside integration/build instead of
# ~/.m2/repository. Signing needs the release keys, so skip-signing.gradle
# turns it off; the jar, sources, javadoc and POM are the ones the release
# uploads.
cd "$root"
./gradlew --no-daemon -Dmaven.repo.local="$repo" \
    --init-script "$here/skip-signing.gradle" \
    publishMavenPublicationToMavenLocal

# Depend on exactly what was published, as recorded in the generated POM.
pom="$root/build/publications/maven/pom-default.xml"
# The project's own groupId, artifactId and version come before any dependency's.
field() { grep -m 1 -o "<$1>[^<]*</$1>" "$pom" | sed "s|</*$1>||g"; }
coordinates="$(field groupId):$(field artifactId):$(field version)"
echo "Testing $coordinates"

./gradlew --no-daemon -p "$here" \
    -PsdkRepo="$repo" -PsdkCoordinates="$coordinates" \
    test
