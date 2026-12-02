#!/usr/bin/env bash
set -euo pipefail

if (( $# < 7 || $# > 8 )); then
    echo 'Usage: bash scripts/publish_catalog_images.sh check|publish DB RUN OWNER VERIFIED FAILED_404 EVIDENCE_REF [VALID_UNTIL_UTC]' >&2
    exit 2
fi
mode=$1 schema=$2 run=$3 owner=$4 verified=$5 failed=$6 evidence=$7 expiry=${8:-}
if [[ ! $mode =~ ^(check|publish)$ || ! $schema =~ ^[a-zA-Z0-9_]{1,64}$ || ${schema,,} == *_it ||
      ! $run =~ ^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$ || ! $owner =~ ^[1-9][0-9]{0,18}$ ||
      ! $verified =~ ^[1-9][0-9]{0,3}$ || ! $failed =~ ^(0|[1-9][0-9]{0,3})$ ||
      ! $evidence =~ ^[a-zA-Z0-9._:/-]{1,500}$ ||
      ( -n $expiry && ! $expiry =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}\ [0-9]{2}:[0-9]{2}:[0-9]{2}$ ) ]]; then
    echo 'Invalid operator input' >&2
    exit 2
fi

if [[ -n $expiry && $(date -u -d "$expiry" '+%F %T') != "$expiry" ]]; then
    echo 'Invalid UTC expiry' >&2
    exit 2
fi

apply=0
if [[ $mode == publish ]]; then
    read -r -p "Type PUBLISH $run to approve PUBLIC_WEB rights and links: " answer </dev/tty
    [[ $answer == "PUBLISH $run" ]] || exit 2
    apply=1
fi
docker=(sudo -n docker)
label=$("${docker[@]}" inspect --format '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}' sakezuki-mysql)
[[ $label == sakezuki/mysql ]] || { echo 'Expected the production Compose MySQL service' >&2; exit 2; }

{
    printf "SET @schema='%s', @run='%s', @owner=%s, @expected_success=%s, @expected_404=%s, @evidence='%s', @apply=%s, @valid_until=CAST(NULLIF('%s','') AS DATETIME);\n" \
        "$schema" "$run" "$owner" "$verified" "$failed" "$evidence" "$apply" "$expiry"
    cat "$(dirname "$0")/publish_catalog_images.sql"
} | "${docker[@]}" exec -i sakezuki-mysql sh -ec '
    test "$MYSQL_DATABASE" = "$1"
    MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --batch --raw --skip-force -uroot --database="$MYSQL_DATABASE"
' img04 "$schema"
