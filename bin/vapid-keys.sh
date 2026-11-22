#!/usr/bin/env bash
#
# Make a VAPID key pair for browser notifications and print it as secret/*.yaml lines.
#
#   bin/vapid-keys.sh
#
# Prints only; paste the two lines into secret/prod.yaml (or dev.yaml) and restart. A new pair
# ends every browser's subscription, so make one per server and keep it.
set -euo pipefail
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"

pem="$(openssl ecparam -name prime256v1 -genkey -noout)"
text="$(printf '%s\n' "$pem" | openssl ec -noout -text 2>/dev/null)"

# The dump prints the private scalar and the public point as colon-separated hex blocks.
hex() { printf '%s\n' "$text" | awk -v start="$1" -v stop="$2" \
	'$0 ~ start {on=1; next} $0 ~ stop {on=0} on' | tr -d ' :\n'; }
b64url() { xxd -r -p | base64 -w0 | tr '+/' '-_' | tr -d '='; }

private="$(hex '^priv:' '^pub:')"
public="$(hex '^pub:' '^ASN1')"
private="${private: -64}"   # a leading 00 byte, when there is one, is not part of the scalar

printf 'PUSH_VAPID_PUBLIC_KEY: "%s"\n' "$(printf '%s' "$public" | b64url)"
printf 'PUSH_VAPID_PRIVATE_KEY: "%s"\n' "$(printf '%s' "$private" | b64url)"
# Required too: without a contact the push services are not used and the channel stays off.
printf 'PUSH_VAPID_SUBJECT: "mailto:you@example.com"   # edit: a mailto: or https: contact\n'
