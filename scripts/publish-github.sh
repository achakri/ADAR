#!/bin/sh
# Uploads every module to GitHub Packages, using the GitHub command line's login.
# That login needs the write:packages scope: gh auth refresh -s write:packages
set -eu
cd "$(dirname "$0")/.."
ORG_GRADLE_PROJECT_githubUsername="$(gh api user --jq .login)"
ORG_GRADLE_PROJECT_githubPassword="$(gh auth token)"
export ORG_GRADLE_PROJECT_githubUsername ORG_GRADLE_PROJECT_githubPassword
# The configuration cache would keep a copy of the credentials.
exec ./gradlew --no-configuration-cache publishAllPublicationsToGithubRepository
