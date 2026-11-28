# Docker CI handoff

Docker builds and publishing are temporarily disabled in the PR, branch, and
release workflows. The reusable
[Docker workflow](../.github/workflows/workflow-docker-image-new.yml) and
[Dockerfile](../Dockerfile) are retained.

The earlier permission failure was addressed by setting permissions on each
caller instead of requesting write permissions inside the reusable workflow.
A PR dry run subsequently built both image architectures successfully without
logging in, pushing, or signing. The newer action versions and Dockerfile
change have not yet been verified in GitHub CI.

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
