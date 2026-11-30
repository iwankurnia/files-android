# Shared by tools/build-apk.sh and tools/release.sh. Sourced, not run.
#
# Works on macOS (zsh or bash) and on Windows in Git Bash. On Windows it points Gradle at
# Android Studio's bundled JDK and the SDK under %LOCALAPPDATA% when nothing else is set.

say() { printf '\n\033[1m== %s ==\033[0m\n' "$1"; }
die() { printf '\033[31merror:\033[0m %s\n' "$1" >&2; exit 1; }

case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) ON_WINDOWS=1 ;;
    *) ON_WINDOWS=0 ;;
esac

if [[ "$ON_WINDOWS" == 1 ]]; then
    if [[ -z "${JAVA_HOME:-}" && -x "/c/Program Files/Android/Android Studio/jbr/bin/java.exe" ]]; then
        export JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr"
    fi
    if [[ -z "${ANDROID_HOME:-}" && -n "${LOCALAPPDATA:-}" ]]; then
        # Mixed form (C:/Users/...): Gradle's Windows JVM and Git Bash both read it.
        export ANDROID_HOME="$(cygpath -m "$LOCALAPPDATA")/Android/Sdk"
    fi
    [[ -n "${JAVA_HOME:-}" ]] || die "no JDK: install Android Studio or set JAVA_HOME"
fi
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

# prop <key>: a value from version.properties. tr drops the \r a Windows checkout adds.
prop() { sed -n "s/^$1=//p" version.properties | tr -d '\r'; }

# The newest aapt2 in the SDK (aapt2.exe on Windows).
find_aapt2() {
    ls -d "$ANDROID_HOME"/build-tools/*/aapt2 "$ANDROID_HOME"/build-tools/*/aapt2.exe 2>/dev/null | sort | tail -1
}
