#!/bin/sh
# Fails if a tracked file looks like it holds a credential. A coarse net, not a guarantee.
set -eu
cd "$(git rev-parse --show-toplevel)"
patterns='AKIA[0-9A-Z]{16}|sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{30,}|AIza[0-9A-Za-z_-]{35}|xox[abprs]-[0-9A-Za-z-]{10,}|-----BEGIN [A-Z ]*PRIVATE KEY|(api[_-]?key|secret|password|token)["'"'"']?[[:space:]]*[:=][[:space:]]*["'"'"'][A-Za-z0-9+/_=-]{16,}'
if git grep -nIiE -e "$patterns" -- . ':!scripts/check-secrets.sh'; then
    echo "possible secrets found" >&2
    exit 1
fi
if git ls-files | grep -iE '(^|/)(\.env|local\.properties)$|\.(p12|pem|key|jks|keystore|mobileprovision)$'; then
    echo "files that should not be committed" >&2
    exit 1
fi
echo "no secrets found"
