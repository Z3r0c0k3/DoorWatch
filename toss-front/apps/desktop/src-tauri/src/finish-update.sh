#!/bin/sh
# Invoked by the installed Mac app, with fixed positional arguments.
set -eu
pid=$1
app=$2
stage=$3
next="$stage/Front PORTAL.app"
previous="$stage/Previous.app"
for i in $(/usr/bin/seq 1 300); do
    kill -0 "$pid" 2>/dev/null || break
    /bin/sleep 0.1
done
if kill -0 "$pid" 2>/dev/null; then exit 1; fi
[ -d "$app" ] && [ ! -L "$app" ] && [ ! -e "$previous" ] || exit 1
/usr/bin/codesign --verify --deep --strict "$next" || exit 1
/bin/mv "$app" "$previous" || exit 1
if /bin/mv "$next" "$app"; then
    if /usr/bin/open "$app"; then
        /bin/rm -rf "$previous"
        /bin/rmdir "$stage" 2>/dev/null || true
        exit 0
    fi
    /bin/mv "$app" "$next"
fi
/bin/mv "$previous" "$app"
/usr/bin/open "$app"
exit 1
