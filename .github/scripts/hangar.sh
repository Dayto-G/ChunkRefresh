#!/usr/bin/env bash
# Uploads a released JAR to Hangar, or only checks that the API key works.
#   hangar.sh check-key
#   hangar.sh upload <jar> <notes.md>
set -euo pipefail

API="${HANGAR_API:-https://hangar.papermc.io/api/v1}"

fail() {
  echo "::error::$1"
  exit 1
}

# Prints the answer. Shows Hangar's own explanation when a request fails.
request() {
  local answer
  if ! answer=$(curl --silent --show-error --fail-with-body --max-time 120 "$@"); then
    echo "Hangar answered: $answer" >&2
    return 1
  fi
  printf '%s' "$answer"
}

# Reads the key from stdin, so that it never appears in the process list.
sign_in() {
  [[ -n "${HANGAR_API_TOKEN:-}" ]] || fail "The repository secret HANGAR_API_TOKEN is missing."
  local session
  session=$(printf '%s' "$HANGAR_API_TOKEN" \
    | request --get --request POST --data-urlencode apiKey@- "$API/authenticate") \
    || fail "Hangar did not accept the API key."
  AUTH_HEADER="Authorization: HangarAuth $(jq --raw-output .token <<< "$session")"
}

require_upload_permission() {
  local answer
  answer=$(request --header @<(echo "$AUTH_HEADER") \
    "$API/permissions/hasAll?permissions=create_version&project=$HANGAR_PROJECT") \
    || fail "Could not check the permissions of the API key."
  [[ $(jq .result <<< "$answer") == true ]] || fail "The API key needs the create_version permission."
}

is_on_hangar() {
  local status
  status=$(curl --silent --show-error --max-time 30 --output /dev/null --write-out '%{http_code}' \
    "$API/projects/$HANGAR_PROJECT/versions/$1")
  case "$status" in
    200) return 0 ;;
    404) return 1 ;;
    *) fail "Could not ask Hangar whether $1 exists (HTTP $status)." ;;
  esac
}

version_details() {
  local version=$1 notes=$2
  jq --null-input --arg version "$version" --rawfile notes "$notes" --arg paper "$PAPER_VERSIONS" '{
    version: $version,
    channel: "Release",
    description: $notes,
    files: [{platforms: ["PAPER"]}],
    platformDependencies: {PAPER: ($paper | split(" "))},
    pluginDependencies: {}
  }'
}

upload() {
  local jar=$1 notes=$2 version details answer
  version=$(basename "$jar" .jar)
  if is_on_hangar "$version"; then
    echo "$version is already on Hangar; leaving it unchanged."
    return
  fi
  sign_in
  require_upload_permission
  details=$(version_details "$version" "$notes")
  answer=$(request --header @<(echo "$AUTH_HEADER") \
    --form "versionUpload=@-;filename=version.json;type=application/json" \
    --form "files=@$jar;type=application/java-archive" \
    "$API/projects/$HANGAR_PROJECT/upload" <<< "$details") \
    || fail "Hangar did not accept $version."
  echo "Uploaded to Hangar: $(jq --raw-output .url <<< "$answer")" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
}

case "${1:-}" in
  check-key)
    sign_in
    require_upload_permission
    echo "The API key works and may upload new versions. Nothing was uploaded."
    ;;
  upload) upload "$2" "$3" ;;
  *) fail "Use: hangar.sh check-key, or hangar.sh upload <jar> <notes.md>" ;;
esac
