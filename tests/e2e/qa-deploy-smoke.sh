#!/usr/bin/env bash
set -euo pipefail

web=${1:?Expected the S3 frontend URL}
api=${2:?Expected the API Gateway origin}
build_index=${3:?Expected the local Vite index.html}
shift 3
temp_dir=$(mktemp -d)
trap 'rm -rf -- "$temp_dir"' EXIT
curl_args=(--silent --show-error --connect-timeout 5 --max-time 15 --retry 2 --retry-delay 1)

fail() {
  printf '::error::%s\n' "$*" >&2
  exit 1
}

web_origin=${web%/index.html}
web_index="$web"
[[ "$web" == */index.html ]] || web_index="$web/"
curl "${curl_args[@]}" --fail "$web_index" -o "$temp_dir/index.html" || fail "Could not fetch the S3 web page."
cmp -s "$build_index" "$temp_dir/index.html" || fail "S3 did not serve the index.html from this build."
asset=$(sed -nE 's@.*src="\./(assets/[a-zA-Z0-9_.-]+\.js)".*@\1@p' "$build_index")
[[ "$asset" =~ ^assets/[a-zA-Z0-9_.-]+\.js$ ]] || fail "The Vite index does not reference a JavaScript bundle."
content_type=$(curl "${curl_args[@]}" --fail --output /dev/null --write-out '%{content_type}' "$web_origin/$asset") ||
  fail "Could not fetch the JavaScript bundle $asset."
[[ "$content_type" == *javascript* ]] || fail "S3 returned the wrong content type for $asset: $content_type"

check_api() {
  local origin=$1 expected=$2 path=$3 status
  shift 3
  status=$(curl "${curl_args[@]}" --dump-header "$temp_dir/headers" --output /dev/null \
    --write-out '%{http_code}' -H "Origin: $origin" "$@" "$api$path") ||
    fail "Could not reach $path through API Gateway."
  [[ "$status" =~ ^($expected)$ ]] || fail "$path returned HTTP $status; expected $expected."
  if ! tr -d '\r' < "$temp_dir/headers" | grep -Fxi "Access-Control-Allow-Origin: $origin" > /dev/null; then
    fail "$path did not allow client origin $origin."
  fi
}

check_api "$web_origin" 401 /api/v1/identity/me
check_api "$web_origin" 200 '/api/v1/organizations?pageSize=1'
for origin in "$web_origin" "$@"; do
  if [[ -n "${WEB_OIDC_ISSUER:-}" ]]; then
    check_api "$origin" 200 /realms/reboot/.well-known/openid-configuration
    check_api "$origin" '200|204' /realms/reboot/protocol/openid-connect/token -X OPTIONS \
      -H 'Access-Control-Request-Method: POST' -H 'Access-Control-Request-Headers: content-type'
  else
    check_api "$origin" '200|204' /api/v1/identity/register -X OPTIONS \
      -H 'Access-Control-Request-Method: POST' -H 'Access-Control-Request-Headers: content-type,x-request-id'
  fi
  check_api "$origin" '200|204' /api/v1/organizations -X OPTIONS \
    -H 'Access-Control-Request-Method: GET' -H 'Access-Control-Request-Headers: authorization,x-request-id'
done

printf 'Verified %s serves this build and both APIs respond through %s with CORS.\n' "$web" "$api" |
  tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
