#!/usr/bin/env sh
# AndroidIDE lightweight Gradle launcher.
# AndroidIDE provides the Gradle executable in its terminal environment.
set -eu
if command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
fi
echo "Gradle executable was not found in AndroidIDE PATH." >&2
echo "Open AndroidIDE Terminal and verify that the Gradle environment/setup is installed." >&2
exit 127
