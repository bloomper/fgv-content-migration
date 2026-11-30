#!/usr/bin/env bash
# Runs the migration in a container on the server that holds the archive (it has Docker but no Java):
#   bin/migrate.sh inventory
#   bin/migrate.sh propose all
# Build first: ./gradlew bootJar (or copy build/libs/fgv-content-migration-1.0.0.jar to the server).
# Settings come from migrate.env next to this script (see migrate.env.example); the archive is mounted read-only.
# DOCKER_NETWORK joins the container to that Docker network (default: bridge), to reach applications on the same host
# by their container names (staging, see README):
#   DOCKER_NETWORK=fgv-staging ARCHIVE_HOST_PATH=/mnt/archive bin/migrate.sh try spexipedia
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$here/bin/migrate.env"
archive="${ARCHIVE_HOST_PATH:-/tank/import/fgv/archive}"
work="${WORK_HOST_PATH:-$here/work}"

mkdir -p "$work"
exec docker run --rm -i \
  --network "${DOCKER_NETWORK:-bridge}" \
  --user "$(id -u):$(id -g)" \
  --env-file "$env_file" \
  -e ARCHIVE_ROOT=/archive -e WORK_ROOT=/work \
  -v "$archive:/archive:ro" \
  -v "$work:/work" \
  -v "$here/build/libs:/app:ro" \
  eclipse-temurin:25-jre \
  java -jar /app/fgv-content-migration-1.0.0.jar "$@"
