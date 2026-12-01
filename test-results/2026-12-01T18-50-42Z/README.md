# Kimai run 2026-12-01T18-50-42Z

KIMAI-TESTING.md's provider scenarios (K01–K11) through the `jktt` CLI and
its interactive scenarios through the `jktt-qt` window, against a local
Kimai. API tokens are replaced by `<redacted>` in every artifact.

## Environment

- Kimai 2.69.0 (`kimai/kimai2:stable`) with MySQL 8.3, from the factory's
  `docker-compose.yml`, started with `podman compose up -d` on
  `http://127.0.0.1:8001`.
- Fedora 44 (Lima VM), Qt 6.11.2 on the `offscreen` platform, libcurl 8.18.0.
- jank 0.1-alpha (git, Nix), AOT `-O2`; glimmer and glimmer-qt from
  `../jankyard`.

## Fixture

- The admin user (ID 1) with an API access token "jktt E2E".
- `E2E Customer` (ID 1), `E2E Project` (ID 1) and `E2E Activity` (ID 1,
  project 1), already present from the other clients' runs; their entries are
  visible in the screenshots.

## Commands

```sh
KIMAI_TOKEN_FILE=/path/to/token scripts/kimai-cli-e2e.sh test-results/2026-12-01T18-50-42Z 1 1
KIMAI_TOKEN_FILE=/path/to/token scripts/kimai-gui-e2e.sh test-results/2026-12-01T18-50-42Z
```

## Results

| Frontend | Result | Evidence |
| --- | --- | --- |
| CLI, K01–K11 | 33 of 33 PASS | [`cli-results.txt`](cli-results.txt), [`cli-transcript.txt`](cli-transcript.txt) |
| Qt window, K02–K04 and K06–K11 | 13 of 13 PASS, each checked against Kimai's state | [`gui-results.txt`](gui-results.txt) |

The window was driven through glimmer-qt's automation (Qt's own signals):
type a description, choose the fixture project and activity, start, save an
update, stop, continue the stopped entry, stop again, delete the continued
entry, try to start without a project, refresh.

| Screenshot | State |
| --- | --- |
| [`jktt-qt-idle.png`](jktt-qt-idle.png) | First snapshot, no timer. |
| [`jktt-qt-form.png`](jktt-qt-form.png) | Description entered, fixture project and activity chosen, billable from the project. |
| [`jktt-qt-running.png`](jktt-qt-running.png) | Started: Stop enabled, Save changes enabled. |
| [`jktt-qt-saved.png`](jktt-qt-saved.png) | Running entry updated: `Saving timer complete.` |
| [`jktt-qt-stopped.png`](jktt-qt-stopped.png) | Stopped; the form is cleared and the entry listed. |
| [`jktt-qt-continued.png`](jktt-qt-continued.png) | Continued as a new running entry. |
| [`jktt-qt-deleted.png`](jktt-qt-deleted.png) | Continued entry deleted. |
| [`jktt-qt-error.png`](jktt-qt-error.png) | Start without a project: `Error: start timer: Kimai requires a numeric project ID: ID is required`. |
| [`jktt-qt-refreshed.png`](jktt-qt-refreshed.png) | After Refresh; Today matches Kimai's total. |

## Memory

`jktt-qt` idle after loading this Kimai's data, on Xvfb with the `xcb`
platform, read from `/proc` (`jankyard/qt-test/measure.sh`), three runs:
80.0 MB RSS, 69.8 MB PSS, 34.2 MB private, 14 threads. For comparison,
ztt's README reports 47.4 MB RSS / 36.8 MB PSS for `ztt-qt` and
169.4 MB / 157.4 MB for `gtt-fyne` on the same kind of setup.

## Cleanup and limitations

- Each run leaves its first, completed entry ("jktt E2E updated",
  "jktt-qt E2E updated") as evidence; continued entries were deleted.
- Kimai rounds timesheet times to the minute, so short test entries show
  `00:01:00`.
- Scenario K05 (tags) and K01's failed-configure checks are CLI-only; the
  window has no tag or configuration controls, as in ztt.
