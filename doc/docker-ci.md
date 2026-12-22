# Docker CI handoff

Docker builds and publishing are temporarily disabled in the PR, branch, and
release workflows, except for an opt-in, fork-only test image described below. The reusable
[Docker workflow](../.github/workflows/workflow-docker-image-new.yml) and
[Dockerfile](../Dockerfile) are retained.

The earlier permission failure was addressed by setting permissions on each
caller instead of requesting write permissions inside the reusable workflow.
A PR dry run subsequently built both image architectures successfully without
logging in, pushing, or signing. The newer action versions and Dockerfile
change have not yet been verified in GitHub CI.

## Isolated test image

The fork's manually dispatched **Build PR** workflow can publish a uniquely
tagged `ghcr.io/christianpetri/tp2intervals-test` image for Linux AMD64.
It uses a separate test Dockerfile and does not publish `latest` or change the
release image. GHCR may require the package owner to make the package public
before others can pull it. Images do not expire automatically.

The test image uses a pinned Java 21 JRE. The JAR is built separately in CI;
provider connections should be verified before relying on a new runtime image.
The production Dockerfile uses a different base image, so passing this smoke
test does not validate the production Dockerfile.

The test image runs as UID/GID 10001 and stores its database and log under
`/data`. Mount a dedicated named volume at `/data`, bind the port to localhost,
and keep the database backed up. Do not mount an existing production database
for an exploratory test; the image does not read the older `/tp2intervals.sqlite`
mount. A bind-mounted directory must be writable by UID 10001.

The recommended default is a Docker-managed named volume. It persists on the
host disk and Docker initializes it with the image's directory permissions:

```yaml
services:
  app:
    image: ghcr.io/christianpetri/tp2intervals-test:REPLACE_WITH_TEST_TAG
    ports:
      - '127.0.0.1:8080:8080'
    volumes:
      - tp2intervals-test-data:/data
volumes:
  tp2intervals-test-data:
```

Save the example as `compose.yaml` and replace the image tag with the test tag.
Run `docker compose up -d` and open `http://localhost:8080` on the Docker host.
To use host port 9090 instead, change the port mapping to
`'127.0.0.1:9090:8080'`, run `docker compose up -d` again, and open
`http://localhost:9090`. The app still listens on port 8080 inside the container.
Run `docker compose down` to stop it without deleting the volume.
Do not use `docker compose down -v` unless you intend to delete the database.
For a host-directory bind mount, replace the service's volume entry with
`./data:/data`, create `data`, and make it writable by UID/GID 10001. This
alternative puts the files in an easily accessible host directory. Both
options require backups; neither mount is a backup by itself.

The database contains account configuration and sync history. The app has no
built-in access control; do not expose its port publicly. Stop the app before
backing up the volume. Deleting the volume deletes the database.

The production Dockerfile also runs as UID/GID 10001 and stores its database
and log under `/data`. When testing an image built from that Dockerfile, use a
dedicated named volume at `/data`, rather than the legacy release's single-file
mount. Migrating an existing database requires a verified backup and an explicit
copy while the application is stopped; switching mounts does not migrate it.

## Restore the build safely

1. In a review branch, remove `if: ${{ false }}` only from the Docker job in
   [pr.yml](../.github/workflows/pr.yml). Keep the branch and release Docker
   jobs disabled.
2. Run **Build PR** on that branch. The Docker job defaults to `dry-run: true`:
   it builds `linux/amd64` and `linux/arm64` but must not log in, push, or
   sign. A Buildx warning that no output was specified is expected for this
   cache-only build; it does not prove that a runnable image was exported.
3. Check the image separately with Docker: use the CI-generated JAR as the
   Dockerfile's `JAR_PATH` build argument, start the image with an empty
   database and no provider credentials, and check `/actuator/health` and the
   UI. Do not mount a real database or configure live accounts for this test.
4. Decide which branches and releases should publish, the GHCR package and tags
   to use, and who may trigger publishing. Confirm registry access and the
   cosign identity and verification policy. Test publishing and signature
   verification in an authorized isolated repository or package first.
5. Only when publishing is approved, remove the disabled condition from
   [branch.yml](../.github/workflows/branch.yml) and/or
   [release.yml](../.github/workflows/release.yml). Both currently pass
   `dry-run: false`: enabling them can publish and sign images. The branch
   workflow also supports manual dispatch, not just pushes to `main` or `dev`.

The PR caller should retain `contents: read` only. Publishing callers need
`contents: read`, `packages: write`, and `id-token: write` for checkout, GHCR,
and keyless cosign respectively. GitHub provides `GITHUB_TOKEN` automatically
to the reusable workflow; provider credentials and `secrets: inherit` are not
needed. Verify the resulting image digest, both architectures, tags, and
signature before considering publishing restored.
