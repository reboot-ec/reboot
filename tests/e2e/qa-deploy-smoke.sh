#!/usr/bin/env bash
set -euo pipefail

web=${1:?Expected the S3 website origin}
api=${2:?Expected the ALB origin}
build_index=${3:?Expected the local Vite index.html}
temp_dir=$(mktemp -d)
trap 'rm -rf -- "$temp_dir"' EXIT
curl_args=(--silent --show-error --connect-timeout 5 --max-time 15 --retry 2 --retry-delay 1)

fail() {
  printf '::error::%s\n' "$*" >&2
  exit 1
}

curl "${curl_args[@]}" --fail "$web/" -o "$temp_dir/index.html" || fail "Could not fetch the S3 web page."
cmp -s "$build_index" "$temp_dir/index.html" || fail "S3 did not serve the index.html from this build."
asset=$(sed -nE 's@.*src="\./(assets/[a-zA-Z0-9_.-]+\.js)".*@\1@p' "$build_index")
[[ "$asset" =~ ^assets/[a-zA-Z0-9_.-]+\.js$ ]] || fail "The Vite index does not reference a JavaScript bundle."
content_type=$(curl "${curl_args[@]}" --fail --output /dev/null --write-out '%{content_type}' "$web/$asset") ||
  fail "Could not fetch the JavaScript bundle $asset."
[[ "$content_type" == *javascript* ]] || fail "S3 returned the wrong content type for $asset: $content_type"

check_api() {
  local expected=$1 path=$2 status
  shift 2
  status=$(curl "${curl_args[@]}" --dump-header "$temp_dir/headers" --output /dev/null \
    --write-out '%{http_code}' -H "Origin: $web" "$@" "$api$path") ||
    fail "Could not reach $path through the ALB."
  [[ "$status" == "$expected" ]] || fail "$path returned HTTP $status; expected $expected."
  if ! tr -d '\r' < "$temp_dir/headers" | grep -Fxi "Access-Control-Allow-Origin: $web" > /dev/null; then
    fail "$path did not allow the S3 website origin $web."
  fi
}

check_api 401 /api/v1/identity/me
check_api 200 '/api/v1/organizations?pageSize=1'
check_api 200 /api/v1/identity/register -X OPTIONS \
  -H 'Access-Control-Request-Method: POST' -H 'Access-Control-Request-Headers: content-type,x-request-id'
check_api 200 /api/v1/organizations -X OPTIONS \
  -H 'Access-Control-Request-Method: GET' -H 'Access-Control-Request-Headers: authorization,x-request-id'

printf 'QA verified: %s serves this build, and Identity and Organization respond through %s with CORS.\n' "$web" "$api" |
  tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
