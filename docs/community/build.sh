#!/bin/sh
# Build the image from this checkout, tag it with the Git version, apply new
# database migrations and start the stack. Earlier builds stay available under
# their version tags for a rollback.
set -eu
cd "$(dirname "$0")/../.."

# Same expression as the `image:` line of the Compose file, so the version tag
# lands on the image that `up` starts.
image=${AUTOWONDER_IMAGE:-localhost/autowonder-community:${AUTOWONDER_IMAGE_TAG:-local}}
docker compose -f docs/community/docker-compose.yml build
docker tag "$image" "localhost/autowonder-community:$(git describe --tags --always --dirty 2>/dev/null || echo local)"
docs/community/upgrade-db.sh
docker compose -f docs/community/docker-compose.yml up -d --wait
